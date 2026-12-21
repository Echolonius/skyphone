package com.skyphone.overlay

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.*
import android.view.ViewGroup.LayoutParams.*
import android.widget.*
import com.skyphone.overlay.input.SkyAccessibilityService
import com.skyphone.overlay.net.AuthManager
import com.skyphone.overlay.net.SkydiveApi
import com.skyphone.overlay.service.OverlayService
import com.skyphone.overlay.ui.*
import kotlinx.coroutines.*

enum class Page { HOME, GUIDE, SETTINGS, ACCOUNT, NETWORK, TOOLS, LOG }

class MainActivity : Activity() {
    companion object {
        const val EXTRA_AUTO_REQUEST_CAPTURE = "auto_request_capture"
        private const val CAPTURE = 201
        private const val IMPORT = 202
        private const val NOTIFY = 203
    }

    val prefs by lazy { getSharedPreferences("skyphone_prefs", MODE_PRIVATE) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var frame: FrameLayout
    private var page = Page.HOME
    private var stage = 0
    private var replay = false
    private var accountFromHome = false
    var account = Account.MISSING
        private set
    private var cancelled = false
    private var capturing = false
    private var waiting: Step? = null
    private var initialText: String? = null
    private var rendered: Step? = null
    private var resumed = false
    var busy = false
        private set
    private val status get() = OverlayService.status
    private fun step() = nextStep(status, account, Settings.canDrawOverlays(this),
        SkyAccessibilityService.instance != null, OverlayService.instance != null, cancelled)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setDecorFitsSystemWindows(false)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        frame = FrameLayout(this).apply {
            setBackgroundColor(paper)
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or
                    WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
        setContentView(frame)
        page = if (prefs.getBoolean("guided", false)) Page.HOME else Page.GUIDE
        savedInstanceState?.let {
            page = Page.valueOf(it.getString("page")!!)
            stage = it.getInt("stage")
            cancelled = it.getBoolean("cancelled")
            capturing = it.getBoolean("capturing")
            replay = it.getBoolean("replay")
            accountFromHome = it.getBoolean("accountFromHome")
            waiting = it.getString("waiting")?.let(Step::valueOf)
        }
        initialText = lastNonConfigurationInstance as? String
        onBackInvokedDispatcher.registerOnBackInvokedCallback(0) { back() }
        refreshAccount()
        show(page)
        if (savedInstanceState == null) handle(intent)
    }

    override fun onRetainNonConfigurationInstance(): Any? = initialText

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("page", page.name)
        out.putInt("stage", stage)
        out.putBoolean("replay", replay)
        out.putBoolean("accountFromHome", accountFromHome)
        out.putBoolean("cancelled", cancelled)
        out.putBoolean("capturing", capturing)
        out.putString("waiting", waiting?.name)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent) {
        if (intent.getBooleanExtra(EXTRA_AUTO_REQUEST_CAPTURE, false) && !status.active && !capturing &&
            OverlayService.instance?.consumeCaptureRequest() == true) {
            intent.removeExtra(EXTRA_AUTO_REQUEST_CAPTURE)
            initialText = OverlayService.instance?.takePendingInstruction()
            refreshAccount()
            show(Page.HOME)
            if (step() in listOf(Step.READY, Step.FLOATING, Step.CANCELLED, Step.RETRY)) capture()
        } else if (status.active && !capturing) show(Page.HOME)
    }

    fun refreshAccount() {
        val creds = AuthManager.load(this)
        account = when {
            creds == null -> Account.MISSING
            creds.isExpired() || OverlayService.accountRejected -> Account.EXPIRED
            else -> Account.READY
        }
    }

    private val refresh = object : Runnable {
        override fun run() {
            if (!resumed) return
            if (page == Page.HOME) {
                val current = step()
                if (current != rendered) show(Page.HOME)
                if (waiting == Step.ACCESS && SkyAccessibilityService.instance != null) {
                    waiting = null
                    if (current == Step.READY) enableBall()
                }
            }
            frame.removeCallbacks(this)
            if (page == Page.HOME) frame.postDelayed(this, 500)
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        refreshAccount()
        if (page == Page.SETTINGS || page == Page.ACCOUNT && !busy) show(page)
        if (page == Page.HOME && waiting == Step.OVERLAY) {
            waiting = null
            if (step() == Step.READY) enableBall()
        }
        frame.removeCallbacks(refresh)
        refresh.run()
    }

    override fun onPause() {
        resumed = false
        frame.removeCallbacks(refresh)
        super.onPause()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    fun back() {
        when (page) {
            Page.GUIDE -> if (stage == 0) finishGuide() else {
                stage--
                show(Page.GUIDE)
            }
            Page.HOME -> {
                initialText = null
                cancelled = false
                waiting = null
                moveTaskToBack(true)
            }
            Page.SETTINGS -> show(Page.HOME)
            Page.LOG -> show(Page.TOOLS)
            Page.ACCOUNT -> show(if (accountFromHome) Page.HOME else Page.SETTINGS)
            else -> show(Page.SETTINGS)
        }
    }

    fun startGuide() {
        stage = 0
        replay = true
        show(Page.GUIDE)
    }

    private fun finishGuide() {
        prefs.edit().putBoolean("guided", true).apply()
        show(if (replay) Page.SETTINGS else Page.HOME)
    }

    fun show(target: Page) {
        if (target == Page.ACCOUNT) accountFromHome = page == Page.HOME || page == Page.ACCOUNT && accountFromHome
        if (target != page) window.insetsController?.hide(WindowInsets.Type.ime())
        page = target
        frame.removeCallbacks(refresh)
        if (resumed && page == Page.HOME) frame.postDelayed(refresh, 500)
        if (page in setOf(Page.NETWORK, Page.LOG, Page.ACCOUNT)) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val content = when (target) {
            Page.HOME -> home()
            Page.GUIDE -> guide(stage, {
                if (stage == 3) finishGuide() else {
                    stage++
                    show(Page.GUIDE)
                }
            }, ::finishGuide)
            else -> settingsPage(target)
        }
        val margin = if (resources.configuration.screenWidthDp < 360) 16 else 24
        content.setPadding(dp(margin), dp(10), dp(margin), dp(28))
        val scroller = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            addView(content)
        }
        frame.removeAllViews()
        frame.addView(scroller, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER).apply {
            val limit = if (wide && page == Page.HOME) 780 else 520
            if (resources.configuration.screenWidthDp > limit) width = dp(limit)
        })
        scroller.alpha = .55f
        scroller.animate().alpha(1f).setDuration(160).start()
    }

    private val wide get() = resources.configuration.screenWidthDp >= 560 &&
        resources.configuration.screenHeightDp < 520

    private fun home() = stack().apply {
        val current = step()
        rendered = current
        val fast = SkydiveApi.resolveModel(prefs.getString("speed_tier", null)) == SkydiveApi.ULTRAFAST_MODEL
        put(stack(false).apply {
            put(label("Skyphone", 22, bold = true).apply { gravity = Gravity.START }, w = 0, weight = 1f)
            put(icon(Glyph.SETTINGS, "设置", soft) { show(Page.SETTINGS) }, w = dp(48), h = dp(48))
        })
        val identity = stack().apply {
            val size = if (wide) 74 else 112
            put(Brand(context), w = dp(size), h = dp(size))
            put(label(current.title, if (wide) 24 else 30, bold = true).apply {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                isAccessibilityHeading = true
            }, if (wide) 14 else 28)
        }
        val controls = stack().apply {
            val vertical = !wide && resources.configuration.fontScale > 1.55f
            put(stack(vertical).apply {
                background = shape(soft, 28)
                setPadding(dp(4), dp(4), dp(4), dp(4))
                for (option in listOf("Default", "Fastest")) {
                    val selected = (option == "Fastest") == fast
                    val item = label(option, 16, if (selected) ink else muted, selected).apply {
                        isSelected = selected
                        action(if (selected) paper else android.graphics.Color.TRANSPARENT) {
                            if (!selected) {
                                prefs.edit().putString("speed_tier", if (fast) "default" else "ultrafast").apply()
                                show(Page.HOME)
                            }
                        }
                        if (selected) elevation = dp(1).toFloat()
                    }
                    if (vertical) put(item) else put(item, w = 0, weight = 1f)
                }
            }, w = if (wide) MATCH_PARENT else minOf(dp(260), dp(resources.configuration.screenWidthDp - 48)))
            val hint = listOfNotNull(if (fast) "用量最高约 10×" else null,
                if (status.active) "切换速度下次会话生效" else null).joinToString(" · ")
            put(label(hint, 15, muted).apply { minimumHeight = dp(28) }, 6)
            put(button(if (capturing) "等待授权…" else current.action, true) {
                if (current == step() && !capturing) proceed(current)
            }.apply { isEnabled = !capturing }, 16)
        }
        if (wide) {
            put(stack(false).apply {
                put(identity, w = 0, weight = 1f)
                put(View(context), w = dp(20), h = 1)
                put(controls, w = 0, weight = 1f)
            }, 12, weight = 1f)
        } else {
            put(View(context), h = dp(24), weight = 1f)
            put(identity)
            put(View(context), h = dp(36), weight = 1.15f)
            put(controls)
        }
    }

    private fun proceed(current: Step) {
        when (current) {
            Step.ACCOUNT, Step.EXPIRED -> show(Page.ACCOUNT)
            Step.OVERLAY, Step.ACCESS -> {
                val overlay = current == Step.OVERLAY
                AlertDialog.Builder(this)
                    .setTitle(current.title)
                    .setMessage(if (overlay) "在系统列表里选择 Skyphone，允许在其他应用上层显示指令条。"
                        else "在已安装的服务中开启 Skyphone，允许它按你的指令点按、滑动和输入文字。")
                    .setPositiveButton("前往设置") { _, _ ->
                        waiting = current
                        open(if (overlay) Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                            else Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }.setNegativeButton("稍后", null).show()
            }
            Step.READY -> enableBall()
            Step.FLOATING -> if (initialText != null) capture() else {
                OverlayService.instance?.openPanel()
                moveTaskToBack(true)
            }
            Step.CONNECTING, Step.LIVE, Step.RUNNING -> OverlayService.instance?.stopSession("user_stop")
            Step.CANCELLED, Step.RETRY -> capture()
        }
    }

    private fun enableBall() {
        if (!prefs.getBoolean("asked_notify", false) &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            prefs.edit().putBoolean("asked_notify", true).apply()
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFY)
        } else showBall()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == NOTIFY) showBall()
    }

    private fun showBall() {
        if (step() != Step.READY) return
        if (initialText != null) capture()
        else startForegroundService(Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_SHOW_OVERLAY))
    }

    fun open(intent: Intent) {
        runCatching { startActivity(intent) }.onFailure { toast("无法打开，请从系统设置进入") }
    }

    fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    @Suppress("DEPRECATION")
    fun pickAccount() {
        if (busy) return
        runCatching {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }, IMPORT)
        }.onFailure { toast("未找到文件选择器") }
    }

    @Suppress("DEPRECATION")
    private fun capture() {
        if (capturing || status.active) return
        capturing = true
        show(Page.HOME)
        val manager = getSystemService(MediaProjectionManager::class.java)
        runCatching {
            val request = if (Build.VERSION.SDK_INT >= 34 && !prefs.getBoolean("single_app", false)) {
                manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            } else manager.createScreenCaptureIntent()
            startActivityForResult(request, CAPTURE)
        }.onFailure {
            capturing = false
            cancelled = true
            show(Page.HOME)
        }
    }

    @Deprecated("Activity result API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == IMPORT) {
            if (resultCode != RESULT_OK) return
            val uri = data?.data ?: return
            busy = true
            show(Page.ACCOUNT)
            scope.launch {
                val imported = withContext(Dispatchers.IO) {
                    runCatching {
                        require(uri.scheme == "content")
                        val raw = contentResolver.openInputStream(uri)!!.use { it.readNBytes(262145) }
                        require(raw.size <= 262144)
                        AuthManager.importAccount(applicationContext, raw.decodeToString())
                    }.isSuccess
                }
                busy = false
                if (imported) OverlayService.instance?.accountReplaced()
                refreshAccount()
                if (page == Page.ACCOUNT) {
                    if (imported) back() else show(Page.ACCOUNT)
                }
                toast(if (imported) "账号已连接" else "文件无效或已过期，请重新选择")
            }
        } else if (requestCode == CAPTURE) {
            capturing = false
            cancelled = resultCode != RESULT_OK || data == null
            if (!cancelled) {
                startForegroundService(Intent(this, OverlayService::class.java).apply {
                    action = OverlayService.ACTION_START_SESSION
                    putExtra(OverlayService.EXTRA_RESULT_CODE, resultCode)
                    putExtra(OverlayService.EXTRA_RESULT_DATA, data)
                    putExtra(OverlayService.EXTRA_TEXT, initialText)
                })
                initialText = null
                moveTaskToBack(true)
            }
            show(Page.HOME)
        }
    }
}
