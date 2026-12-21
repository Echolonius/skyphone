package com.skyphone.overlay

import com.skyphone.overlay.net.SkydiveApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SkydiveProtocolTest {
    @Test
    fun speedTierResolvesToExpectedModel() {
        assertEquals(SkydiveApi.DEFAULT_MODEL, SkydiveApi.resolveModel(null))
        assertEquals("sd-fast", SkydiveApi.resolveModel("default"))
        assertEquals("sd-ultrafast", SkydiveApi.resolveModel("ultrafast"))
        assertEquals("sd-ultrafast", SkydiveApi.resolveModel("FASTEST"))
        assertEquals("sd-custom", SkydiveApi.resolveModel("ultrafast", " sd-custom "))
    }

    @Test
    fun handshakeBodyMatchesDesktopProtocolForBothTiers() {
        for ((tier, expectedModel) in listOf("default" to "sd-fast", "ultrafast" to "sd-ultrafast")) {
            val body = SkydiveApi.buildHandshakeBody(
                offerSdp = "v=0\r\n",
                model = SkydiveApi.resolveModel(tier),
                reasoningEffort = "low",
            )
            val session = body.getJSONObject("session")
            assertEquals("skydive", session.getString("type"))
            assertEquals(expectedModel, session.getString("model"))
            val computer = session.getJSONObject("computer")
            assertEquals("macos", computer.getString("platform"))
            assertEquals("low", computer.getString("reasoning_effort"))
            assertEquals(1, computer.getJSONObject("timing").getInt("client_action_freshness"))
            assertEquals(0, computer.getJSONObject("drawing").getJSONArray("supported").length())
            assertEquals("webrtc", body.getJSONObject("transport").getString("type"))
            assertEquals("v=0\r\n", body.getJSONObject("transport").getString("sdp"))
            assertFalse(body.getJSONObject("transport").has("timestamp_ms"))
        }
    }
}
