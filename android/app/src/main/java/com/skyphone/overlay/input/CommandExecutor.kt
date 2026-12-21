package com.skyphone.overlay.input

import android.content.Context
import android.graphics.PointF
import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
import com.skyphone.overlay.OverlayLog
import com.skyphone.overlay.capture.Geometry
import com.skyphone.overlay.capture.ScreenGeometry
import com.skyphone.overlay.webrtc.RemoteCommandUpdate
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

class CommandExecutor(
    private val context: Context,
    private val overlayBoundsProvider: () -> Rect?,
    private val onAfterAction: () -> Unit = {},
    private val onStopCommand: () -> Unit = {},
) {
    private var cursorVx = 240.0
    private var cursorVy = 528.0
    private var cursorInitialized = false
    private var lastRotation = -1
    private var dragging = false
    private val dragPoints = ArrayList<PointF>()

    val actionsExecuted = AtomicLong(0)
    val overlayClicksIgnored = AtomicLong(0)

    suspend fun executeBatch(
        updates: List<RemoteCommandUpdate>,
        receivedAtMs: Long,
    ): Pair<List<JSONObject>, Boolean> {
        val results = ArrayList<JSONObject>(updates.size)
        var stopRequested = false
        for (u in updates) {
            val t0 = SystemClock.elapsedRealtime()
            val nowWallMs = System.currentTimeMillis().toDouble()
            val (ok, code, detail) = executeOne(u.command)
            val injectMs = SystemClock.elapsedRealtime() - t0
            val totalMs = SystemClock.elapsedRealtime() - receivedAtMs
            val ntpAge = u.inputVideoCaptureNtpMs?.takeIf { it > 2_208_988_800_000L }?.let {
                System.currentTimeMillis() - (it - 2_208_988_800_000L)
            }
            val cmdType = u.command.optString("type").takeIf { it.matches(Regex("computer[.][a-z_]{1,32}")) } ?: "other"
            if (ok) {
                actionsExecuted.incrementAndGet()
            }
            val result = JSONObject()
                .put("command_id", u.commandId)
                .put("status", if (ok) "succeeded" else "failed")
                .put("timestamp", nowWallMs)
            if (!ok) {
                result.put("code", code?.takeIf { it.isNotBlank() } ?: "execution_failed")
            }
            results.add(result)
            OverlayLog.i(
                "[action] $cmdType $detail -> ${if (ok) "ok" else "FAIL:$code"} " +
                    "(inject=${injectMs}ms batchAge=${totalMs}ms frameNtpAge=${ntpAge ?: -1}ms)",
            )
            if (cmdType == "computer.stop") {
                stopRequested = true
            }
        }
        onAfterAction()
        if (stopRequested) onStopCommand()
        return results to stopRequested
    }

    private data class Outcome(val ok: Boolean, val code: String? = null, val detail: String = "")

    private suspend fun executeOne(cmd: JSONObject): Outcome {
        val service = awaitAccessibilityService()
            ?: return Outcome(false, "accessibility_not_connected")
        val geo = Geometry.current(context)
        if (!cursorInitialized || geo.rotation != lastRotation) {
            cursorVx = geo.videoW / 2.0
            cursorVy = geo.videoH / 2.0
            cursorInitialized = true
            lastRotation = geo.rotation
            dragging = false
            dragPoints.clear()
        }

        return when (val type = cmd.optString("type")) {
            "computer.move" -> {
                updateCursor(cmd, geo)
                if (dragging) {
                    dragPoints.add(PointF(geo.toPhysicalX(cursorVx.toFloat()), geo.toPhysicalY(cursorVy.toFloat())))
                }
                Outcome(true, detail = "(${cursorVx.toInt()},${cursorVy.toInt()})")
            }

            "computer.click" -> {
                updateCursorIfPresent(cmd, geo)
                val px = geo.toPhysicalX(cursorVx.toFloat())
                val py = geo.toPhysicalY(cursorVy.toFloat())
                if (isOnOverlay(px, py)) {
                    overlayClicksIgnored.incrementAndGet()
                    OverlayLog.w("Ignored model click on overlay ball at video(${cursorVx.toInt()},${cursorVy.toInt()})")
                    return Outcome(true, detail = "ignored_overlay")
                }
                val button = cmd.optString("button", "left").ifEmpty { "left" }
                when (button.lowercase()) {
                    "right" -> {
                        val ok = service.tap(px, py, 600L)
                        Outcome(ok, if (ok) null else "gesture_cancelled", "right_long_press phys(${px.toInt()},${py.toInt()}) 600ms")
                    }
                    "middle" -> {
                        val ok = service.globalBack()
                        Outcome(ok, if (ok) null else "global_back_failed", "middle->BACK")
                    }
                    else -> {
                        val ok = service.tap(px, py, 60L)
                        Outcome(ok, if (ok) null else "gesture_cancelled", "tap phys(${px.toInt()},${py.toInt()})")
                    }
                }
            }

            "computer.drag", "computer.hold" -> {
                updateCursorIfPresent(cmd, geo)
                val px = geo.toPhysicalX(cursorVx.toFloat())
                val py = geo.toPhysicalY(cursorVy.toFloat())
                if (isOnOverlay(px, py)) {
                    overlayClicksIgnored.incrementAndGet()
                    return Outcome(true, detail = "ignored_overlay_drag_start")
                }
                dragging = true
                dragPoints.clear()
                dragPoints.add(PointF(px, py))
                Outcome(true, detail = "drag_start phys(${px.toInt()},${py.toInt()})")
            }

            "computer.release" -> {
                if (!dragging) return Outcome(true, detail = "release_noop")
                dragging = false
                val end = PointF(geo.toPhysicalX(cursorVx.toFloat()), geo.toPhysicalY(cursorVy.toFloat()))
                dragPoints.add(end)
                val duration = (dragPoints.size * 22L).coerceIn(180L, 650L)
                val ok = service.swipe(dragPoints.toList(), duration)
                val count = dragPoints.size
                dragPoints.clear()
                Outcome(ok, if (ok) null else "gesture_cancelled", "drag_end pts=$count ${duration}ms")
            }

            "computer.scroll" -> {
                updateCursorIfPresent(cmd, geo)
                val sx = geo.toPhysicalX(cursorVx.toFloat())
                val sy = geo.toPhysicalY(cursorVy.toFloat())
                val rawDx = coordValue(cmd.opt("dx")) ?: 0.0
                val rawDy = coordValue(cmd.opt("dy")) ?: 0.0
                var dxPx = (rawDx * geo.physW / geo.videoW).toFloat()
                var dyPx = (rawDy * geo.physH / geo.videoH).toFloat()
                if (abs(dxPx) < 80f && abs(dyPx) < geo.physH * 0.12f) {
                    if (abs(dyPx) >= abs(dxPx) && dyPx != 0f) {
                        dyPx = if (dyPx > 0) geo.physH * 0.28f else -geo.physH * 0.28f
                    } else if (dxPx != 0f) {
                        dxPx = if (dxPx > 0) geo.physW * 0.28f else -geo.physW * 0.28f
                    } else {
                        dyPx = geo.physH * 0.28f
                    }
                }
                val pts = buildSwipePoints(sx, sy, sx - dxPx, sy - dyPx, geo, 11)
                val ok = service.swipe(pts, 220L)
                Outcome(ok, if (ok) null else "gesture_cancelled", "scroll dx=${dxPx.toInt()} dy=${dyPx.toInt()}")
            }

            "computer.fling" -> {
                updateCursorIfPresent(cmd, geo)
                val sx = geo.toPhysicalX(cursorVx.toFloat())
                val sy = geo.toPhysicalY(cursorVy.toFloat())
                val rawDx = coordValue(cmd.opt("dx")) ?: 0.0
                val rawDy = coordValue(cmd.opt("dy")) ?: -(geo.videoH * 0.35)
                val dxPx = (rawDx * geo.physW / geo.videoW).toFloat()
                val dyPx = (rawDy * geo.physH / geo.videoH).toFloat()
                val dur = cmd.optLong("duration_ms", 160L).coerceIn(80L, 500L)
                val pts = buildSwipePoints(sx, sy, sx - dxPx, sy - dyPx, geo, 9)
                val ok = service.swipe(pts, dur)
                Outcome(ok, if (ok) null else "gesture_cancelled", "fling ${dur}ms")
            }

            "computer.sleep" -> {
                val ms = cmd.optDouble("ms", 0.0).coerceIn(0.0, 30_000.0).toLong()
                if (ms > 0) delay(ms)
                Outcome(true, detail = "sleep ${ms}ms")
            }

            "computer.press", "computer.key" -> {
                val key = cmd.optString("key").ifEmpty { cmd.optString("name") }.trim().lowercase()
                when (key.replace("_", "").replace("-", "")) {
                    "esc", "escape", "back" -> Outcome(service.globalBack(), detail = "key=BACK")
                    "home" -> Outcome(service.globalHome(), detail = "key=HOME")
                    "recents", "overview", "appswitch" -> Outcome(service.globalRecents(), detail = "key=RECENTS")
                    "notifications" -> Outcome(service.globalNotifications(), detail = "key=NOTIFICATIONS")
                    "enter", "return" -> Outcome(true, detail = "key=ENTER handled=${service.pressEnter()}")
                    "backspace", "delete", "del" -> Outcome(true, detail = "key=DEL handled=${service.backspace()}")
                    "space", "spacebar" -> Outcome(true, detail = "key=SPACE via=${service.typeText(" ")}")
                    "tab" -> Outcome(true, detail = "key=TAB handled=${service.pressKeyCode(KeyEvent.KEYCODE_TAB)}")
                    "up", "arrowup" -> Outcome(true, detail = "key=UP handled=${service.pressKeyCode(KeyEvent.KEYCODE_DPAD_UP)}")
                    "down", "arrowdown" -> Outcome(true, detail = "key=DOWN handled=${service.pressKeyCode(KeyEvent.KEYCODE_DPAD_DOWN)}")
                    "left", "arrowleft" -> Outcome(true, detail = "key=LEFT handled=${service.pressKeyCode(KeyEvent.KEYCODE_DPAD_LEFT)}")
                    "right", "arrowright" -> Outcome(true, detail = "key=RIGHT handled=${service.pressKeyCode(KeyEvent.KEYCODE_DPAD_RIGHT)}")
                    else -> {
                        if (key.length == 1) {
                            val mode = service.typeText(key)
                            Outcome(mode != "no_input_target", detail = "char($mode)")
                        } else {
                            Outcome(true, detail = "unmapped_key")
                        }
                    }
                }
            }

            "computer.text", "computer.type" -> {
                val text = cmd.optString("text")
                val mode = service.typeText(text)
                val ok = mode != "no_input_target" && mode != "empty"
                Outcome(ok, if (ok) null else mode, "text chars=${text.length} via=$mode")
            }

            "computer.long_press" -> {
                updateCursorIfPresent(cmd, geo)
                val px = geo.toPhysicalX(cursorVx.toFloat())
                val py = geo.toPhysicalY(cursorVy.toFloat())
                val dur = cmd.optLong("ms", 650L).coerceIn(100L, 10_000L)
                val ok = service.tap(px, py, dur)
                Outcome(ok, if (ok) null else "gesture_cancelled", "long_press ${dur}ms")
            }

            "computer.pinch" -> {
                updateCursorIfPresent(cmd, geo)
                val cx = geo.toPhysicalX(cursorVx.toFloat())
                val cy = geo.toPhysicalY(cursorVy.toFloat())
                val baseSpan = cmd.optDouble("span", geo.videoW * 0.25).toFloat() * geo.physW / geo.videoW
                val factor = cmd.optDouble("scale", 1.6).coerceIn(0.2, 4.0).toFloat()
                val ok = service.pinch(cx, cy, baseSpan.coerceAtLeast(32f), baseSpan * factor)
                Outcome(ok, if (ok) null else "multi_stroke_failed", "pinch scale=$factor")
            }

            "computer.gesture", "computer.back", "computer.home", "computer.recents", "computer.notifications" -> {
                val name = if (type == "computer.gesture") cmd.optString("name").ifEmpty { cmd.optString("gesture") }
                    else type.removePrefix("computer.")
                when (name.lowercase()) {
                    "back" -> Outcome(service.globalBack(), detail = "gesture=BACK")
                    "home" -> Outcome(service.globalHome(), detail = "gesture=HOME")
                    "recents" -> Outcome(service.globalRecents(), detail = "gesture=RECENTS")
                    "notifications" -> Outcome(service.globalNotifications(), detail = "gesture=NOTIFICATIONS")
                    else -> Outcome(true, detail = "gesture_noop")
                }
            }

            "computer.launch_app", "computer.open_app" -> {
                val app = cmd.optString("app").ifEmpty { cmd.optString("package") }.ifEmpty { cmd.optString("name") }
                val intent = resolveAppIntent(app)
                val ok = if (intent != null) {
                    intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(intent); true }.getOrDefault(false)
                } else {
                    false
                }
                Outcome(ok, if (ok) null else "app_not_found", "launch_app")
            }

            "computer.stop" -> Outcome(true, detail = "stop")
            "computer.wait" -> Outcome(true, detail = "wait")
            else -> Outcome(true, detail = "unsupported_noop")
        }
    }

    private suspend fun awaitAccessibilityService(): SkyAccessibilityService? {
        SkyAccessibilityService.instance?.let { return it }
        val deadline = SystemClock.elapsedRealtime() + 1500L
        while (SystemClock.elapsedRealtime() < deadline) {
            delay(100L)
            SkyAccessibilityService.instance?.let {
                OverlayLog.i("AccessibilityService reconnected before command execution")
                return it
            }
        }
        OverlayLog.e("AccessibilityService not connected after 1500ms wait")
        return null
    }

    private fun coordValue(v: Any?): Double? {
        return when (v) {
            is Number -> v.toDouble()
            is JSONObject -> {
                if (v.has("absolute")) v.optDouble("absolute")
                else if (v.has("relative")) v.optDouble("relative")
                else null
            }
            else -> null
        }
    }

    private fun updateCursor(cmd: JSONObject, geo: ScreenGeometry) {
        applyCoord(cmd.opt("x"), coordValue(cmd.opt("x")) ?: 0.0, true, geo)
        applyCoord(cmd.opt("y"), coordValue(cmd.opt("y")) ?: 0.0, false, geo)
    }

    private fun updateCursorIfPresent(cmd: JSONObject, geo: ScreenGeometry) {
        if (cmd.has("x") && !cmd.isNull("x")) {
            coordValue(cmd.opt("x"))?.let { applyCoord(cmd.opt("x"), it, true, geo) }
        }
        if (cmd.has("y") && !cmd.isNull("y")) {
            coordValue(cmd.opt("y"))?.let { applyCoord(cmd.opt("y"), it, false, geo) }
        }
    }

    private fun applyCoord(raw: Any?, value: Double, isX: Boolean, geo: ScreenGeometry) {
        val isRelative = raw is JSONObject && raw.has("relative")
        val maxVal = (if (isX) geo.videoW else geo.videoH) - 1.0
        val cur = if (isX) cursorVx else cursorVy
        val next = if (isRelative) cur + value else value
        val clamped = if (next.isFinite()) next.coerceIn(0.0, maxVal) else 0.0
        if (isX) cursorVx = clamped else cursorVy = clamped
    }

    private fun resolveAppIntent(raw: String): android.content.Intent? {
        val q = raw.trim()
        if (q.isEmpty()) return null
        val lower = q.lowercase()
        if (lower.contains("设置") || lower == "settings") {
            return android.content.Intent(android.provider.Settings.ACTION_SETTINGS)
        }
        if (lower.contains("相机") || lower == "camera") {
            return android.content.Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
        }
        runCatching { context.packageManager.getLaunchIntentForPackage(q) }.getOrNull()?.let { return it }
        val apps = context.packageManager.getInstalledApplications(0)
        val match = apps.firstOrNull {
            val label = context.packageManager.getApplicationLabel(it).toString()
            label.contains(q, ignoreCase = true)
        }
        return match?.let { context.packageManager.getLaunchIntentForPackage(it.packageName) }
    }

    private fun isOnOverlay(px: Float, py: Float): Boolean {
        val rect = overlayBoundsProvider() ?: return false
        return rect.contains(px.toInt(), py.toInt())
    }

    private fun buildSwipePoints(
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
        geo: ScreenGeometry,
        steps: Int,
    ): List<PointF> {
        val out = ArrayList<PointF>(steps)
        for (i in 0 until steps) {
            val t = i.toFloat() / (steps - 1)
            val x = (x0 + (x1 - x0) * t).coerceIn(2f, geo.physW - 3f)
            val y = (y0 + (y1 - y0) * t).coerceIn(2f, geo.physH - 3f)
            out.add(PointF(x, y))
        }
        return out
    }
}
