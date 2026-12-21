package com.skyphone.overlay.input

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import com.skyphone.overlay.OverlayLog
import com.skyphone.overlay.capture.Geometry
import com.skyphone.overlay.capture.ScreenGeometry
import com.skyphone.overlay.webrtc.RemoteCommandUpdate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

data class BatchResult(
    val results: List<JSONObject>,
    val stopRequested: Boolean,
    val physicalActions: Int,
)

class CommandExecutor internal constructor(
    private val geometryProvider: () -> ScreenGeometry,
    private val overlayBoundsProvider: () -> ScreenBounds?,
    private val backendProvider: () -> InputBackend?,
    private val appLauncher: (String) -> Boolean,
    private val onAfterAction: () -> Unit = {},
    private val onStopCommand: () -> Unit = {},
    private val elapsedClock: () -> Long = { SystemClock.elapsedRealtime() },
    private val wallClock: () -> Long = { System.currentTimeMillis() },
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
) {
    constructor(
        context: Context,
        overlayBoundsProvider: () -> Rect?,
        onAfterAction: () -> Unit = {},
        onStopCommand: () -> Unit = {},
    ) : this(
        geometryProvider = { Geometry.current(context) },
        overlayBoundsProvider = {
            overlayBoundsProvider()?.let { ScreenBounds(it.left, it.top, it.right, it.bottom) }
        },
        backendProvider = { SkyAccessibilityService.instance },
        appLauncher = { app -> launchApp(context, app) },
        onAfterAction = onAfterAction,
        onStopCommand = onStopCommand,
    )

    private var cursorVx = 240.0
    private var cursorVy = 528.0
    private var cursorInitialized = false
    private var lastRotation = -1
    private var dragging = false
    private val dragPoints = ArrayList<Pair<Float, Float>>()

    val actionsExecuted = AtomicLong(0)
    val overlayClicksIgnored = AtomicLong(0)

    suspend fun executeBatch(
        updates: List<RemoteCommandUpdate>,
        receivedAtMs: Long,
    ): BatchResult {
        val results = ArrayList<JSONObject>(updates.size)
        var stopRequested = false
        var physicalActions = 0
        for (u in updates) {
            val t0 = elapsedClock()
            val nowWallMs = wallClock().toDouble()
            val outcome = try {
                executeOne(u.command)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                OverlayLog.e("Command execution threw", t)
                Outcome(false, "execution_exception")
            }
            val injectMs = elapsedClock() - t0
            val totalMs = elapsedClock() - receivedAtMs
            val ntpAge = frameAgeMs(u.inputVideoCaptureNtpMs, wallClock())
            val cmdType = u.command.optString("type").takeIf { it.matches(CMD_TYPE_REGEX) } ?: "other"
            if (outcome.ok) {
                actionsExecuted.incrementAndGet()
                if (outcome.physical) physicalActions++
            }
            val result = JSONObject()
                .put("command_id", u.commandId)
                .put("status", if (outcome.ok) "succeeded" else "failed")
                .put("timestamp", nowWallMs)
            if (!outcome.ok) {
                result.put("code", outcome.code?.takeIf { it.isNotBlank() } ?: "execution_failed")
            }
            results.add(result)
            val statusLog = if (outcome.ok) "ok" else "FAIL:${result.getString("code")}"
            OverlayLog.i(
                "[action] $cmdType ${outcome.detail} -> $statusLog " +
                    "(inject=${injectMs}ms batchAge=${totalMs}ms frameNtpAge=${ntpAge ?: -1}ms)",
            )
            if (cmdType == "computer.stop") {
                stopRequested = true
            }
        }
        if (physicalActions > 0) onAfterAction()
        if (stopRequested) onStopCommand()
        return BatchResult(results, stopRequested, physicalActions)
    }

    internal data class Outcome(
        val ok: Boolean,
        val code: String? = null,
        val detail: String = "",
        val physical: Boolean = false,
    )

    private suspend fun executeOne(cmd: JSONObject): Outcome {
        val type = cmd.optString("type")
        when (type) {
            "computer.sleep" -> {
                val ms = cmd.optDouble("ms", 0.0).coerceIn(0.0, 30_000.0).toLong()
                if (ms > 0) sleeper(ms)
                return Outcome(true, detail = "sleep ${ms}ms")
            }
            "computer.stop" -> return Outcome(true, detail = "stop")
            "computer.wait" -> return Outcome(true, detail = "wait")
            "computer.launch_app", "computer.open_app" -> {
                val app = cmd.optString("app").ifEmpty { cmd.optString("package") }.ifEmpty { cmd.optString("name") }
                val ok = appLauncher(app)
                return Outcome(ok, if (ok) null else "app_not_found", "launch_app", physical = ok)
            }
        }
        if (type !in ACCESSIBILITY_COMMANDS) {
            return Outcome(true, detail = "unsupported_noop")
        }
        if (type == "computer.text" || type == "computer.type") {
            if (cmd.optString("text").isEmpty()) return Outcome(true, detail = "text chars=0 empty_noop")
        }
        if (type == "computer.press" || type == "computer.key") {
            val key = cmd.optString("key").ifEmpty { cmd.optString("name") }.trim()
            if (key.length != 1 && normalizeKey(key) !in PHYSICAL_KEYS) {
                return Outcome(true, detail = "unmapped_key")
            }
        }
        if (type == "computer.gesture") {
            val name = cmd.optString("name").ifEmpty { cmd.optString("gesture") }.lowercase()
            if (name !in PHYSICAL_GESTURES) return Outcome(true, detail = "gesture_noop")
        }

        val geo = geometryProvider()
        if (!cursorInitialized || geo.rotation != lastRotation) {
            cursorVx = geo.videoW / 2.0
            cursorVy = geo.videoH / 2.0
            cursorInitialized = true
            lastRotation = geo.rotation
            dragging = false
            dragPoints.clear()
        }
        if (type == "computer.move") {
            updateCursor(cmd, geo)
            if (dragging) {
                dragPoints.add(geo.toPhysicalX(cursorVx.toFloat()) to geo.toPhysicalY(cursorVy.toFloat()))
            }
            return Outcome(true, detail = "(${cursorVx.toInt()},${cursorVy.toInt()})")
        }
        if (type == "computer.release" && !dragging) {
            return Outcome(true, detail = "release_noop")
        }

        val service = awaitBackend() ?: return Outcome(false, "accessibility_not_connected")
        return when (type) {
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
                        Outcome(ok, if (ok) null else "gesture_cancelled", "right_long_press phys(${px.toInt()},${py.toInt()}) 600ms", ok)
                    }
                    "middle" -> {
                        val ok = service.globalBack()
                        Outcome(ok, if (ok) null else "global_back_failed", "middle->BACK", ok)
                    }
                    else -> {
                        val ok = service.tap(px, py, 60L)
                        Outcome(ok, if (ok) null else "gesture_cancelled", "tap phys(${px.toInt()},${py.toInt()})", ok)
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
                dragPoints.add(px to py)
                Outcome(true, detail = "drag_start phys(${px.toInt()},${py.toInt()})")
            }

            "computer.release" -> {
                dragging = false
                dragPoints.add(geo.toPhysicalX(cursorVx.toFloat()) to geo.toPhysicalY(cursorVy.toFloat()))
                val duration = (dragPoints.size * 22L).coerceIn(180L, 650L)
                val ok = service.swipe(dragPoints.toList(), duration)
                val count = dragPoints.size
                dragPoints.clear()
                Outcome(ok, if (ok) null else "gesture_cancelled", "drag_end pts=$count ${duration}ms", ok)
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
                Outcome(ok, if (ok) null else "gesture_cancelled", "scroll dx=${dxPx.toInt()} dy=${dyPx.toInt()}", ok)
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
                Outcome(ok, if (ok) null else "gesture_cancelled", "fling ${dur}ms", ok)
            }

            "computer.press", "computer.key" -> {
                val key = cmd.optString("key").ifEmpty { cmd.optString("name") }.trim().lowercase()
                when (normalizeKey(key)) {
                    "esc", "escape", "back" -> {
                        val ok = service.globalBack()
                        Outcome(ok, if (ok) null else "global_back_failed", "key=BACK", ok)
                    }
                    "home" -> {
                        val ok = service.globalHome()
                        Outcome(ok, if (ok) null else "global_home_failed", "key=HOME", ok)
                    }
                    "recents", "overview", "appswitch" -> {
                        val ok = service.globalRecents()
                        Outcome(ok, if (ok) null else "global_recents_failed", "key=RECENTS", ok)
                    }
                    "notifications" -> {
                        val ok = service.globalNotifications()
                        Outcome(ok, if (ok) null else "global_notifications_failed", "key=NOTIFICATIONS", ok)
                    }
                    "enter", "return", "numpadenter", "kpenter" -> {
                        val via = service.pressEnter()
                        val ok = via != InputStatus.NO_INPUT_TARGET && via != InputStatus.UNHANDLED
                        val code = if (ok) null else if (via == InputStatus.NO_INPUT_TARGET) "no_input_target" else "enter_not_handled"
                        Outcome(ok, code, "key=ENTER via=$via", ok)
                    }
                    "backspace", "delete", "del" -> {
                        val via = service.backspace()
                        val ok = via != InputStatus.NO_INPUT_TARGET && via != InputStatus.UNHANDLED
                        val code = if (ok) null else if (via == InputStatus.NO_INPUT_TARGET) "no_input_target" else "backspace_not_handled"
                        Outcome(ok, code, "key=DEL via=$via", ok)
                    }
                    "space", "spacebar" -> {
                        val via = service.typeText(" ")
                        val ok = via != InputStatus.NO_INPUT_TARGET && via != InputStatus.EMPTY && via != InputStatus.UNHANDLED
                        Outcome(ok, if (ok) null else via, "key=SPACE via=$via", ok)
                    }
                    "tab" -> keyCodeOutcome(service.pressKeyCode(InputKey.TAB), "TAB")
                    "up", "arrowup" -> keyCodeOutcome(service.pressKeyCode(InputKey.DPAD_UP), "UP")
                    "down", "arrowdown" -> keyCodeOutcome(service.pressKeyCode(InputKey.DPAD_DOWN), "DOWN")
                    "left", "arrowleft" -> keyCodeOutcome(service.pressKeyCode(InputKey.DPAD_LEFT), "LEFT")
                    "right", "arrowright" -> keyCodeOutcome(service.pressKeyCode(InputKey.DPAD_RIGHT), "RIGHT")
                    else -> {
                        if (key.length == 1) {
                            val mode = service.typeText(key)
                            val ok = mode != InputStatus.NO_INPUT_TARGET && mode != InputStatus.EMPTY && mode != InputStatus.UNHANDLED
                            Outcome(ok, if (ok) null else mode, "char($mode)", ok)
                        } else {
                            Outcome(true, detail = "unmapped_key")
                        }
                    }
                }
            }

            "computer.text", "computer.type" -> {
                val text = cmd.optString("text")
                if (text.isEmpty()) {
                    Outcome(true, detail = "text chars=0 empty_noop")
                } else {
                    val mode = service.typeText(text)
                    val ok = mode != InputStatus.NO_INPUT_TARGET && mode != InputStatus.EMPTY && mode != InputStatus.UNHANDLED
                    Outcome(ok, if (ok) null else mode, "text chars=${text.length} via=$mode", ok)
                }
            }

            "computer.long_press" -> {
                updateCursorIfPresent(cmd, geo)
                val px = geo.toPhysicalX(cursorVx.toFloat())
                val py = geo.toPhysicalY(cursorVy.toFloat())
                val dur = cmd.optLong("ms", 650L).coerceIn(100L, 10_000L)
                val ok = service.tap(px, py, dur)
                Outcome(ok, if (ok) null else "gesture_cancelled", "long_press ${dur}ms", ok)
            }

            "computer.pinch" -> {
                updateCursorIfPresent(cmd, geo)
                val cx = geo.toPhysicalX(cursorVx.toFloat())
                val cy = geo.toPhysicalY(cursorVy.toFloat())
                val baseSpan = cmd.optDouble("span", geo.videoW * 0.25).toFloat() * geo.physW / geo.videoW
                val factor = cmd.optDouble("scale", 1.6).coerceIn(0.2, 4.0).toFloat()
                val ok = service.pinch(cx, cy, baseSpan.coerceAtLeast(32f), baseSpan * factor)
                Outcome(ok, if (ok) null else "multi_stroke_failed", "pinch scale=$factor", ok)
            }

            "computer.gesture", "computer.back", "computer.home", "computer.recents", "computer.notifications" -> {
                val name = if (type == "computer.gesture") cmd.optString("name").ifEmpty { cmd.optString("gesture") }
                    else type.removePrefix("computer.")
                when (name.lowercase()) {
                    "back" -> {
                        val ok = service.globalBack()
                        Outcome(ok, if (ok) null else "global_back_failed", "gesture=BACK", ok)
                    }
                    "home" -> {
                        val ok = service.globalHome()
                        Outcome(ok, if (ok) null else "global_home_failed", "gesture=HOME", ok)
                    }
                    "recents" -> {
                        val ok = service.globalRecents()
                        Outcome(ok, if (ok) null else "global_recents_failed", "gesture=RECENTS", ok)
                    }
                    "notifications" -> {
                        val ok = service.globalNotifications()
                        Outcome(ok, if (ok) null else "global_notifications_failed", "gesture=NOTIFICATIONS", ok)
                    }
                    else -> Outcome(true, detail = "gesture_noop")
                }
            }

            else -> Outcome(true, detail = "unsupported_noop")
        }
    }

    private fun keyCodeOutcome(ok: Boolean, label: String): Outcome =
        Outcome(ok, if (ok) null else "key_not_handled", "key=$label handled=$ok", ok)

    private suspend fun awaitBackend(): InputBackend? {
        backendProvider()?.let { return it }
        val deadline = elapsedClock() + 1500L
        while (elapsedClock() < deadline) {
            sleeper(100L)
            backendProvider()?.let {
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

    private fun isOnOverlay(px: Float, py: Float): Boolean =
        overlayBoundsProvider()?.contains(px, py) == true

    private fun buildSwipePoints(
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
        geo: ScreenGeometry,
        steps: Int,
    ): List<Pair<Float, Float>> {
        val out = ArrayList<Pair<Float, Float>>(steps)
        for (i in 0 until steps) {
            val t = i.toFloat() / (steps - 1)
            val x = (x0 + (x1 - x0) * t).coerceIn(2f, geo.physW - 3f)
            val y = (y0 + (y1 - y0) * t).coerceIn(2f, geo.physH - 3f)
            out.add(x to y)
        }
        return out
    }

    companion object {
        const val NTP_UNIX_EPOCH_OFFSET_MS = 2_208_988_800_000L
        private val CMD_TYPE_REGEX = Regex("computer[.][a-z_]{1,32}")

        private val ACCESSIBILITY_COMMANDS = setOf(
            "computer.move",
            "computer.click",
            "computer.drag",
            "computer.hold",
            "computer.release",
            "computer.scroll",
            "computer.fling",
            "computer.press",
            "computer.key",
            "computer.text",
            "computer.type",
            "computer.long_press",
            "computer.pinch",
            "computer.gesture",
            "computer.back",
            "computer.home",
            "computer.recents",
            "computer.notifications",
        )

        fun frameAgeMs(ntpMs: Long?, nowWallMs: Long): Long? =
            ntpMs?.takeIf { it > NTP_UNIX_EPOCH_OFFSET_MS }?.let { nowWallMs - (it - NTP_UNIX_EPOCH_OFFSET_MS) }

        fun normalizeKey(raw: String): String =
            raw.trim().lowercase().replace("_", "").replace("-", "")

        fun isPhysicalCommand(cmd: JSONObject): Boolean = when (val type = cmd.optString("type")) {
            "computer.click", "computer.drag", "computer.hold", "computer.release",
            "computer.scroll", "computer.fling", "computer.long_press", "computer.pinch",
            "computer.launch_app", "computer.open_app",
            "computer.back", "computer.home", "computer.recents", "computer.notifications" -> true
            "computer.text", "computer.type" -> cmd.optString("text").isNotEmpty()
            "computer.press", "computer.key" -> {
                val key = cmd.optString("key").ifEmpty { cmd.optString("name") }.trim()
                key.length == 1 || normalizeKey(key) in PHYSICAL_KEYS
            }
            "computer.gesture" -> {
                val name = cmd.optString("name").ifEmpty { cmd.optString("gesture") }.lowercase()
                name in PHYSICAL_GESTURES
            }
            else -> false
        }

        private val PHYSICAL_GESTURES = setOf("back", "home", "recents", "notifications")
        private val PHYSICAL_KEYS = setOf(
            "esc", "escape", "back", "home", "recents", "overview", "appswitch", "notifications",
            "enter", "return", "numpadenter", "kpenter", "backspace", "delete", "del",
            "space", "spacebar", "tab", "up", "arrowup", "down", "arrowdown",
            "left", "arrowleft", "right", "arrowright",
        )

        private fun launchApp(context: Context, raw: String): Boolean {
            val intent = resolveAppIntent(context, raw) ?: return false
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return runCatching { context.startActivity(intent); true }.getOrDefault(false)
        }

        private fun resolveAppIntent(context: Context, raw: String): Intent? {
            val q = raw.trim()
            if (q.isEmpty()) return null
            val lower = q.lowercase()
            if (lower.contains("设置") || lower == "settings") {
                return Intent(android.provider.Settings.ACTION_SETTINGS)
            }
            if (lower.contains("相机") || lower == "camera") {
                return Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
            }
            runCatching { context.packageManager.getLaunchIntentForPackage(q) }.getOrNull()?.let { return it }
            val apps = context.packageManager.getInstalledApplications(0)
            val match = apps.firstOrNull {
                val label = context.packageManager.getApplicationLabel(it).toString()
                label.contains(q, ignoreCase = true)
            }
            return match?.let { context.packageManager.getLaunchIntentForPackage(it.packageName) }
        }
    }
}
