package com.skyphone.overlay.net

import android.content.Context
import android.util.Base64
import com.skyphone.overlay.OverlayLog
import org.json.JSONObject
import java.io.File

data class Credentials(
    val accessToken: String,
    val refreshToken: String?,
    val accountId: String,
    val expiresAt: Long,
    val planType: String?,
    val proxy: String?,
) {
    fun isExpired(nowSec: Long = System.currentTimeMillis() / 1000): Boolean =
        expiresAt > 0 && nowSec >= expiresAt - 60
}

object AuthManager {
    private const val AUTH_FILE = "auth.json"
    private const val DEBUG_AUTH_FILE = "debug_auth.json"
    private fun files(dir: File) = listOf(File(dir, AUTH_FILE), File(dir, DEBUG_AUTH_FILE))

    internal fun clearSession(dir: File): Boolean {
        val removed = files(dir).map { !it.exists() || it.delete() }.all { it }
        if (removed) OverlayLog.lastRedactedSecret = null
        return removed
    }

    internal fun migratedProxy(hasCustomEndpoint: Boolean, currentProxy: String?, legacyProxy: String?): String? =
        when {
            !hasCustomEndpoint && currentProxy != null -> null
            currentProxy != null -> currentProxy
            else -> legacyProxy.orEmpty().takeIf(SkydiveApi::validProxy).orEmpty()
        }

    fun migrateNetwork(context: Context) {
        val prefs = context.getSharedPreferences("skyphone_prefs", Context.MODE_PRIVATE)
        val migrated = migratedProxy(
            hasCustomEndpoint = prefs.contains("sd_url"),
            currentProxy = prefs.getString("http_proxy", null),
            legacyProxy = load(context)?.proxy,
        ) ?: return
        prefs.edit().remove("sd_url").putString("http_proxy", migrated).apply()
    }

    fun load(context: Context): Credentials? {
        val internal = files(context.filesDir).firstOrNull { it.isFile } ?: return null
        return runCatching { parse(internal.readText()) }
            .onSuccess { creds ->
                OverlayLog.lastRedactedSecret = creds.accessToken
            }
            .onFailure { OverlayLog.e("解析凭证失败") }
            .getOrNull()
    }

    fun parse(raw: String): Credentials {
        val root = JSONObject(raw)
        val tokens = root.optJSONObject("tokens") ?: root
        val accessToken = tokens.optString("access_token").trim()
        require(accessToken.isNotEmpty() && !tokens.isNull("access_token")) { "missing access_token" }
        val refreshToken = tokens.optString("refresh_token").trim().ifEmpty { null }
        val idToken = tokens.optString("id_token").trim()
        val accessClaims = parseJwt(accessToken)
        val idClaims = parseJwt(idToken)
        val accountId = tokens.optString("account_id").trim().ifEmpty { null }
            ?: accessClaims?.accountId
            ?: idClaims?.accountId
            ?: root.optString("account_ref").trim().ifEmpty { null }
            ?: error("missing account_id")
        val planType = tokens.optString("plan_type").trim().ifEmpty { null }
            ?: accessClaims?.planType
            ?: idClaims?.planType
        val expiresAt = if (tokens.has("expires_at")) tokens.optLong("expires_at", 0L)
            .takeIf { it > 0 }
            ?: accessClaims?.exp ?: idClaims?.exp ?: 0L
        else accessClaims?.exp ?: idClaims?.exp ?: 0L
        val proxy = root.optString("proxy").trim().ifEmpty { null }
        return Credentials(
            accessToken = accessToken,
            refreshToken = refreshToken,
            accountId = accountId,
            expiresAt = expiresAt,
            planType = planType,
            proxy = proxy,
        )
    }

    private data class JwtClaims(
        val accountId: String?,
        val planType: String?,
        val exp: Long?,
    )

    private fun parseJwt(token: String): JwtClaims? {
        if (token.isBlank()) return null
        val parts = token.split('.')
        if (parts.size < 2) return null
        return runCatching {
            val payload = String(Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING))
            val json = JSONObject(payload)
            val auth = json.optJSONObject("https://api.openai.com/auth")
            JwtClaims(
                accountId = auth?.optString("chatgpt_account_id")?.takeIf { it.isNotBlank() },
                planType = auth?.optString("chatgpt_plan_type")?.takeIf { it.isNotBlank() },
                exp = json.optLong("exp").takeIf { it > 0 },
            )
        }.getOrNull()
    }
}
