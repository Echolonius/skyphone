package com.skyphone.overlay.net

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.util.concurrent.TimeUnit

data class HandshakeResult(
    val sessionId: String,
    val answerSdp: String,
    val httpMs: Long,
)

object SkydiveApi {
    const val DEFAULT_SD_URL = "https://chatgpt.com/realtime/sd"
    const val DEFAULT_MODEL = "sd-fast"
    const val ULTRAFAST_MODEL = "sd-ultrafast"
    const val USER_AGENT = "skyphone/0.1.0-android-overlay"

    fun resolveModel(speedTier: String?, modelOverride: String? = null): String {
        val overrideSlug = modelOverride?.trim().orEmpty()
        if (overrideSlug.isNotEmpty()) return overrideSlug
        return when (speedTier?.trim()?.lowercase()) {
            "ultrafast", "fastest" -> ULTRAFAST_MODEL
            else -> DEFAULT_MODEL
        }
    }

    fun buildClient(proxyUrl: String?): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
        val parsedProxy = parseProxy(proxyUrl)
        if (parsedProxy != null) {
            builder.proxy(parsedProxy)
        }
        return builder.build()
    }

    fun parseProxy(proxyUrl: String?): Proxy? {
        val raw = proxyUrl?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val uri = if (raw.contains("://")) URI(raw) else URI("http://$raw")
        val host = uri.host ?: return null
        val port = if (uri.port > 0) uri.port else 7890
        return Proxy(Proxy.Type.HTTP, InetSocketAddress(host, port))
    }

    fun buildHandshakeBody(
        offerSdp: String,
        model: String = DEFAULT_MODEL,
        reasoningEffort: String = "low",
    ): JSONObject {
        val computer = JSONObject()
            .put("platform", "macos")
            .put("reasoning_effort", reasoningEffort)
            .put("drawing", JSONObject().put("supported", JSONArray()))
            .put("previews", JSONArray())
            .put("timing", JSONObject().put("client_action_freshness", 1))
        val session = JSONObject()
            .put("type", "skydive")
            .put("model", model)
            .put("computer", computer)
        val transport = JSONObject()
            .put("type", "webrtc")
            .put("sdp", offerSdp)
        return JSONObject()
            .put("session", session)
            .put("transport", transport)
    }

    fun createSession(
        client: OkHttpClient,
        sdUrl: String,
        creds: Credentials,
        offerSdp: String,
        model: String = DEFAULT_MODEL,
        reasoningEffort: String = "low",
    ): HandshakeResult {
        val body = buildHandshakeBody(offerSdp, model, reasoningEffort).toString()
        val req = Request.Builder()
            .url(sdUrl)
            .header("Authorization", "Bearer ${creds.accessToken}")
            .header("ChatGPT-Account-ID", creds.accountId)
            .header("User-Agent", USER_AGENT)
            .header("X-Skydive-Preview", "1")
            .header("Content-Type", "application/json")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        val t0 = SystemClockCompat.elapsedRealtime()
        client.newCall(req).execute().use { resp ->
            val elapsed = SystemClockCompat.elapsedRealtime() - t0
            val text = resp.body?.string().orEmpty()
            if (resp.code != 201) {
                val brief = text.take(300)
                throw SkydiveHttpException(resp.code, "HTTP ${resp.code}: $brief")
            }
            val json = JSONObject(text)
            val sessionId = json.getJSONObject("session").getString("id")
            val sdp = json.getJSONObject("transport").getString("sdp")
            return HandshakeResult(sessionId, sdp, elapsed)
        }
    }
}

class SkydiveHttpException(val status: Int, message: String) : Exception(message)

private object SystemClockCompat {
    fun elapsedRealtime(): Long = android.os.SystemClock.elapsedRealtime()
}
