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
    private const val STAGING_FILE = "auth_import.json"

    fun authFile(context: Context): File {
        val primary = File(context.filesDir, AUTH_FILE)
        if (primary.isFile) return primary
        val debug = File(context.filesDir, DEBUG_AUTH_FILE)
        return if (debug.isFile) debug else primary
    }

    fun stagingFile(context: Context): File? =
        context.getExternalFilesDir(null)?.let { File(it, STAGING_FILE) }

    fun hasCredentials(context: Context): Boolean =
        authFile(context).isFile || stagingFile(context)?.isFile == true

    fun load(context: Context): Credentials? {
        val internal = authFile(context)
        val staging = stagingFile(context)
        if (!internal.isFile && staging?.isFile == true) {
            runCatching {
                val raw = staging.readText()
                internal.writeText(raw)
                staging.delete()
                OverlayLog.i("已从外部中转目录导入凭证并删除中转文件")
            }.onFailure {
                OverlayLog.e("导入中转凭证失败: ${it.message}")
            }
        }
        if (!internal.isFile) return null
        return runCatching { parse(internal.readText()) }
            .onSuccess { creds ->
                OverlayLog.lastRedactedSecret = creds.accessToken
            }
            .onFailure { OverlayLog.e("解析凭证失败: ${it.message}") }
            .getOrNull()
    }

    fun parse(raw: String): Credentials {
        val root = JSONObject(raw)
        val tokens = root.optJSONObject("tokens") ?: root
        val accessToken = tokens.optString("access_token").trim()
        require(accessToken.isNotEmpty()) { "missing access_token" }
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
