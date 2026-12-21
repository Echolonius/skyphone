package com.skyphone.overlay.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.text.method.ScrollingMovementMethod
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.skyphone.overlay.OverlayLog
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class OverlayMode(val label: String) {
    AUTO_HIDE("自动隐藏"),
    MINI_BALL("小悬浮球"),
    SECURE_BALL("SECURE"),
    PASS_THROUGH("穿透不拦截"),
}

enum class SessionStatus(val label: String) {
    DISCONNECTED("未连接"),
    CONNECTING("连接中"),
    CONNECTED("已连接"),
    EXECUTING("执行中"),
    ERROR("错误"),
}

@SuppressLint("ClickableViewAccessibility", "SetTextI18n")
class OverlayController(
    private val context: Context,
    private val onStartStop: () -> Unit,
    private val onSendText: (String) -> Unit,
    private val onOpenPermissions: () -> Unit,
    private val onSnapshot: () -> Unit,
    private val onSelfTest: () -> Unit,
    private val onModeChanged: (OverlayMode) -> Unit = {},
) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var attached = false
    private var expanded = false
    private var status = SessionStatus.DISCONNECTED
    private var mode = OverlayMode.AUTO_HIDE
    private var executingHide = false

    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density + 0.5f).toInt()

    private val root = FrameLayout(context)
    private lateinit var ballView: TextView
    private lateinit var panelView: LinearLayout
    private lateinit var statusBadge: TextView
    private lateinit var inputEdit: EditText
    private lateinit var startStopBtn: Button
    private lateinit var logView: TextView

    private val layoutParams = WindowManager.LayoutParams(
        dp(48),
        dp(48),
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = dp(360)
        y = dp(620)
    }

    private val logListener: (String) -> Unit = { line ->
        root.post {
            if (::logView.isInitialized && expanded) {
                val lines = OverlayLog.snapshot().takeLast(12)
                logView.text = lines.joinToString("\n")
                if (line.isNotEmpty()) {
                    logView.post { (logView.parent as? View)?.scrollTo(0, logView.height) }
                }
            }
        }
    }

    fun show() {
        if (attached) return
        buildViews()
        renderCollapsed()
        runCatching {
            wm.addView(root, layoutParams)
            attached = true
            OverlayLog.addListener(logListener)
        }.onFailure {
            OverlayLog.e("添加悬浮窗失败: ${it.message}")
        }
    }

    fun hide() {
        if (!attached) return
        OverlayLog.removeListener(logListener)
        runCatching { wm.removeView(root) }
        attached = false
    }

    fun setStatus(next: SessionStatus) {
        val wasActive = status != SessionStatus.DISCONNECTED && status != SessionStatus.ERROR
        val isActive = next != SessionStatus.DISCONNECTED && next != SessionStatus.ERROR
        status = next
        root.post {
            if (!isActive && executingHide) {
                executingHide = false
                root.visibility = View.VISIBLE
            }
            if (::statusBadge.isInitialized) {
                statusBadge.text = next.label
                val color = when (next) {
                    SessionStatus.DISCONNECTED -> "#666666"
                    SessionStatus.CONNECTING -> "#B45309"
                    SessionStatus.CONNECTED -> "#15803D"
                    SessionStatus.EXECUTING -> "#1D4ED8"
                    SessionStatus.ERROR -> "#B91C1C"
                }
                statusBadge.setTextColor(Color.parseColor(color))
                if (expanded) {
                    startStopBtn.text = if (isActive) "停止会话" else "开始会话"
                }
                ballView.text = when (next) {
                    SessionStatus.EXECUTING -> "●"
                    SessionStatus.CONNECTED -> "S"
                    SessionStatus.CONNECTING -> "…"
                    SessionStatus.ERROR -> "!"
                    SessionStatus.DISCONNECTED -> "S"
                }
            }
            if (isActive && !wasActive && expanded) {
                collapse()
            } else if (!expanded && wasActive != isActive) {
                applyBallSize()
                applyModeFlags()
                safeUpdateLayout()
            }
        }
    }

    fun setExecutingHidden(hidden: Boolean) {
        if (mode != OverlayMode.AUTO_HIDE) return
        if (executingHide == hidden) return
        executingHide = hidden
        root.post {
            if (hidden) {
                collapse()
                layoutParams.flags = layoutParams.flags or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                root.visibility = View.GONE
                safeUpdateLayout()
            } else {
                root.visibility = View.VISIBLE
                applyModeFlags()
                safeUpdateLayout()
            }
        }
    }

    fun setMode(next: OverlayMode) {
        mode = next
        executingHide = false
        root.post {
            root.visibility = View.VISIBLE
            if (expanded && next != OverlayMode.AUTO_HIDE) collapse()
            applyModeFlags()
            applyBallSize()
            safeUpdateLayout()
            onModeChanged(next)
            OverlayLog.i("Overlay mode -> ${next.label}")
        }
    }

    fun currentBounds(): Rect? {
        if (!attached || root.visibility != View.VISIBLE) return null
        val out = IntArray(2)
        root.getLocationOnScreen(out)
        val w = if (root.width > 0) root.width else layoutParams.width
        val h = if (root.height > 0) root.height else layoutParams.height
        return Rect(out[0] - dp(4), out[1] - dp(4), out[0] + w + dp(4), out[1] + h + dp(4))
    }

    fun expandPanel() {
        root.post {
            if (!attached || executingHide) return@post
            if (expanded) return@post
            expanded = true
            root.removeAllViews()
            root.addView(panelView)
            val screenW = wm.maximumWindowMetrics.bounds.width()
            layoutParams.width = min(dp(340), screenW - dp(24))
            layoutParams.height = WindowManager.LayoutParams.WRAP_CONTENT
            layoutParams.x = layoutParams.x.coerceIn(dp(8), max(dp(8), screenW - layoutParams.width - dp(8)))
            layoutParams.flags = (layoutParams.flags and
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv() and
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv())
            safeUpdateLayout()
            setStatus(status)
            logView.text = OverlayLog.snapshot().takeLast(12).joinToString("\n")
        }
    }

    fun collapse() {
        if (!expanded) return
        expanded = false
        hideKeyboard()
        renderCollapsed()
    }

    private fun renderCollapsed() {
        root.removeAllViews()
        root.addView(ballView)
        applyBallSize()
        applyModeFlags()
        safeUpdateLayout()
    }

    private fun isSessionActive(): Boolean =
        status != SessionStatus.DISCONNECTED && status != SessionStatus.ERROR

    private fun applyBallSize() {
        val mini = mode != OverlayMode.AUTO_HIDE || isSessionActive()
        val size = if (mini) dp(30) else dp(48)
        layoutParams.width = size
        layoutParams.height = size
        ballView.textSize = if (mini) 9f else 16f
        val bounds = wm.maximumWindowMetrics.bounds
        if (layoutParams.x + size > bounds.width()) {
            layoutParams.x = (bounds.width() - size - dp(8)).coerceAtLeast(0)
        }
    }

    private fun safeUpdateLayout() {
        if (!attached) return
        val bounds = wm.maximumWindowMetrics.bounds
        if (layoutParams.width > 0) {
            layoutParams.x = layoutParams.x.coerceIn(0, (bounds.width() - layoutParams.width).coerceAtLeast(0))
        }
        if (layoutParams.height > 0) {
            layoutParams.y = layoutParams.y.coerceIn(0, (bounds.height() - layoutParams.height).coerceAtLeast(0))
        }
        runCatching { wm.updateViewLayout(root, layoutParams) }
    }

    private fun applyModeFlags() {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (mode == OverlayMode.SECURE_BALL) {
            flags = flags or WindowManager.LayoutParams.FLAG_SECURE
        }
        if (mode == OverlayMode.PASS_THROUGH) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        layoutParams.flags = flags
    }

    private fun hideKeyboard() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(root.windowToken, 0)
    }

    private fun buildViews() {
        ballView = TextView(context).apply {
            text = "S"
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#111111"))
                setStroke(dp(1), Color.parseColor("#FFFFFF"))
            }
            elevation = dp(8).toFloat()
        }

        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var moved = false

        ballView.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startX = layoutParams.x
                    startY = layoutParams.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (!moved && (abs(dx) > touchSlop || abs(dy) > touchSlop)) moved = true
                    if (moved) {
                        val bounds = wm.maximumWindowMetrics.bounds
                        layoutParams.x = (startX + dx.toInt()).coerceIn(0, bounds.width() - layoutParams.width)
                        layoutParams.y = (startY + dy.toInt()).coerceIn(0, bounds.height() - layoutParams.height)
                        wm.updateViewLayout(root, layoutParams)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        expandPanel()
                    } else {
                        val bounds = wm.maximumWindowMetrics.bounds
                        val mid = layoutParams.x + layoutParams.width / 2
                        layoutParams.x = if (mid < bounds.width() / 2) dp(8) else bounds.width() - layoutParams.width - dp(8)
                        wm.updateViewLayout(root, layoutParams)
                    }
                    true
                }
                else -> false
            }
        }

        panelView = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(Color.WHITE)
                setStroke(dp(1), Color.parseColor("#E4E4E7"))
            }
            elevation = dp(16).toFloat()
        }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(context).apply {
            text = "Skyphone"
            textSize = 17f
            setTextColor(Color.parseColor("#111111"))
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        statusBadge = TextView(context).apply {
            text = status.label
            textSize = 12f
            setPadding(dp(8), 0, dp(8), 0)
        }
        val collapseBtn = smallButton("收起") { collapse() }
        header.addView(title)
        header.addView(statusBadge)
        header.addView(collapseBtn)
        panelView.addView(header)

        val inputRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(6))
        }
        inputEdit = EditText(context).apply {
            hint = "输入任务，如：打开设置"
            textSize = 13f
            setTextColor(Color.parseColor("#111111"))
            setHintTextColor(Color.parseColor("#9CA3AF"))
            setSingleLine(true)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#F4F4F5"))
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f).apply {
                marginEnd = dp(8)
            }
        }
        val sendBtn = primaryButton("发送") {
            val text = inputEdit.text.toString().trim()
            if (text.isNotEmpty()) {
                onSendText(text)
                inputEdit.text.clear()
                hideKeyboard()
                collapse()
            }
        }
        inputRow.addView(inputEdit)
        inputRow.addView(sendBtn)
        panelView.addView(inputRow)

        startStopBtn = primaryButton(if (status == SessionStatus.DISCONNECTED || status == SessionStatus.ERROR) "开始会话" else "停止会话") {
            onStartStop()
        }
        panelView.addView(startStopBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42)))

        val modeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, dp(2))
        }
        for (m in OverlayMode.entries) {
            val b = smallButton(m.label) { setMode(m) }
            modeRow.addView(b, LinearLayout.LayoutParams(0, dp(34), 1f).apply {
                marginEnd = dp(4)
            })
        }
        panelView.addView(modeRow)

        val toolRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, dp(6))
        }
        toolRow.addView(smallButton("保存采屏帧") {
            collapse()
            root.postDelayed({ onSnapshot() }, 350L)
        }, LinearLayout.LayoutParams(0, dp(34), 1f).apply { marginEnd = dp(4) })
        toolRow.addView(smallButton("自检手势") { onSelfTest() }, LinearLayout.LayoutParams(0, dp(34), 1f).apply { marginEnd = dp(4) })
        toolRow.addView(smallButton("权限引导") { onOpenPermissions() }, LinearLayout.LayoutParams(0, dp(34), 1f))
        panelView.addView(toolRow)

        logView = TextView(context).apply {
            textSize = 10f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(Color.parseColor("#3F3F46"))
            setPadding(dp(8), dp(6), dp(8), dp(6))
            movementMethod = ScrollingMovementMethod()
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(Color.parseColor("#FAFAFA"))
            }
        }
        val scroll = ScrollView(context).apply {
            addView(logView)
        }
        panelView.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(130)))
    }

    private fun primaryButton(label: String, onClick: () -> Unit): Button = Button(context).apply {
        text = label
        textSize = 13f
        isAllCaps = false
        setTextColor(Color.WHITE)
        setPadding(dp(14), 0, dp(14), 0)
        background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(Color.parseColor("#111111"))
        }
        setOnClickListener { onClick() }
    }

    private fun smallButton(label: String, onClick: () -> Unit): Button = Button(context).apply {
        text = label
        textSize = 11f
        isAllCaps = false
        setTextColor(Color.parseColor("#18181B"))
        setPadding(dp(6), 0, dp(6), 0)
        background = GradientDrawable().apply {
            cornerRadius = dp(8).toFloat()
            setColor(Color.parseColor("#F4F4F5"))
            setStroke(dp(1), Color.parseColor("#E4E4E7"))
        }
        setOnClickListener { onClick() }
    }
}
