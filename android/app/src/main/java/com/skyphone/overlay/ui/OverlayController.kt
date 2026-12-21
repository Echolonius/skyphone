package com.skyphone.overlay.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Rect
import android.text.InputType
import android.view.*
import android.view.WindowManager.LayoutParams
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.core.widget.doAfterTextChanged
import kotlin.math.hypot
import kotlin.math.min

enum class OverlayMode(val label: String) {
    AUTO_HIDE("执行时隐藏"), MINI_BALL("小悬浮球"), SECURE_BALL("防截屏"), PASS_THROUGH("触摸穿透"),
}

enum class SessionStatus(val label: String) {
    DISCONNECTED("等待指令"), CONNECTING("正在连接"), CONNECTED("已连接"),
    EXECUTING("执行中"), ERROR("连接中断"),
}

class OverlayController(
    private val context: Context,
    private val onStartStop: () -> Unit,
    private val onSendText: (String) -> Unit,
) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val ime = context.getSystemService(InputMethodManager::class.java)
    private var attached = false
    private var expanded = false
    private var status = SessionStatus.DISCONNECTED
    var mode = OverlayMode.AUTO_HIDE
        private set
    private var hidden = false
    private var right = true
    private var fraction = .68f
    private var draft = ""
    private fun dp(n: Int) = context.dp(n)

    private val root = object : FrameLayout(context) {
        override fun dispatchKeyEventPreIme(event: KeyEvent): Boolean {
            if (expanded && event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_UP) collapse()
                return true
            }
            return super.dispatchKeyEventPreIme(event)
        }

        override fun performClick() = super.performClick()

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (expanded && event.action == MotionEvent.ACTION_OUTSIDE) collapse()
            return super.onTouchEvent(event)
        }
    }
    private val windowParams = LayoutParams(dp(60), dp(60), LayoutParams.TYPE_APPLICATION_OVERLAY,
        LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT).apply {
        softInputMode = LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        fitInsetsTypes = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
    }

    private val available: Rect get() {
        val metrics = wm.currentWindowMetrics
        val bars = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        return Rect(metrics.bounds).apply { inset(bars) }
    }

    fun show() {
        if (attached) return
        ball()
        runCatching {
            wm.addView(root, windowParams)
            attached = true
        }.onFailure { Toast.makeText(context, "请重新允许悬浮窗权限", Toast.LENGTH_SHORT).show() }
    }

    fun hide() {
        if (!attached) return
        collapse()
        attached = false
        runCatching { wm.removeViewImmediate(root) }
    }

    fun setStatus(next: SessionStatus) {
        root.post {
            if (status == next) return@post
            if (!next.active && hidden) {
                hidden = false
                root.visibility = View.VISIBLE
            }
            status = next
            if (next == SessionStatus.EXECUTING || next == SessionStatus.CONNECTING) collapse()
            if (expanded) expandPanel() else ball()
        }
    }

    fun setExecutingHidden(value: Boolean) {
        root.post {
            if (mode != OverlayMode.AUTO_HIDE || hidden == value) return@post
            hidden = value
            if (value) collapse()
            root.visibility = if (value) View.GONE else View.VISIBLE
            ball()
        }
    }

    fun setMode(next: OverlayMode) {
        mode = next
        hidden = false
        root.visibility = View.VISIBLE
        collapse()
        ball()
    }

    fun currentBounds(): Rect? {
        if (!attached || root.visibility != View.VISIBLE) return null
        val location = IntArray(2)
        root.getLocationOnScreen(location)
        return Rect(location[0], location[1], location[0] + root.width, location[1] + root.height)
            .apply { inset(-dp(4), -dp(4)) }
    }

    fun refresh() {
        if (expanded) expandPanel() else ball()
    }

    fun voiceResult(text: String?) {
        if (!text.isNullOrBlank()) draft = (draft + text).take(4096)
        expandPanel()
    }

    private fun update() {
        if (attached) runCatching { wm.updateViewLayout(root, windowParams) }
    }

    fun collapse() {
        if (!expanded) return
        expanded = false
        ime.hideSoftInputFromWindow(root.windowToken, 0)
        ball()
    }

    @SuppressLint("RtlHardcoded") // Drag positions use physical screen coordinates.
    private fun ball() = with(context) {
        root.removeAllViews()
        val size = dp(if (mode == OverlayMode.MINI_BALL || status.active) 48 else 56)
        val running = status == SessionStatus.CONNECTING || status == SessionStatus.EXECUTING
        val strip = running && mode == OverlayMode.AUTO_HIDE && !hidden
        val width = if (strip) dp(if (resources.configuration.fontScale > 1.4f) 196 else 136) else size
        windowParams.width = width + dp(8)
        windowParams.height = size + dp(8)
        windowParams.gravity = Gravity.TOP or Gravity.LEFT
        windowParams.fitInsetsTypes = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
        windowParams.flags = LayoutParams.FLAG_NOT_FOCUSABLE
        if (mode == OverlayMode.SECURE_BALL) windowParams.flags = windowParams.flags or LayoutParams.FLAG_SECURE
        if (hidden || mode == OverlayMode.PASS_THROUGH) {
            windowParams.flags = windowParams.flags or LayoutParams.FLAG_NOT_TOUCHABLE
        }
        val bounds = available
        windowParams.x = if (right) (bounds.width() - windowParams.width).coerceAtLeast(0) else 0
        windowParams.y = ((bounds.height() - windowParams.height).coerceAtLeast(0) * fraction).toInt()
        val control = when (status) {
            SessionStatus.CONNECTING, SessionStatus.EXECUTING -> if (strip) stack(false).apply {
                action(ink, click = onStartStop)
                contentDescription = "${status.label}，停止会话"
                setPadding(dp(14), 0, 0, 0)
                put(label(status.label, 15, paper, true), w = 0, weight = 1f)
                put(icon(Glyph.STOP, fill = ink), w = dp(44), h = dp(48))
            } else icon(Glyph.STOP, "停止会话", ink, onStartStop)
            SessionStatus.ERROR -> icon(Glyph.RETRY, "连接中断，展开重试", paper) { expandPanel() }
            else -> Brand(context).apply {
                action(paper) { expandPanel() }
                setPadding(dp(10), dp(10), dp(10), dp(10))
                contentDescription = "${status.label}，展开指令条"
            }
        }
        control.elevation = dp(3).toFloat()
        drag(control)
        root.addView(control, FrameLayout.LayoutParams(width, size, Gravity.CENTER))
        update()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun drag(control: View) {
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var x = 0f
        var y = 0f
        var left = 0
        var top = 0
        var moved = false
        control.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    x = event.rawX
                    y = event.rawY
                    left = windowParams.x
                    top = windowParams.y
                    moved = false
                    view.isPressed = true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - x
                    val dy = event.rawY - y
                    if (moved || hypot(dx, dy) > slop) {
                        moved = true
                        view.isPressed = false
                        val b = available
                        windowParams.x = (left + dx.toInt()).coerceIn(0, (b.width() - windowParams.width).coerceAtLeast(0))
                        windowParams.y = (top + dy.toInt()).coerceIn(0, (b.height() - windowParams.height).coerceAtLeast(0))
                        update()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.isPressed = false
                    if (moved && event.actionMasked == MotionEvent.ACTION_UP) {
                        val b = available
                        right = windowParams.x + windowParams.width / 2 >= b.width() / 2
                        fraction = windowParams.y.toFloat() / (b.height() - windowParams.height).coerceAtLeast(1)
                        windowParams.x = if (right) (b.width() - windowParams.width).coerceAtLeast(0) else 0
                        update()
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                        root.post { if (view.isAttachedToWindow) view.performClick() }
                    }
                }
            }
            true
        }
    }

    fun expandPanel() {
        if (!attached || hidden) return
        expanded = true
        windowParams.width = min(dp(520), available.width() - dp(16))
        windowParams.height = LayoutParams.WRAP_CONTENT
        windowParams.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        windowParams.fitInsetsTypes = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime()
        windowParams.x = 0
        windowParams.y = dp(8)
        windowParams.flags = LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        if (draft.isNotEmpty() || mode == OverlayMode.SECURE_BALL) {
            windowParams.flags = windowParams.flags or LayoutParams.FLAG_SECURE
        }
        root.removeAllViews()
        val panel = with(context) {
            stack().apply {
                isFocusableInTouchMode = true
                background = shape(paper, 30, true)
                setPadding(dp(8), dp(6), dp(8), dp(8))
                put(stack(false).apply {
                    put(icon(Glyph.CLOSE, "收起指令条") { collapse() }, w = dp(48), h = dp(48))
                    put(label(status.label, 16, if (status == SessionStatus.ERROR) alert else muted).apply {
                        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                    }, w = 0, weight = 1f)
                    val symbol = when (status) {
                        SessionStatus.ERROR -> Glyph.RETRY
                        SessionStatus.DISCONNECTED -> Glyph.PLAY
                        else -> Glyph.STOP
                    }
                    val title = when (symbol) {
                        Glyph.RETRY -> "重新连接"
                        Glyph.PLAY -> "开始会话"
                        else -> "停止会话"
                    }
                    put(icon(symbol, title, if (status.active) ink else soft) {
                        collapse()
                        onStartStop()
                    }, w = dp(48), h = dp(48))
                })
                if (status != SessionStatus.CONNECTING && status != SessionStatus.EXECUTING) {
                    put(composer(), 6)
                }
            }
        }
        root.addView(panel)
        update()
        panel.translationY = dp(8).toFloat()
        panel.animate().translationY(0f).setDuration(160).start()
    }

    private fun composer() = with(context) {
        stack(false).apply {
            background = shape(soft, 28)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            val send = icon(Glyph.SEND, "发送", ink) {
                val instruction = draft.trim()
                if (instruction.isNotEmpty() && expanded) {
                    draft = ""
                    collapse()
                    onSendText(instruction)
                }
            }
            fun updateSend() {
                send.isEnabled = draft.isNotBlank()
                send.alpha = if (send.isEnabled) 1f else .3f
            }
            put(icon(Glyph.MIC, "语音输入") {
                collapse()
                context.startActivity(Intent(context, VoiceActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }, w = dp(48), h = dp(48))
            val input = EditText(context).apply {
                background = null
                hint = "输入指令"
                textSize = 17f
                setTextColor(ink)
                setHintTextColor(muted)
                setPadding(dp(4), 0, dp(4), 0)
                minimumHeight = dp(48)
                setSingleLine()
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
                    EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                filters = arrayOf(android.text.InputFilter.LengthFilter(4096))
                setText(draft)
                setSelection(length())
                doAfterTextChanged {
                    draft = it.toString()
                    updateSend()
                }
                setOnEditorActionListener { _, action, event ->
                    val enterUp = (action == EditorInfo.IME_ACTION_UNSPECIFIED || action == EditorInfo.IME_ACTION_NONE) &&
                        event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_UP
                    if ((action == EditorInfo.IME_ACTION_SEND || enterUp) && send.isEnabled && expanded) {
                        send.performClick()
                        true
                    } else {
                        false
                    }
                }
            }
            input.isFocusableInTouchMode = true
            input.setOnFocusChangeListener { _, focused ->
                if (focused && expanded) {
                    windowParams.flags = windowParams.flags or LayoutParams.FLAG_SECURE
                    update()
                }
            }
            put(input, w = 0, weight = 1f)
            updateSend()
            put(send, w = dp(48), h = dp(48))
        }
    }
}
