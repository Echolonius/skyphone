package com.skyphone.overlay.ui

import android.app.AlertDialog
import android.os.SystemClock
import com.skyphone.overlay.MainActivity
import com.skyphone.overlay.Page
import com.skyphone.overlay.net.AuthManager
import com.skyphone.overlay.net.Credentials
import com.skyphone.overlay.net.Eligibility
import com.skyphone.overlay.net.FastestAccess
import com.skyphone.overlay.net.PlanLookup
import com.skyphone.overlay.net.SkydiveApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal class FastestPrompt(
    private val activity: MainActivity,
    private val scope: CoroutineScope,
) {
    private val prefs get() = activity.prefs
    private var job: Job? = null
    private var showUntil = 0L

    fun beforeAutomaticStart() {
        if (selected) showUntil = SystemClock.elapsedRealtime() + 1500
    }

    private var dialog: AlertDialog? = null
    var checking = false
        private set

    val selected get() = SkydiveApi.resolveModel(prefs.getString("speed_tier", null)) == SkydiveApi.ULTRAFAST_MODEL

    fun cancel() {
        job?.cancel()
        checking = false
        dialog?.dismiss()
        dialog = null
    }

    fun select(fast: Boolean) {
        cancel()
        prefs.edit().putString("speed_tier", if (fast) "ultrafast" else "default").apply()
        activity.show(Page.HOME)
        if (fast) request()
    }

    fun request(start: ((String) -> Unit)? = null) {
        cancel()
        val creds = AuthManager.load(activity)
        if (creds == null || creds.isExpired()) {
            activity.refreshAccount()
            activity.show(Page.HOME)
            return
        }
        val key = FastestAccess.accountKey(creds)
        if (prefs.getString(FastestAccess.ACK, null) == key) {
            verify(creds, start)
            return
        }
        dialog = AlertDialog.Builder(activity)
            .setTitle("Fastest")
            .setMessage(FastestAccess.NOTICE)
            .setNegativeButton("切回 Default") { _, _ -> select(false) }
            .setPositiveButton("了解并检查资格") { _, _ ->
                if (current(creds)) {
                    prefs.edit().putString(FastestAccess.ACK, key).apply()
                    verify(creds, start)
                } else activity.show(Page.HOME)
            }.show()
    }

    private fun current(creds: Credentials): Boolean {
        val active = AuthManager.load(activity) ?: return false
        return selected && !active.isExpired() && active.accountId == creds.accountId &&
            active.accessToken == creds.accessToken
    }

    private fun verify(creds: Credentials, start: ((String) -> Unit)?) {
        checking = true
        activity.show(Page.HOME)
        val proxy = prefs.getString("http_proxy", "").orEmpty()
        job = scope.launch {
            val result = PlanLookup.refresh(creds, proxy)
            // Leave the persistent warning visible before automatic screen consent covers it.
            if (start != null && result == Eligibility.MAX) delay(showUntil - SystemClock.elapsedRealtime())
            checking = false
            activity.refreshAccount()
            activity.show(Page.HOME)
            if (!current(creds)) return@launch
            if (result == Eligibility.MAX) {
                if (start == null) activity.toast("已确认 ChatGPT Pro Max 资格")
                else FastestAccess.handoff.issue(creds, result, prefs.getString(FastestAccess.ACK, null))
                    ?.let(start)
                return@launch
            }
            val reason = if (result == Eligibility.OTHER) FastestAccess.OTHER else FastestAccess.UNKNOWN
            dialog = AlertDialog.Builder(activity)
                .setTitle("Fastest 暂不可用")
                .setMessage("${FastestAccess.NOTICE}。\n\n$reason")
                .setNegativeButton("切回 Default") { _, _ -> select(false) }
                .setPositiveButton("重新检查") { _, _ -> request(start) }
                .show()
        }
    }
}
