package com.skyphone.overlay.input

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Path
import android.graphics.PointF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import com.skyphone.overlay.OverlayLog
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

class SkyAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        OverlayLog.i("AccessibilityService connected (canPerformGestures=true)")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        lastFocusedPackage = event?.packageName?.toString() ?: lastFocusedPackage
    }

    override fun onInterrupt() {
        OverlayLog.w("AccessibilityService onInterrupt")
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instance === this) instance = null
        OverlayLog.w("AccessibilityService unbound")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    suspend fun tap(x: Float, y: Float, durationMs: Long = 60L): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        return dispatchStrokes(listOf(stroke), "tap(${x.toInt()},${y.toInt()},${durationMs}ms)")
    }

    suspend fun swipe(points: List<PointF>, durationMs: Long): Boolean {
        if (points.isEmpty()) return false
        val path = Path().apply {
            moveTo(points.first().x, points.first().y)
            for (i in 1 until points.size) lineTo(points[i].x, points[i].y)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        return dispatchStrokes(listOf(stroke), "swipe(pts=${points.size},${durationMs}ms)")
    }

    suspend fun pinch(cx: Float, cy: Float, startHalfSpan: Float, endHalfSpan: Float, durationMs: Long = 260L): Boolean {
        val steps = 10
        val p1 = Path()
        val p2 = Path()
        for (i in 0..steps) {
            val t = i.toFloat() / steps
            val span = startHalfSpan + (endHalfSpan - startHalfSpan) * t
            val x1 = cx - span
            val x2 = cx + span
            if (i == 0) {
                p1.moveTo(x1, cy)
                p2.moveTo(x2, cy)
            } else {
                p1.lineTo(x1, cy)
                p2.lineTo(x2, cy)
            }
        }
        val s1 = GestureDescription.StrokeDescription(p1, 0L, durationMs)
        val s2 = GestureDescription.StrokeDescription(p2, 0L, durationMs)
        return dispatchStrokes(listOf(s1, s2), "pinch(span=${startHalfSpan.toInt()}->${endHalfSpan.toInt()})")
    }

    suspend fun continuousStrokeTest(x: Float, y: Float): Boolean {
        val p1 = Path().apply {
            moveTo(x, y)
            lineTo(x + 40f, y - 160f)
        }
        val first = GestureDescription.StrokeDescription(p1, 0L, 160L, true)
        val ok1 = dispatchStrokes(listOf(first), "continueStroke.part1")
        if (!ok1) return false
        val p2 = Path().apply {
            moveTo(x + 40f, y - 160f)
            lineTo(x + 120f, y - 320f)
        }
        val second = first.continueStroke(p2, 0L, 160L, false)
        return dispatchStrokes(listOf(second), "continueStroke.part2")
    }

    private suspend fun dispatchStrokes(strokes: List<GestureDescription.StrokeDescription>, label: String): Boolean {
        val builder = GestureDescription.Builder()
        for (s in strokes) builder.addStroke(s)
        val gesture = builder.build()
        val t0 = SystemClock.elapsedRealtime()
        val ok = suspendCancellableCoroutine { cont ->
            val accepted = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                mainHandler,
            )
            if (!accepted && cont.isActive) {
                cont.resume(false)
            }
        }
        val elapsed = SystemClock.elapsedRealtime() - t0
        OverlayLog.i("dispatchGesture $label -> completed=$ok in ${elapsed}ms")
        return ok
    }

    fun globalBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
    fun globalHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)
    fun globalRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)
    fun globalNotifications(): Boolean = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)

    fun typeText(text: String): String {
        if (text.isEmpty()) return "empty"
        runCatching {
            val ic = inputMethod?.currentInputConnection
            if (ic != null) {
                ic.commitText(text, 1, null)
                return "ime_commitText"
            }
        }.onFailure {
            OverlayLog.w("commitText failed: ${it.message}")
        }

        val focused = findEditableFocus(rootInActiveWindow)
        if (focused != null) {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val ok = runCatching { focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }
                .getOrDefault(false)
            focused.recycle()
            if (ok) return "action_set_text"
        }

        val target = focusedOrEditable(rootInActiveWindow)
        if (target != null) {
            runCatching {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("skyphone", text))
                val pasted = target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                target.recycle()
                if (pasted) return "clipboard_paste"
            }.onFailure {
                OverlayLog.w("clipboard paste failed: ${it.message}")
            }
        }
        return "no_input_target"
    }

    fun pressEnter(): Boolean {
        val ic = inputMethod?.currentInputConnection ?: return false
        val editorInfo = inputMethod?.currentInputEditorInfo
        val action = editorInfo?.imeOptions?.and(EditorInfo.IME_MASK_ACTION) ?: EditorInfo.IME_ACTION_NONE
        if (action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
            runCatching { ic.performEditorAction(action) }.onSuccess { return true }
        }
        runCatching {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
        return true
    }

    fun pressKeyCode(keyCode: Int): Boolean {
        val ic = inputMethod?.currentInputConnection ?: return false
        return runCatching {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
            true
        }.getOrDefault(false)
    }

    fun backspace(): Boolean {
        val ic = inputMethod?.currentInputConnection ?: return false
        return runCatching {
            ic.deleteSurroundingText(1, 0)
            true
        }.getOrElse {
            pressKeyCode(KeyEvent.KEYCODE_DEL)
        }
    }

    private fun findEditableFocus(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (root == null) return null
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null && focused.isEditable) return focused
        focused?.recycle()
        return findFirstEditable(root)
    }

    private fun focusedOrEditable(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (root == null) return null
        return root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findFirstEditable(root)
    }

    private fun findFirstEditable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable && node.isVisibleToUser) {
            return AccessibilityNodeInfo.obtain(node)
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findFirstEditable(child)
            child.recycle()
            if (found != null) return found
        }
        return null
    }

    companion object {
        @Volatile
        var instance: SkyAccessibilityService? = null
            private set

        @Volatile
        var lastFocusedPackage: String? = null
            private set
    }
}
