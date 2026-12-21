package com.skyphone.overlay.net

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.verify.domain.DomainVerificationManager
import android.content.pm.verify.domain.DomainVerificationUserState
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import com.skyphone.overlay.BuildConfig
import kotlinx.coroutines.*
import org.json.JSONObject
import java.security.KeyStore
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val ALIAS = "skyphone.oidc"
private const val PENDING = "pending"
private const val SESSION = "identity"

// A single encrypted attempt survives browser process eviction. Never persist the callback or tokens.
private class Vault(context: Context, private val binding: String) {
    private val prefs = context.getSharedPreferences(ALIAS, Context.MODE_PRIVATE)
    private val key by lazy {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        store.getKey(ALIAS, null) as? SecretKey ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    fun save(name: String, json: JSONObject) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD("$binding:$name".toByteArray())
        val bytes = cipher.iv + cipher.doFinal(json.toString().toByteArray())
        check(prefs.edit().putString(name, Base64.getEncoder().encodeToString(bytes)).commit())
    }

    fun read(name: String): JSONObject? {
        val raw = prefs.getString(name, null) ?: return null
        return runCatching {
            val bytes = Base64.getDecoder().decode(raw)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
            cipher.updateAAD("$binding:$name".toByteArray())
            JSONObject(String(cipher.doFinal(bytes, 12, bytes.size - 12)))
        }.getOrNull()
    }

    fun remove(name: String) = prefs.edit().remove(name).commit()
}

// Main-thread state shared across activity recreation. Only network/verification work runs on IO.
class SignIn private constructor(private val context: Context) {
    companion object {
        private var instance: SignIn? = null
        fun get(context: Context) = instance ?: SignIn(context.applicationContext).also { instance = it }
    }

    private val oidc = ChatGptOidc(BuildConfig.CHATGPT_CLIENT_ID, BuildConfig.CHATGPT_REDIRECT)
    private val vault = Vault(context, oidc.clientId + "|" + oidc.redirect)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var exchange: Job? = null
    private val pending = PendingLogin(oidc, vault.read(PENDING)) { record ->
        if (record == null) vault.remove(PENDING) else {
            vault.save(PENDING, record)
            true
        }
    }
    private var expires = vault.read(SESSION)?.optLong("expires") ?: 0L
    val signedIn get() = expires > System.currentTimeMillis()
    val expired get() = expires > 0 && !signedIn
    val waiting get() = pending.current != null
    val exchanging get() = exchange?.isActive == true
    val configured get() = oidc.clientId.isNotEmpty()
    var message = ""
        private set
    private var completed = false
    var onResult: ((Boolean) -> Unit)? = null
        set(value) {
            field = value
            if (completed && value != null) {
                completed = false
                value(signedIn)
            }
        }

    private fun verified() = configured && runCatching {
        val manager = context.getSystemService(DomainVerificationManager::class.java)
        val links = manager.getDomainVerificationUserState(context.packageName)
        links != null && links.isLinkHandlingAllowed &&
            links.hostToStateMap[Uri.parse(oidc.redirect).host] == DomainVerificationUserState.DOMAIN_STATE_VERIFIED
    }.getOrDefault(false)

    fun expirePending() {
        if (pending.current?.valid(System.currentTimeMillis()) == false) cancel("登录请求已过期，请重试")
    }

    fun start(activity: Activity) {
        if (exchanging) return
        if (!verified()) {
            message = if (configured) "无法验证登录链接，请稍后重试" else "当前版本尚未开放登录"
            return
        }
        runCatching {
            val attempt = pending.start(System.currentTimeMillis())
            message = ""
            val uri = Uri.parse(oidc.authorize(attempt))
            val browser = CustomTabsClient.getPackageName(activity, emptyList())
            if (browser == null || runCatching {
                    val tab = CustomTabsIntent.Builder().build()
                    tab.intent.setPackage(browser)
                    tab.launchUrl(activity, uri)
                }.isFailure) {
                activity.startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
                    .addFlags(Intent.FLAG_ACTIVITY_REQUIRE_DEFAULT))
            }
        }.onFailure { cancel("无法打开登录页，请重试") }
    }

    fun cancel(reason: String = "已取消登录") {
        completed = false
        exchange?.cancel()
        exchange = null
        pending.cancel()
        message = reason
    }

    fun logout(): Boolean {
        cancel("")
        val cleared = vault.remove(SESSION)
        if (cleared) expires = 0
        return cleared
    }

    fun receive(raw: String) {
        if (exchanging || !verified()) return
        val attempt = pending.current
        val result = pending.receive(raw, System.currentTimeMillis())
        message = when (result) {
            Return.Invalid -> "登录链接无效，请重试"
            Return.Denied -> "已拒绝授权"
            Return.Expired -> "登录请求已过期，请重试"
            is Return.Code -> "正在验证登录…"
            else -> "登录失败，请重试"
        }
        if (result !is Return.Code || attempt == null) return
        val proxy = context.getSharedPreferences("skyphone_prefs", Context.MODE_PRIVATE).getString("http_proxy", "")
        exchange = scope.launch {
            val success = runCatching {
                val identity = withContext(Dispatchers.IO) {
                    val client = SkydiveApi.buildClient(proxy).newBuilder().retryOnConnectionFailure(false)
                        .callTimeout(20, TimeUnit.SECONDS).build()
                    oidc.exchange(client, attempt, result)
                }
                check(attempt.valid(System.currentTimeMillis()))
                vault.save(SESSION, JSONObject().put("sub", identity.subject).put("expires", identity.expires))
                expires = identity.expires
            }.isSuccess
            ensureActive()
            exchange = null
            message = if (success) "已登录 ChatGPT" else "登录验证失败，请重试"
            completed = onResult == null
            onResult?.invoke(success)
        }
    }
}
