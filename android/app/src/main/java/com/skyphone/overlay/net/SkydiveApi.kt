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
    private const val DEFAULT_SD_URL = "https://chatgpt.com/realtime/sd"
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
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
        val parsedProxy = parseProxy(proxyUrl)
        if (parsedProxy != null) {
            builder.proxy(parsedProxy)
        }
        return builder.build()
    }

    private fun proxyUri(raw: String): URI? = runCatching {
        URI(if ("://" in raw) raw else "http://$raw").takeIf {
            it.scheme.equals("http", true) && it.host != null && it.rawUserInfo == null &&
                !it.rawAuthority.endsWith(":") && (it.port == -1 || it.port in 1..65535) &&
                it.rawPath in listOf("", "/") && it.rawQuery == null && it.rawFragment == null
        }
    }.getOrNull()

    fun validProxy(raw: String) = raw.isBlank() || proxyUri(raw.trim()) != null

    fun parseProxy(proxyUrl: String?): Proxy? {
        val raw = proxyUrl?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val uri = requireNotNull(proxyUri(raw)) { "代理地址无效" }
        val port = if (uri.port == -1) 7890 else uri.port
        return Proxy(Proxy.Type.HTTP, InetSocketAddress(uri.host, port))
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
        creds: Credentials,
        offerSdp: String,
        model: String = DEFAULT_MODEL,
        reasoningEffort: String = "low",
    ): HandshakeResult {
        val body = buildHandshakeBody(offerSdp, model, reasoningEffort).toString()
        val req = Request.Builder()
            .url(DEFAULT_SD_URL)
            .header("Authorization", "Bearer ${creds.accessToken}")
            .header("ChatGPT-Account-ID", creds.accountId)
            .header("User-Agent", USER_AGENT)
            .header("X-Skydive-Preview", "1")
            .header("Content-Type", "application/json")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        val t0 = System.nanoTime()
        client.newCall(req).execute().use { resp ->
            val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0)
            if (resp.code != 201) throw SkydiveHttpException(resp.code, "HTTP ${resp.code}")
            val json = JSONObject(resp.body?.string().orEmpty())
            val sessionId = json.getJSONObject("session").getString("id")
            val sdp = json.getJSONObject("transport").getString("sdp")
            return HandshakeResult(sessionId, sdp, elapsed)
        }
    }
}

class SkydiveHttpException(val status: Int, message: String) : Exception(message)
