package com.skyphone.overlay

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.method.ScrollingMovementMethod
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.skyphone.overlay.input.SkyAccessibilityService
import com.skyphone.overlay.net.AuthManager
import com.skyphone.overlay.net.SkydiveApi
import com.skyphone.overlay.service.OverlayService
import com.skyphone.overlay.ui.SecureTestActivity
import com.skyphone.overlay.ui.SessionStatus

class MainActivity : Activity() {

    companion object {
        const val EXTRA_AUTO_REQUEST_CAPTURE = "auto_request_capture"
        const val EXTRA_INITIAL_TEXT = "initial_text"
        private const val REQ_CAPTURE = 2001
    }

    private val density by lazy { resources.displayMetrics.density }
    private fun dp(v: Int): Int = (v * density + 0.5f).toInt()

    private lateinit var overlayPermStatus: TextView
    private lateinit var a11yPermStatus: TextView
    private lateinit var capturePermStatus: TextView
    private lateinit var authStatus: TextView
    private lateinit var proxyEdit: EditText
    private lateinit var endpointEdit: EditText
    private lateinit var taskEdit: EditText
    private lateinit var chineseTestEdit: EditText
    private lateinit var singleAppCheck: CheckBox
    private lateinit var logText: TextView
    private var pendingInitialText: String? = null
    @Volatile
    private var captureRequestInFlight: Boolean = false

    private val logListener: (String) -> Unit = {
        runOnUiThread {
            if (::logText.isInitialized) {
                logText.text = OverlayLog.snapshot().takeLast(35).joinToString("\n")
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_CAPTURE) return
        captureRequestInFlight = false
        if (resultCode == RESULT_OK && data != null) {
            capturePermStatus.text = "录屏授权：已授予（本次会话有效）"
            capturePermStatus.setTextColor(Color.parseColor("#15803D"))
            val svcIntent = Intent(this, OverlayService::class.java).apply {
                action = OverlayService.ACTION_START_SESSION
                putExtra(OverlayService.EXTRA_RESULT_CODE, resultCode)
                putExtra(OverlayService.EXTRA_RESULT_DATA, data)
                putExtra(OverlayService.EXTRA_TEXT, pendingInitialText)
            }
            startForegroundService(svcIntent)
            Toast.makeText(this, "已启动 Skydive 会话，可切到其他应用操作", Toast.LENGTH_SHORT).show()
        } else {
            capturePermStatus.text = "录屏授权：已取消"
            capturePermStatus.setTextColor(Color.parseColor("#B91C1C"))
            OverlayLog.w("用户取消了 MediaProjection 录屏授权")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OverlayLog.i("MainActivity created (SDK=${android.os.Build.VERSION.SDK_INT}, device=${android.os.Build.MODEL})")
        buildUi()
        OverlayLog.addListener(logListener)
        handleIntent(intent)
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_AUTO_REQUEST_CAPTURE, false) == true) {
            intent.removeExtra(EXTRA_AUTO_REQUEST_CAPTURE)
            if (OverlayService.status == SessionStatus.CONNECTING ||
                OverlayService.status == SessionStatus.CONNECTED ||
                OverlayService.status == SessionStatus.EXECUTING
            ) {
                OverlayLog.i("会话已在运行，跳过重复录屏授权请求")
                return
            }
            pendingInitialText = intent.getStringExtra(EXTRA_INITIAL_TEXT) ?: taskEdit.text.toString()
            requestScreenCapture()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatuses()
    }

    override fun onDestroy() {
        OverlayLog.removeListener(logListener)
        super.onDestroy()
    }

    private fun buildUi() {
        val prefs = getSharedPreferences("skyphone_prefs", Context.MODE_PRIVATE)
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.WHITE)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(32))
        }
        scroll.addView(root)

        root.addView(TextView(this).apply {
            text = "Skyphone 安卓悬浮窗"
            textSize = 24f
            setTextColor(Color.parseColor("#111111"))
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        })
        root.addView(TextView(this).apply {
            text = "本机 MediaProjection 采屏 → Skydive WebRTC → 无障碍触控注入"
            textSize = 13f
            setTextColor(Color.parseColor("#52525B"))
            setPadding(0, dp(4), 0, dp(20))
        })

        root.addView(sectionTitle("1. 权限引导（首次需全部开启）"))

        overlayPermStatus = addPermissionRow(root, "悬浮窗权限", "检查中...") {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName"),
            )
            startActivity(intent)
        }
        a11yPermStatus = addPermissionRow(root, "无障碍服务", "检查中...") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        root.addView(TextView(this).apply {
            text = "侧载提示（Android 13+）：若开启无障碍提示「受限制的设置」，请进入系统设置 → 应用 → Skyphone Overlay → 右上角菜单 → 允许受限制的设置；调试可用 adb appops 授权。"
            textSize = 11f
            setTextColor(Color.parseColor("#71717A"))
            setPadding(0, dp(4), 0, dp(8))
        })
        capturePermStatus = addPermissionRow(root, "录屏（MediaProjection）", "每次开始会话时系统弹窗确认") {
            pendingInitialText = taskEdit.text.toString().trim().ifEmpty { null }
            requestScreenCapture()
        }

        singleAppCheck = CheckBox(this).apply {
            text = "使用系统默认单应用采集弹窗（不勾选则默认整屏 MediaProjectionConfig）"
            textSize = 12f
            setTextColor(Color.parseColor("#27272A"))
            setPadding(0, dp(4), 0, dp(12))
        }
        root.addView(singleAppCheck)

        root.addView(sectionTitle("2. 会话与调试配置"))
        authStatus = TextView(this).apply {
            text = "登录凭证：检查中..."
            textSize = 13f
            setTextColor(Color.parseColor("#27272A"))
            setPadding(0, dp(4), 0, dp(6))
        }
        root.addView(authStatus)

        root.addView(outlineButton("从外部中转目录导入调试凭证（导入后立即删除中转文件）") {
            val creds = AuthManager.load(this)
            if (creds != null) {
                Toast.makeText(this, "导入成功（plan=${creds.planType}）", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "未找到 auth_import.json 或 auth.json", Toast.LENGTH_SHORT).show()
            }
            refreshStatuses()
        })

        root.addView(fieldLabel("HTTP 代理（可选，调试用 adb reverse tcp:7890 tcp:7890）"))
        proxyEdit = EditText(this).apply {
            hint = "如 http://127.0.0.1:7890 （留空直连）"
            setText(prefs.getString("http_proxy", ""))
            textSize = 13f
            setSingleLine(true)
        }
        root.addView(proxyEdit)

        root.addView(fieldLabel("Skydive 握手地址"))
        endpointEdit = EditText(this).apply {
            setText(prefs.getString("sd_url", SkydiveApi.DEFAULT_SD_URL))
            textSize = 13f
            setSingleLine(true)
        }
        root.addView(endpointEdit)

        val fastestCheck = CheckBox(this).apply {
            text = "Fastest 模式（model=sd-ultrafast，额度消耗最高 10×）"
            textSize = 12f
            setTextColor(Color.parseColor("#27272A"))
            isChecked = prefs.getString("speed_tier", "default") == "ultrafast"
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putString("speed_tier", if (checked) "ultrafast" else "default").apply()
                OverlayLog.i("Speed tier -> ${if (checked) "ultrafast (sd-ultrafast)" else "default (sd-fast)"}")
            }
        }
        root.addView(fastestCheck)

        root.addView(primaryButton("保存网络配置并显示悬浮球") {
            prefs.edit()
                .putString("http_proxy", proxyEdit.text.toString().trim())
                .putString("sd_url", endpointEdit.text.toString().trim().ifEmpty { SkydiveApi.DEFAULT_SD_URL })
                .apply()
            startForegroundService(Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_SHOW_OVERLAY))
            Toast.makeText(this, "悬浮球已显示，可拖动或点击展开", Toast.LENGTH_SHORT).show()
        })

        root.addView(sectionTitle("3. 发起 Skydive 任务"))
        taskEdit = EditText(this).apply {
            hint = "例如：打开设置，进入关于手机"
            textSize = 14f
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        root.addView(taskEdit)

        root.addView(primaryButton("开始会话并发送任务") {
            prefs.edit()
                .putString("http_proxy", proxyEdit.text.toString().trim())
                .putString("sd_url", endpointEdit.text.toString().trim().ifEmpty { SkydiveApi.DEFAULT_SD_URL })
                .apply()
            startForegroundService(Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_SHOW_OVERLAY))
            if (OverlayService.status == SessionStatus.CONNECTED || OverlayService.status == SessionStatus.EXECUTING) {
                val text = taskEdit.text.toString().trim()
                if (text.isNotEmpty()) {
                    startService(Intent(this, OverlayService::class.java).apply {
                        action = OverlayService.ACTION_SEND_TEXT
                        putExtra(OverlayService.EXTRA_TEXT, text)
                    })
                }
            } else {
                pendingInitialText = taskEdit.text.toString().trim().ifEmpty { null }
                requestScreenCapture()
            }
        })
        root.addView(outlineButton("停止会话") {
            startService(Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_STOP_SESSION))
        })

        root.addView(sectionTitle("4. 真机验证工具"))
        val toolRow1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        toolRow1.addView(outlineButton("保存采屏帧") {
            startService(Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_SAVE_SNAPSHOT))
        }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(6) })
        toolRow1.addView(outlineButton("FLAG_SECURE 测试页") {
            startActivity(Intent(this, SecureTestActivity::class.java))
        }, LinearLayout.LayoutParams(0, dp(44), 1f))
        root.addView(toolRow1)

        root.addView(fieldLabel("中文输入测试框（点击聚焦后点击下方按钮）"))
        chineseTestEdit = EditText(this).apply {
            hint = "点击这里聚焦输入框"
            textSize = 14f
        }
        root.addView(chineseTestEdit)
        root.addView(outlineButton("通过无障碍注入中文「你好，Skyphone」") {
            chineseTestEdit.requestFocus()
            chineseTestEdit.postDelayed({
                val svc = SkyAccessibilityService.instance
                if (svc == null) {
                    OverlayLog.e("中文测试失败：无障碍未开启")
                } else {
                    val mode = svc.typeText("你好，Skyphone")
                    OverlayLog.i("中文注入结果 mode=$mode currentText=${chineseTestEdit.text}")
                }
            }, 250)
        })

        root.addView(sectionTitle("状态日志（已脱敏）"))
        logText = TextView(this).apply {
            textSize = 10f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(Color.parseColor("#27272A"))
            setPadding(dp(10), dp(8), dp(10), dp(8))
            movementMethod = ScrollingMovementMethod()
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#F4F4F5"))
            }
            text = OverlayLog.snapshot().takeLast(35).joinToString("\n")
        }
        root.addView(logText)

        setContentView(scroll)
    }

    private fun requestScreenCapture() {
        if (captureRequestInFlight) {
            OverlayLog.w("录屏授权弹窗已在显示中，忽略重复请求")
            return
        }
        captureRequestInFlight = true
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val intent = if (singleAppCheck.isChecked) {
            OverlayLog.i("Launching MediaProjection consent (system default / single-app chooser)")
            mpm.createScreenCaptureIntent()
        } else {
            OverlayLog.i("Launching MediaProjection consent (MediaProjectionConfig.createConfigForDefaultDisplay)")
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_CAPTURE)
    }

    private fun refreshStatuses() {
        val overlayOk = Settings.canDrawOverlays(this)
        overlayPermStatus.text = if (overlayOk) "悬浮窗权限：已开启" else "悬浮窗权限：未开启"
        overlayPermStatus.setTextColor(Color.parseColor(if (overlayOk) "#15803D" else "#B45309"))

        val a11yOk = SkyAccessibilityService.instance != null || isAccessibilityEnabled()
        a11yPermStatus.text = if (SkyAccessibilityService.instance != null) {
            "无障碍服务：已连接"
        } else if (a11yOk) {
            "无障碍服务：已授权待连接"
        } else {
            "无障碍服务：未开启"
        }
        a11yPermStatus.setTextColor(Color.parseColor(if (a11yOk) "#15803D" else "#B45309"))

        val creds = AuthManager.load(this)
        authStatus.text = if (creds != null) {
            OverlayLog.lastRedactedSecret = creds.accessToken
            "登录凭证：已就绪 | plan=${creds.planType ?: "unknown"} | ${if (creds.isExpired()) "已过期" else "有效"} | 内置代理=${creds.proxy ?: "无"}"
        } else {
            "登录凭证：未导入（调试期可通过 adb push 到外部中转目录后点击上方导入）"
        }
    }

    private fun isAccessibilityEnabled(): Boolean {
        val expected = ComponentName(this, SkyAccessibilityService::class.java).flattenToString()
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    private fun sectionTitle(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 16f
        setTextColor(Color.parseColor("#111111"))
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        setPadding(0, dp(18), 0, dp(8))
    }

    private fun fieldLabel(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 12f
        setTextColor(Color.parseColor("#52525B"))
        setPadding(0, dp(8), 0, dp(4))
    }

    private fun addPermissionRow(
        parent: LinearLayout,
        label: String,
        initial: String,
        onClick: () -> Unit,
    ): TextView {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        val status = TextView(this).apply {
            text = initial
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btn = outlineButton(label) { onClick() }
        btn.layoutParams = LinearLayout.LayoutParams(dp(180), dp(40))
        row.addView(status)
        row.addView(btn)
        parent.addView(row)
        return status
    }

    private fun primaryButton(text: String, onClick: () -> Unit): Button = Button(this).apply {
        this.text = text
        textSize = 13f
        isAllCaps = false
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(Color.parseColor("#111111"))
        }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)).apply {
            topMargin = dp(8)
        }
        setOnClickListener { onClick() }
    }

    private fun outlineButton(text: String, onClick: () -> Unit): Button = Button(this).apply {
        this.text = text
        textSize = 12f
        isAllCaps = false
        setTextColor(Color.parseColor("#18181B"))
        background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(Color.WHITE)
            setStroke(dp(1), Color.parseColor("#D4D4D8"))
        }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42)).apply {
            topMargin = dp(6)
        }
        setOnClickListener { onClick() }
    }
}
