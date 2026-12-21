package com.skyphone.overlay.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.view.OrientationEventListener
import com.skyphone.overlay.MainActivity
import com.skyphone.overlay.OverlayLog
import com.skyphone.overlay.capture.Geometry
import com.skyphone.overlay.capture.ProjectionCapturer
import com.skyphone.overlay.input.CommandExecutor
import com.skyphone.overlay.input.SkyAccessibilityService
import com.skyphone.overlay.net.AuthManager
import com.skyphone.overlay.net.SkydiveApi
import com.skyphone.overlay.net.SkydiveHttpException
import com.skyphone.overlay.ui.OverlayController
import com.skyphone.overlay.ui.OverlayMode
import com.skyphone.overlay.ui.SessionStatus
import com.skyphone.overlay.ui.active
import com.skyphone.overlay.R
import com.skyphone.overlay.webrtc.RemoteCommandUpdate
import com.skyphone.overlay.webrtc.RtcEvent
import com.skyphone.overlay.webrtc.SkydiveRtcClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

class OverlayService : Service() {

    companion object {
        const val ACTION_SHOW_OVERLAY = "com.skyphone.overlay.SHOW"
        const val ACTION_START_SESSION = "com.skyphone.overlay.START_SESSION"
        const val ACTION_STOP_SESSION = "com.skyphone.overlay.STOP_SESSION"
        const val ACTION_SEND_TEXT = "com.skyphone.overlay.SEND_TEXT"
        const val ACTION_SAVE_SNAPSHOT = "com.skyphone.overlay.SAVE_SNAPSHOT"
        const val ACTION_SET_MODE = "com.skyphone.overlay.SET_MODE"
        const val ACTION_SELF_TEST = "com.skyphone.overlay.SELF_TEST"

        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_TEXT = "text"
        const val EXTRA_TAG = "tag"
        const val EXTRA_MODE = "mode"

        private const val CHANNEL_ID = "skyphone_overlay"
        private const val NOTIF_ID = 1001

        @Volatile
        var instance: OverlayService? = null
            private set

        @Volatile
        var status: SessionStatus = SessionStatus.DISCONNECTED
            private set

        var accountRejected = false
            private set
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private var overlay: OverlayController? = null
    private var mediaProjection: MediaProjection? = null
    private var capturer: ProjectionCapturer? = null
    private var rtcClient: SkydiveRtcClient? = null
    private var executor: CommandExecutor? = null
    private var sessionJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var orientationListener: OrientationEventListener? = null
    private var displayListener: DisplayManager.DisplayListener? = null
    private var currentRotation: Int = -1
    private var commandJob: Job? = null
    private val commandChannel = Channel<Pair<List<RemoteCommandUpdate>, Long>>(Channel.UNLIMITED)
    private var hideRunnable: Runnable? = null
    private var lastCommandAtMs = 0L

    override fun onCreate() {
        super.onCreate()
        instance = this
        createNotificationChannel()
        startForegroundWithNotification("悬浮窗待命")
        if (Settings.canDrawOverlays(this)) {
            ensureOverlay()
        }
        scope.launch {
            for ((updates, receivedAt) in commandChannel) {
                val job = launch { processBatch(updates, receivedAt) }
                commandJob = job
                job.join()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SHOW_OVERLAY -> {
                startForegroundWithNotification("悬浮窗运行中")
                ensureOverlay()
            }
            ACTION_START_SESSION -> {
                val code = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                @Suppress("DEPRECATION")
                val data: Intent? = intent.getParcelableExtra(EXTRA_RESULT_DATA)
                val text = intent.getStringExtra(EXTRA_TEXT)
                if (code == Activity.RESULT_OK && data != null) {
                    runCatching { startSession(code, data, text) }.onFailure {
                        OverlayLog.e("屏幕共享启动失败", it)
                        stopSession("projection_failed")
                        setStatus(SessionStatus.ERROR)
                    }
                } else {
                    OverlayLog.w("MediaProjection 授权取消或数据为空")
                }
            }
            ACTION_STOP_SESSION -> stopSession("user_stop")
            ACTION_SEND_TEXT -> {
                val text = intent.getStringExtra(EXTRA_TEXT).orEmpty().trim()
                if (text.isNotEmpty()) sendUserInstruction(text)
            }
            ACTION_SAVE_SNAPSHOT -> {
                val tag = intent.getStringExtra(EXTRA_TAG) ?: "manual"
                saveCaptureSnapshot(tag)
            }
            ACTION_SET_MODE -> {
                val name = intent.getStringExtra(EXTRA_MODE) ?: OverlayMode.AUTO_HIDE.name
                runCatching { OverlayMode.valueOf(name) }.getOrNull()?.let { mode ->
                    overlay?.setMode(mode)
                }
            }
            ACTION_SELF_TEST -> runLocalSelfTest()
        }
        return START_STICKY
    }

    fun accountReplaced() {
        accountRejected = false
    }

    private fun requestCapture(instruction: String?) {
        requestedCapture = true
        pendingInstruction = instruction
        startActivity(Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(MainActivity.EXTRA_AUTO_REQUEST_CAPTURE, true)
        })
    }

    private var requestedCapture = false
    fun consumeCaptureRequest() = requestedCapture.also { requestedCapture = false }
    private var pendingInstruction: String? = null
    fun takePendingInstruction() = pendingInstruction.also { pendingInstruction = null }
    val mode get() = overlay?.mode ?: OverlayMode.AUTO_HIDE
    fun changeMode(next: OverlayMode) = overlay?.setMode(next)
    fun openPanel() = overlay?.expandPanel()
    fun voiceResult(text: String?) = overlay?.voiceResult(text)

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        overlay?.refresh()
    }

    private fun ensureOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            OverlayLog.w("未授予悬浮窗权限 SYSTEM_ALERT_WINDOW")
            return
        }
        if (overlay == null) {
            overlay = OverlayController(
                context = this,
                onStartStop = {
                    if (status.active) stopSession("overlay_button") else requestCapture(null)
                },
                onSendText = { text -> sendUserInstruction(text) },
            )
            overlay?.show()
            overlay?.setStatus(status)
        }
    }

    private fun setStatus(next: SessionStatus, notifText: String? = null) {
        status = next
        overlay?.setStatus(next)
        updateNotification(if (next == SessionStatus.ERROR) notifText ?: "连接中断，请重试" else next.label)
    }

    private fun startSession(resultCode: Int, data: Intent, initialText: String?) {
        if (status == SessionStatus.CONNECTING || status == SessionStatus.CONNECTED || status == SessionStatus.EXECUTING) {
            OverlayLog.w("会话已在运行，忽略重复开始请求")
            return
        }
        startForegroundWithNotification("正在共享屏幕…", projectionConsented = true)
        accountRejected = false
        val creds = AuthManager.load(this)
        if (creds == null || creds.isExpired()) {
            OverlayLog.e("账号缺失或已过期")
            setStatus(SessionStatus.ERROR, "缺少登录凭证")
            return
        }
        if (SkyAccessibilityService.instance == null) {
            OverlayLog.e("无障碍服务未连接，请先开启「Skyphone 操作助手」")
            setStatus(SessionStatus.ERROR, "无障碍服务未开启")
            return
        }

        val prefs = getSharedPreferences("skyphone_prefs", Context.MODE_PRIVATE)
        val sdUrl = prefs.getString("sd_url", SkydiveApi.DEFAULT_SD_URL) ?: SkydiveApi.DEFAULT_SD_URL
        val proxyPref = prefs.getString("http_proxy", "")?.trim().orEmpty()
        val proxyUrl = proxyPref.ifEmpty { creds.proxy.orEmpty() }

        setStatus(SessionStatus.CONNECTING)
        val model = SkydiveApi.resolveModel(prefs.getString("speed_tier", "default"))
        OverlayLog.i("Starting session model=$model")

        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = runCatching { mpm.getMediaProjection(resultCode, data) }
            .onFailure { OverlayLog.e("getMediaProjection 失败", it) }
            .getOrNull()
        if (projection == null) {
            setStatus(SessionStatus.ERROR, "屏幕共享失败，请重试")
            return
        }
        mediaProjection = projection

        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                OverlayLog.w("MediaProjection.Callback.onStop() triggered by system/user")
                handler.post { if (projection === mediaProjection) stopSession("projection_stopped") }
            }
        }, handler)

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "skyphone:overlay").apply {
            acquire(30 * 60 * 1000L)
        }

        lateinit var rtc: SkydiveRtcClient
        rtc = SkydiveRtcClient(this) { event ->
            handler.post { if (rtcClient === rtc) onRtcEvent(event) }
        }
        rtcClient = rtc
        val (helper, observer) = rtc.createCapturerObserver()
        val densityDpi = resources.displayMetrics.densityDpi
        val cap = ProjectionCapturer(projection, densityDpi)
        cap.initialize(helper, applicationContext, observer)
        capturer = cap

        val geo = Geometry.current(this)
        currentRotation = geo.rotation
        OverlayLog.i("Initial geometry: physical=${geo.physW}x${geo.physH} video=${geo.videoW}x${geo.videoH} rotation=${geo.rotation}")
        cap.startCapture(geo.videoW, geo.videoH, 15)
        registerRotationMonitor()

        executor = CommandExecutor(
            context = this,
            overlayBoundsProvider = { overlay?.currentBounds() },
            onAfterAction = { cap.nudgeFrame() },
            onStopCommand = {
                OverlayLog.i("Received computer.stop from model")
                hideRunnable?.let { handler.removeCallbacks(it) }
                hideRunnable = null
                overlay?.setExecutingHidden(false)
                setStatus(SessionStatus.CONNECTED)
            },
        )

        sessionJob = scope.launch {
            runCatching {
                rtc.connect(creds, sdUrl, proxyUrl, initialText, model)
            }.onFailure { e ->
                if (rtcClient !== rtc || e is kotlinx.coroutines.CancellationException) return@onFailure
                OverlayLog.e("Skydive 建联失败", e)
                stopSession("connection_failed")
                accountRejected = (e as? SkydiveHttpException)?.status == 401
                setStatus(SessionStatus.ERROR, if (accountRejected) "请重新连接账号" else "连接中断，请重试")
            }
        }
    }

    private fun onRtcEvent(event: RtcEvent) {
        when (event) {
            is RtcEvent.ChannelOpen -> {
                setStatus(SessionStatus.CONNECTED)
            }
            is RtcEvent.SessionCreated -> {
                setStatus(SessionStatus.CONNECTED)
                capturer?.nudgeFrame()
            }
            is RtcEvent.CommandBatch -> {
                commandChannel.trySend(event.updates to event.receivedAtMs)
            }
            is RtcEvent.StateChanged -> if (event.state.endsWith(": FAILED")) {
                stopSession("connection_failed")
                setStatus(SessionStatus.ERROR)
            }
            is RtcEvent.InputAccepted -> {
                if (status == SessionStatus.CONNECTED) awaitActions()
            }
            is RtcEvent.Info -> OverlayLog.i("Session update")
            is RtcEvent.ServerError -> {
                OverlayLog.e("Skydive server error")
                if (event.code == "rate_limit_exceeded") {
                    stopSession("rate_limit_exceeded")
                    setStatus(SessionStatus.ERROR, "额度不足，请稍后重试")
                } else {
                    overlay?.setExecutingHidden(false)
                    if (status == SessionStatus.EXECUTING) setStatus(SessionStatus.CONNECTED)
                    android.widget.Toast.makeText(this, "指令未完成，请重试", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
            is RtcEvent.ServerClosed -> {
                stopSession("server_closed")
                setStatus(SessionStatus.ERROR)
            }
        }
    }

    private suspend fun processBatch(updates: List<RemoteCommandUpdate>, receivedAtMs: Long) {
        val ex = executor ?: return
        val rtc = rtcClient ?: return
        val needsHide = updates.any { CommandExecutor.isPhysicalCommand(it.command) }
        if (needsHide) {
            lastCommandAtMs = SystemClock.elapsedRealtime()
            hideRunnable?.let { handler.removeCallbacks(it) }
            overlay?.setExecutingHidden(true)
            setStatus(SessionStatus.EXECUTING)
        }
        val batch = ex.executeBatch(updates, receivedAtMs)
        if (rtcClient !== rtc) return
        if (rtc.sendCommandResults(batch.results)) {
            OverlayLog.i(
                "Acked ${batch.results.size} results (batchAge=${SystemClock.elapsedRealtime() - receivedAtMs}ms, " +
                    "physical=${batch.physicalActions} totalActions=${ex.actionsExecuted.get()}, overlayIgnored=${ex.overlayClicksIgnored.get()})",
            )
        } else {
            OverlayLog.w("Failed to send ${batch.results.size} command results on DataChannel")
        }
        if (batch.stopRequested) {
            hideRunnable?.let { handler.removeCallbacks(it) }
            hideRunnable = null
            overlay?.setExecutingHidden(false)
            if (status == SessionStatus.EXECUTING) setStatus(SessionStatus.CONNECTED)
            return
        }
        if (needsHide || status == SessionStatus.EXECUTING) {
            val runnable = Runnable {
                overlay?.setExecutingHidden(false)
                if (status == SessionStatus.EXECUTING) {
                    setStatus(SessionStatus.CONNECTED)
                }
            }
            hideRunnable?.let { handler.removeCallbacks(it) }
            hideRunnable = runnable
            handler.postDelayed(runnable, 1800L)
        }
    }

    private fun awaitActions() {
        hideRunnable?.let { handler.removeCallbacks(it) }
        overlay?.setExecutingHidden(true)
        setStatus(SessionStatus.EXECUTING)
        hideRunnable = Runnable { overlay?.setExecutingHidden(false) }.also {
            handler.postDelayed(it, 1800L)
        }
    }

    private fun sendUserInstruction(text: String) {
        val rtc = rtcClient
        if (rtc == null || !rtc.isChannelOpen) {
            OverlayLog.w("会话未连接，先触发开始会话并携带任务")
            if (status.active) {
                stopSession("channel_closed")
                setStatus(SessionStatus.ERROR)
            }
            requestCapture(text)
            return
        }
        awaitActions()
        if (!rtc.sendTextInstruction(text, includeAndroidContext = true)) {
            hideRunnable?.let { handler.removeCallbacks(it) }
            hideRunnable = null
            overlay?.setExecutingHidden(false)
            stopSession("send_failed")
            setStatus(SessionStatus.ERROR)
        }
    }

    fun saveCaptureSnapshot(tag: String) {
        val cap = capturer
        if (cap == null) {
            OverlayLog.w("采屏尚未启动，无法保存画面")
            return
        }
        val dir = File(getExternalFilesDir("captures"), "").apply { mkdirs() }
        val file = File(dir, "android_overlay_${tag}_${System.currentTimeMillis()}.png")
        OverlayLog.i("Requesting capture snapshot")
        cap.requestSnapshot(file)
    }

    private fun registerRotationMonitor() {
        val dm = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) {}
            override fun onDisplayRemoved(displayId: Int) {}
            override fun onDisplayChanged(displayId: Int) {
                if (displayId != Display.DEFAULT_DISPLAY) return
                val geo = Geometry.current(this@OverlayService)
                if (geo.rotation != currentRotation) {
                    currentRotation = geo.rotation
                    OverlayLog.i(
                        "Display rotation changed -> ${geo.rotation}; " +
                            "physical=${geo.physW}x${geo.physH} video=${geo.videoW}x${geo.videoH}",
                    )
                    capturer?.changeCaptureFormat(geo.videoW, geo.videoH, 15)
                }
            }
        }
        displayListener = listener
        dm.registerDisplayListener(listener, handler)
    }

    private fun runLocalSelfTest() {
        scope.launch {
            val svc = SkyAccessibilityService.instance
            if (svc == null) {
                OverlayLog.e("自检失败：无障碍服务未开启")
                return@launch
            }
            val geo = Geometry.current(this@OverlayService)
            val cx = geo.physW / 2f
            val cy = geo.physH / 2f
            OverlayLog.i("=== Local self-test begin (${geo.physW}x${geo.physH}) ===")
            saveCaptureSnapshot("selftest_before")
            delay(300)
            OverlayLog.i("Self-test 1: right-click long press (600ms)")
            svc.tap(cx, cy, 600L)
            delay(500)
            OverlayLog.i("Self-test 2: continueStroke two-part swipe")
            svc.continuousStrokeTest(cx, cy + 300f)
            delay(500)
            OverlayLog.i("Self-test 3: multi-stroke pinch (2 fingers)")
            svc.pinch(cx, cy, 180f, 360f)
            delay(500)
            OverlayLog.i("Self-test 4: global BACK then HOME")
            svc.globalBack()
            delay(600)
            svc.globalHome()
            delay(800)
            saveCaptureSnapshot("selftest_after")
            OverlayLog.i("=== Local self-test end ===")
        }
    }

    private fun stopCaptureOnly() {
        displayListener?.let {
            val dm = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            runCatching { dm.unregisterDisplayListener(it) }
        }
        displayListener = null
        runCatching { capturer?.dispose() }
        capturer = null
        runCatching { rtcClient?.close() }
        rtcClient = null
    }

    fun stopSession(reason: String) {
        OverlayLog.i("Stopping session reason=$reason")
        commandJob?.cancel()
        commandJob = null
        while (commandChannel.tryReceive().isSuccess) { /* Drop commands for the stopped session. */ }
        sessionJob?.cancel()
        sessionJob = null
        hideRunnable?.let { handler.removeCallbacks(it) }
        overlay?.setExecutingHidden(false)
        stopCaptureOnly()
        runCatching { mediaProjection?.stop() }
        mediaProjection = null
        executor = null
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
        setStatus(SessionStatus.DISCONNECTED)
    }

    override fun onDestroy() {
        stopSession("service_destroyed")
        overlay?.hide()
        overlay = null
        scope.cancel()
        if (instance === this) {
            instance = null
            accountRejected = false
        }
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(CHANNEL_ID, "Skyphone 悬浮控制", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Skyphone 录屏与 Skydive 会话状态"
        }
        nm.createNotificationChannel(channel)
    }

    private fun startForegroundWithNotification(text: String, projectionConsented: Boolean = false) {
        val notif = buildNotification(text)
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (projectionConsented) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }
        } else {
            0
        }
        startForeground(NOTIF_ID, notif, type)
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        runCatching { nm.notify(NOTIF_ID, buildNotification(text)) }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, OverlayService::class.java).setAction(ACTION_STOP_SESSION),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Skyphone")
            .setContentText(text)
            .setSmallIcon(R.drawable.mark)
            .setOngoing(true)
            .setColor(Color.BLACK)
            .setContentIntent(openIntent)
            .setOnlyAlertOnce(true)
            .apply {
                if (status.active) addAction(Notification.Action.Builder(null, "停止会话", stopIntent).build())
            }
            .build()
    }
}
