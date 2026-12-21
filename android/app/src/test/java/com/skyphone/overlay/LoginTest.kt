package com.skyphone.overlay.net

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import com.skyphone.overlay.ui.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import java.util.Date

class LoginTest {
    private val redirect = "https://login.example.invalid/oauth/android/callback"
    private val issuer = "https://auth.openai.com"
    private val oidc = ChatGptOidc("fixture", redirect)
    private val now = System.currentTimeMillis()
    private val attempt = Attempt(now)
    private val query = "state=${attempt.state}&code=fixture"
    private val key by lazy { RSAKeyGenerator(2048).keyID("local").generate() }

    @Test fun freshPkceAndExactReturn() {
        val url = oidc.authorize(attempt).toHttpUrl()
        val hash = MessageDigest.getInstance("SHA-256").digest(attempt.verifier.toByteArray())
        assertEquals(Base64.getUrlEncoder().withoutPadding().encodeToString(hash), url.queryParameter("code_challenge"))
        assertFalse(url.toString().contains(attempt.verifier))
        assertEquals("S256", url.queryParameter("code_challenge_method"))
        assertEquals(redirect, url.queryParameter("redirect_uri"))
        assertEquals(attempt.nonce, url.queryParameter("nonce"))
        val retry = Attempt(now)
        assertNotEquals(attempt.nonce, retry.nonce)
        assertNotEquals(attempt.verifier, retry.verifier)
        assertEquals(Return.Invalid, oidc.callback("$redirect?$query", retry, now))
        assertTrue(oidc.callback("$redirect?$query", attempt, now) is Return.Code)
    }

    @Test fun rejectConfusedOrAmbiguousReturns() {
        listOf(redirect.replace("https:", "http:"), "$redirect/", redirect.replace("login.", "user@login."),
            redirect.replace("invalid/", "invalid:443/"), redirect.replace("invalid/", "invalid.evil/"),
            redirect.replace("callback", "%63allback")).forEach {
            assertEquals(Return.Invalid, oidc.callback("$it?$query", attempt, now))
        }
        listOf("$query#x", "$query&error=a", "$query&state=x", "$query&%63ode=x", "$query&iss=bad",
            "code=x", "state=${attempt.state}&code=", "$query%0A").forEach {
            assertEquals(Return.Invalid, oidc.callback("$redirect?$it", attempt, now))
        }
    }

    @Test fun cancellationRestartAndSingleUse() {
        var saved: String? = null
        fun restore() = PendingLogin(oidc, saved?.let { org.json.JSONObject(it) }) {
            saved = it?.toString()
            true
        }
        val login = restore()
        val cancelled = login.start(now)
        login.cancel()
        assertEquals(Return.Expired, restore().receive("$redirect?state=${cancelled.state}&code=x", now))
        val next = login.start(now)
        val callback = "$redirect?state=${next.state}&code=x"
        val restarted = restore()
        assertEquals(Return.Invalid, restarted.receive("$redirect?$query", now))
        assertEquals(next.verifier, restarted.current?.verifier)
        assertTrue(restarted.receive(callback, now) is Return.Code)
        assertNull(saved)
        assertEquals(Return.Expired, restore().receive(callback, now))
    }

    @Test fun denialExpiryAndNoPendingRequest() {
        val denied = "$redirect?state=${attempt.state}&error=access_denied"
        assertEquals(Return.Denied, oidc.callback(denied, attempt, now))
        assertEquals(Return.Expired, oidc.callback(denied, null, now))
        assertEquals(Return.Expired, oidc.callback(denied, attempt, now + 300000))
        assertEquals(Return.Expired, oidc.callback(denied, attempt, now - 1))
    }

    private fun signed(nonce: String = attempt.nonce, audience: String = "fixture", iss: String = issuer,
                       expires: Long = now + 60000): String {
        val claims = JWTClaimsSet.Builder().issuer(iss).audience(audience).subject("local")
            .issueTime(Date(now)).expirationTime(Date(expires)).claim("nonce", nonce).build()
        return SignedJWT(JWSHeader.Builder(JWSAlgorithm.RS256).keyID("local").build(), claims)
            .apply { sign(RSASSASigner(key)) }.serialize()
    }

    @Test fun requireSignedIdentityBoundToThisAttempt() {
        val keys = JWKSet(key.toPublicJWK())
        for (token in listOf(signed(nonce = "other"), signed(audience = "other"),
            signed(iss = "other"), signed(expires = now - 1000), signed().dropLast(8))) {
            assertThrows(Exception::class.java) { oidc.verify(token, attempt, keys, now) }
        }
    }

    private fun mock(reply: (Request) -> Pair<Int, String>) = SkydiveApi.buildClient(null).newBuilder()
        .addInterceptor { chain ->
            val request = chain.request()
            val (code, body) = reply(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
                .body(body.toResponseBody()).build()
        }.build()

    @Test fun successfulIdentityExchangeCannotStartRealtime() {
        val jwt = signed()
        val client = mock { req ->
            assertEquals("auth.openai.com", req.url.host)
            assertNull(req.header("Authorization"))
            200 to when (req.url.encodedPath) {
                "/.well-known/openid-configuration" -> """{"issuer":"$issuer","authorization_endpoint":"$issuer/api/accounts/authorize","token_endpoint":"$issuer/api/accounts/oauth/token","jwks_uri":"$issuer/.well-known/jwks.json"}"""
                "/api/accounts/oauth/token" -> {
                    val body = req.body as FormBody
                    val fields = (0 until body.size).associate { body.name(it) to body.value(it) }
                    assertEquals(attempt.verifier, fields["code_verifier"])
                    assertEquals(redirect, fields["redirect_uri"])
                    assertFalse("client_secret" in fields)
                    """{"id_token":"$jwt"}"""
                }
                "/.well-known/jwks.json" -> JWKSet(key.toPublicJWK()).toString()
                else -> error("Unexpected request")
            }
        }
        assertEquals("local", oidc.exchange(client, attempt, Return.Code("fixture")).subject)
        assertEquals(Step.IDENTITY, nextStep(SessionStatus.DISCONNECTED, Account.IDENTITY, true, true, true, false))
    }

    @Test fun proxyAndFixedDestination() {
        listOf("http://user@host", "host:0", "host:", "host:65536", "host/path", "host?x", "https://host",
            "host#x", "a b").forEach { assertFalse(SkydiveApi.validProxy(it)) }
        listOf("localhost", "http://localhost:7890/", "[::1]:8080", "").forEach { assertTrue(SkydiveApi.validProxy(it)) }
        assertNull(SkydiveApi.parseProxy(""))
        val creds = AuthManager.parse("""{"access_token":"fixture","account_id":"local"}""")
        val client = mock {
            assertEquals("https://chatgpt.com/realtime/sd", it.url.toString())
            assertEquals("Bearer fixture", it.header("Authorization"))
            201 to """{"session":{"id":"local"},"transport":{"sdp":"answer"}}"""
        }
        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
        assertEquals("answer", SkydiveApi.createSession(client, creds, "offer").answerSdp)
        val error = assertThrows(SkydiveHttpException::class.java) {
            SkydiveApi.createSession(mock { 401 to "fixture" }, creds, "offer")
        }
        assertEquals("HTTP 401", error.message)
    }

    @Test fun networkMigrationKeepsExplicitProxyAndDropsCustomEndpoint() {
        assertNull(AuthManager.migratedProxy(false, "", "http://127.0.0.1:7890"))
        assertNull(AuthManager.migratedProxy(false, "127.0.0.1:7890", null))
        assertEquals("", AuthManager.migratedProxy(true, "", "http://127.0.0.1:7890"))
        assertEquals("http://127.0.0.1:7890", AuthManager.migratedProxy(true, null, "http://127.0.0.1:7890"))
        assertEquals("", AuthManager.migratedProxy(false, null, "https://invalid-proxy"))
        assertEquals("", AuthManager.migratedProxy(false, null, null))
    }

    @Test fun logoutClearsBothLegacySessionsOnly() {
        val dir = Files.createTempDirectory("login").toFile()
        try {
            listOf("auth.json", "debug_auth.json", "unrelated").forEach { File(dir, it).writeText("fixture") }
            assertTrue(AuthManager.clearSession(dir))
            assertEquals(listOf("unrelated"), dir.list()!!.toList())
            assertTrue(AuthManager.clearSession(dir))
        } finally { dir.deleteRecursively() }
    }
}
