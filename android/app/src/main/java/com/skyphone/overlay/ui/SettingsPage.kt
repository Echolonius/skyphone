package com.skyphone.overlay.ui

import android.app.AlertDialog
import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import com.skyphone.overlay.MainActivity
import com.skyphone.overlay.OverlayLog
import com.skyphone.overlay.Page
import com.skyphone.overlay.input.SkyAccessibilityService
import com.skyphone.overlay.net.AuthManager
import com.skyphone.overlay.net.SkydiveApi
import com.skyphone.overlay.service.OverlayService
import java.net.URI

private fun LinearLayout.section(title: String) {
    put(context.label(title, 15, context.muted).apply { gravity = Gravity.START }, 26)
}

private fun LinearLayout.row(title: String, value: String = "", open: () -> Unit) {
    with(context) {
        put(stack(false).apply {
            action(radius = 12, click = open)
            minimumHeight = dp(60)
            setPadding(0, dp(8), 0, dp(8))
            put(label(title, 17).apply { gravity = Gravity.START }, w = 0, weight = 1f)
            if (value.isNotBlank()) put(label(value, 15, muted).apply {
                maxWidth = dp(resources.configuration.screenWidthDp.coerceAtMost(500) / 3)
            }, w = WRAP_CONTENT)
            put(icon(Glyph.NEXT).apply { alpha = .5f }, w = dp(26), h = dp(24))
        })
        put(View(this).apply { setBackgroundColor(edge) }, h = 1)
    }
}

private fun LinearLayout.field(title: String, placeholder: String, initial: String = ""): EditText {
    section(title)
    return with(context) {
        EditText(this).apply {
            hint = placeholder
            contentDescription = title
            setText(initial)
            setTextColor(ink)
            setHintTextColor(muted)
            textSize = 16f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            isSaveEnabled = false
            setSingleLine()
            minimumHeight = dp(56)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = shape(soft, 16)
        }.also { put(it, 10) }
    }
}

fun MainActivity.settingsPage(page: Page) = stack().apply {
    gravity = Gravity.TOP
    val title = when (page) {
        Page.ACCOUNT -> "账号"
        Page.NETWORK -> "网络"
        Page.TOOLS -> "诊断与测试"
        Page.LOG -> "最近日志"
        else -> "设置"
    }
    put(stack(false).apply {
        put(icon(Glyph.BACK, "返回") { back() }, w = dp(48), h = dp(48))
        put(label(title, 20, bold = true).apply { isAccessibilityHeading = true }, w = 0, weight = 1f)
        put(View(context), w = dp(48), h = dp(48))
    })
    val service = OverlayService.instance
    val accountLabel = when (account) {
        Account.MISSING -> "未连接"
        Account.EXPIRED -> "已过期"
        Account.READY -> "已连接"
    }
    when (page) {
        Page.SETTINGS -> {
            section("使用偏好")
            row("账号", accountLabel) { show(Page.ACCOUNT) }
            row("悬浮球", if (service != null) "关闭" else "未开启") {
                if (service == null) show(Page.HOME) else {
                    AlertDialog.Builder(context).setTitle("关闭悬浮球并结束会话？")
                        .setPositiveButton("关闭") { _, _ ->
                            service.stopSession("user_stop")
                            service.stopSelf()
                            show(Page.HOME)
                        }.setNegativeButton("取消", null).show()
                }
            }
            if (Build.VERSION.SDK_INT >= 34) {
                val single = prefs.getBoolean("single_app", false)
                row("共享范围", if (single) "每次询问" else "整个屏幕") {
                    prefs.edit().putBoolean("single_app", !single).apply()
                    show(page)
                }
            }
            row("重看新手引导") { startGuide() }
            section("系统权限")
            row("显示在其他应用上层", if (Settings.canDrawOverlays(context)) "已允许" else "未允许") {
                open(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
            row("无障碍服务", if (SkyAccessibilityService.instance != null) "已连接" else "未连接") {
                open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            row("通知", if (getSystemService(NotificationManager::class.java).areNotificationsEnabled()) "已开启" else "已关闭") {
                open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
            }
            section("高级")
            row("网络") { show(Page.NETWORK) }
            row("诊断与测试") { show(Page.TOOLS) }
        }
        Page.ACCOUNT -> {
            put(Brand(context), 44, dp(72), dp(72))
            put(label(accountLabel, 25, bold = true), 22)
            put(label("选择自己的 auth.json 文件。凭证仅保存在本机，原文件请妥善保管。", 16, muted), 18)
            put(button(if (busy) "正在导入…" else "选择账号文件", true) { pickAccount() }.apply { isEnabled = !busy }, 30)
            section("高级")
            row("从中转目录导入") {
                val file = AuthManager.stagingFile(context)
                runCatching {
                    require(file != null && file.isFile && file.length() <= 262144)
                    AuthManager.importAccount(context, file.readText())
                    val deleted = file.delete()
                    service?.accountReplaced()
                    refreshAccount()
                    show(page)
                    toast(if (deleted) "已导入并删除中转文件" else "已导入，请删除中转文件")
                }.onFailure { toast("未找到有效的 auth_import.json") }
            }
        }
        Page.NETWORK -> {
            val proxy = field("HTTP 代理", "留空使用账号配置或直连", prefs.getString("http_proxy", "").orEmpty())
            val endpoint = field("握手地址", SkydiveApi.DEFAULT_SD_URL, prefs.getString("sd_url", "").orEmpty())
            put(label("只使用可信地址。握手会发送账号凭证，保存后下次连接生效。", 16, muted), 18)
            put(button("保存", true) {
                val p = proxy.text.toString().trim()
                val url = endpoint.text.toString().trim().ifBlank { SkydiveApi.DEFAULT_SD_URL }
                if (p.isNotBlank() && runCatching {
                        val uri = URI(if (p.contains("://")) p else "http://$p")
                        uri.scheme == "http" && uri.host != null && uri.userInfo == null &&
                            uri.port in -1..65535 && uri.port != 0 && uri.path in listOf("", "/") &&
                            uri.query == null && uri.fragment == null
                    }.getOrDefault(false).not()) {
                    proxy.error = "请输入有效的 HTTP 代理"
                    proxy.requestFocus()
                } else if (!runCatching {
                        val uri = URI(url)
                        uri.scheme == "https" && uri.host != null && uri.userInfo == null && uri.port in -1..65535 && uri.port != 0
                    }.getOrDefault(false)) {
                    endpoint.error = "请输入有效的 HTTPS 地址"
                    endpoint.requestFocus()
                } else {
                    prefs.edit().putString("http_proxy", p).putString("sd_url", url).apply()
                    back()
                }
            }, 30)
            put(button("恢复默认值") {
                proxy.setText("")
                endpoint.setText(SkydiveApi.DEFAULT_SD_URL)
            }, 12)
        }
        Page.TOOLS -> {
            section("悬浮与共享")
            row("悬浮球模式", service?.mode?.label ?: "未开启") {
                if (service == null) toast("请先开启悬浮球")
                else AlertDialog.Builder(context).setTitle("悬浮球模式")
                    .setItems(OverlayMode.entries.map { it.label }.toTypedArray()) { _, i ->
                        service.changeMode(OverlayMode.entries[i])
                        show(page)
                    }.show()
            }
            row("保存当前画面") { confirmSnapshot() }
            row("防截屏测试") { open(Intent(context, SecureTestActivity::class.java)) }
            section("无障碍")
            val input = field("中文输入测试", "测试文字会出现在这里")
            input.inputType = InputType.TYPE_CLASS_TEXT
            row("输入「你好，Skyphone」") {
                input.requestFocus()
                input.postDelayed({
                    val svc = SkyAccessibilityService.instance
                    if (svc == null) toast("请先开启无障碍服务") else svc.typeText("你好，Skyphone")
                }, 250)
            }
            row("手势自检") {
                AlertDialog.Builder(context).setTitle("执行手势自检？")
                    .setMessage("将长按、滑动、缩放、返回并回到桌面。")
                    .setPositiveButton("开始") { _, _ ->
                        if (SkyAccessibilityService.instance == null || OverlayService.status.active) {
                            toast("请开启无障碍服务并先结束会话")
                        } else startForegroundService(Intent(context, OverlayService::class.java)
                            .setAction(OverlayService.ACTION_SELF_TEST))
                    }.setNegativeButton("取消", null).show()
            }
            row("最近日志") { show(Page.LOG) }
        }
        Page.LOG -> put(label(OverlayLog.snapshot().takeLast(40).reversed().joinToString("\n\n")
            .ifBlank { "暂无记录" }, 15, muted).apply { gravity = Gravity.START }, 22)
        else -> error("Unexpected settings page")
    }
}

fun android.app.Activity.confirmSnapshot() {
    if (!OverlayService.status.active) {
        android.widget.Toast.makeText(this, "请先开始共享屏幕", android.widget.Toast.LENGTH_SHORT).show()
        return
    }
    AlertDialog.Builder(this).setTitle("将画面保存到本机？")
        .setMessage("请先确认画面中没有敏感信息。")
        .setPositiveButton("保存") { _, _ -> OverlayService.instance?.saveCaptureSnapshot("manual") }
        .setNegativeButton("取消", null).show()
}
