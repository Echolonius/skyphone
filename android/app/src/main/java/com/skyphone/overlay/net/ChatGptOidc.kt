package com.skyphone.overlay.net

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.crypto.RSASSAVerifier
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.KeyUse
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jwt.SignedJWT
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

private const val ISSUER = "https://auth.openai.com"
private const val AUTHORIZE = "$ISSUER/api/accounts/authorize"
private const val TOKEN = "$ISSUER/api/accounts/oauth/token"
private const val JWKS = "$ISSUER/.well-known/jwks.json"
private val random = SecureRandom()
private fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
private fun secret() = encode(ByteArray(32).also(random::nextBytes))

internal class Attempt(
    val started: Long,
    val state: String = secret(),
    val nonce: String = secret(),
    val verifier: String = secret(),
) {
    fun valid(now: Long) = now - started in 0L until 300_000L
}

// Single writer on the main thread. Consume durably before allowing any exchange.
internal class PendingLogin(
    private val oidc: ChatGptOidc,
    restored: JSONObject?,
    private val persist: (JSONObject?) -> Boolean,
) {
    var current = restored?.run {
        Attempt(getLong("time"), getString("state"), getString("nonce"), getString("verifier"))
    }
        private set

    fun start(now: Long): Attempt {
        val attempt = Attempt(now)
        check(persist(JSONObject().put("time", now).put("state", attempt.state)
            .put("nonce", attempt.nonce).put("verifier", attempt.verifier)))
        current = attempt
        return attempt
    }

    fun cancel(): Boolean {
        current = null
        return persist(null)
    }

    fun receive(raw: String, now: Long): Return {
        val result = oidc.callback(raw, current, now)
        if (result == Return.Invalid) return result
        return if (cancel()) result else Return.Failed
    }
}

internal sealed interface Return {
    data object Invalid : Return
    data object Expired : Return
    data object Denied : Return
    data object Failed : Return
    class Code(val value: String) : Return
}

// An identity is deliberately not a Skydive Credentials instance.
internal class Identity(val subject: String, val expires: Long)

internal class ChatGptOidc(val clientId: String, val redirect: String) {
    fun authorize(attempt: Attempt): String {
        val challenge = MessageDigest.getInstance("SHA-256").digest(attempt.verifier.toByteArray())
        return AUTHORIZE.toHttpUrl().newBuilder()
            .addQueryParameter("client_id", clientId)
            .addQueryParameter("redirect_uri", redirect)
            .addQueryParameter("response_type", "code")
            .addQueryParameter("scope", "openid profile email")
            .addQueryParameter("state", attempt.state)
            .addQueryParameter("nonce", attempt.nonce)
            .addQueryParameter("code_challenge_method", "S256")
            .addQueryParameter("code_challenge", encode(challenge)).build().toString()
    }

    fun callback(raw: String, attempt: Attempt?, now: Long): Return {
        if (attempt == null || !attempt.valid(now)) return Return.Expired
        if (raw.length > 8192 || raw.substringBefore('?') != redirect || '#' in raw ||
            runCatching { URI(raw) }.isFailure) return Return.Invalid
        val url = raw.toHttpUrl()
        if (url.queryParameterNames.size != url.querySize ||
            url.queryParameter("state") != attempt.state ||
            "iss" in url.queryParameterNames && url.queryParameter("iss") != ISSUER) return Return.Invalid
        if ("error" in url.queryParameterNames) {
            if ("code" in url.queryParameterNames) return Return.Invalid
            return if (url.queryParameter("error") == "access_denied") Return.Denied else Return.Failed
        }
        val code = url.queryParameter("code") ?: return Return.Invalid
        if (code.isBlank() || code.any { it.code !in 33..126 }) return Return.Invalid
        return Return.Code(code)
    }

    fun exchange(http: OkHttpClient, attempt: Attempt, code: Return.Code): Identity {
        fun fetch(request: Request) = http.newCall(request).execute().use {
            require(it.code == 200)
            val source = requireNotNull(it.body).source()
            require(!source.request(524289))
            source.readUtf8()
        }
        fun get(url: String) = fetch(Request.Builder().url(url).build())
        val metadata = JSONObject(get("$ISSUER/.well-known/openid-configuration"))
        require(metadata.getString("issuer") == ISSUER && metadata.getString("jwks_uri") == JWKS &&
            metadata.getString("authorization_endpoint") == AUTHORIZE && metadata.getString("token_endpoint") == TOKEN)
        val form = FormBody.Builder().add("grant_type", "authorization_code")
            .add("client_id", clientId).add("redirect_uri", redirect)
            .add("code", code.value).add("code_verifier", attempt.verifier).build()
        val response = JSONObject(fetch(Request.Builder().url(TOKEN).post(form).build()))
        return verify(response.getString("id_token"), attempt, JWKSet.parse(get(JWKS)), System.currentTimeMillis())
    }

    internal fun verify(raw: String, attempt: Attempt, keys: JWKSet, now: Long): Identity {
        val jwt = SignedJWT.parse(raw)
        val header = jwt.header
        require(header.algorithm == JWSAlgorithm.RS256 && !header.keyID.isNullOrBlank())
        val key = keys.keys.single { it.keyID == header.keyID } as RSAKey
        require((key.keyUse == null || key.keyUse == KeyUse.SIGNATURE) &&
            (key.algorithm == null || key.algorithm == header.algorithm) && key.size() >= 2048)
        require(jwt.verify(RSASSAVerifier(key.toRSAPublicKey())))
        val claims = jwt.jwtClaimsSet
        require(claims.issuer == ISSUER && claims.audience == listOf(clientId))
        require(claims.getStringClaim("azp")?.let { it == clientId } != false)
        require(claims.getStringClaim("nonce") == attempt.nonce && !claims.subject.isNullOrBlank())
        require(claims.expirationTime.time > now && claims.issueTime.time in (attempt.started - 60000)..(now + 60000))
        require((claims.notBeforeTime?.time ?: 0L) <= now + 60000)
        return Identity(claims.subject, claims.expirationTime.time)
    }
}
