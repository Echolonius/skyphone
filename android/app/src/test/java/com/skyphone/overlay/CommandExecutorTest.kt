package com.skyphone.overlay

import com.skyphone.overlay.capture.ScreenGeometry
import com.skyphone.overlay.input.AppLauncher
import com.skyphone.overlay.input.CommandExecutor
import com.skyphone.overlay.input.InputBackend
import com.skyphone.overlay.input.InputStatus
import com.skyphone.overlay.input.ScreenBounds
import com.skyphone.overlay.webrtc.RemoteCommandUpdate
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandExecutorTest {

    private class FakeBackend : InputBackend {
        var tapResult = true
        var swipeResult = true
        var globalResult = true
        var textStatus: String = InputStatus.ACTION_SET_TEXT
        var enterStatus: String = InputStatus.NODE_IME_ENTER
        var backspaceStatus: String = InputStatus.NODE_SET_TEXT
        var keyCodeResult = true
        val calls = mutableListOf<String>()

        override suspend fun tap(x: Float, y: Float, durationMs: Long): Boolean {
            calls.add("tap(${x.toInt()},${y.toInt()},$durationMs)")
            return tapResult
        }

        override suspend fun swipe(points: List<Pair<Float, Float>>, durationMs: Long): Boolean {
            calls.add("swipe(${points.size},$durationMs)")
            return swipeResult
        }

        override suspend fun pinch(cx: Float, cy: Float, startHalfSpan: Float, endHalfSpan: Float, durationMs: Long): Boolean {
            calls.add("pinch")
            return true
        }

        override fun globalBack(): Boolean { calls.add("back"); return globalResult }
        override fun globalHome(): Boolean { calls.add("home"); return globalResult }
        override fun globalRecents(): Boolean { calls.add("recents"); return globalResult }
        override fun globalNotifications(): Boolean { calls.add("notifications"); return globalResult }
        override fun typeText(text: String): String { calls.add("text(${text.length})"); return textStatus }
        override fun pressEnter(): String { calls.add("enter"); return enterStatus }
        override fun backspace(): String { calls.add("backspace"); return backspaceStatus }
        override fun pressKeyCode(keyCode: Int): Boolean { calls.add("key($keyCode)"); return keyCodeResult }
    }

    private val geo = ScreenGeometry(physW = 1440, physH = 3168, videoW = 480, videoH = 1056, rotation = 0)

    private fun newExecutor(
        backendProvider: () -> InputBackend?,
        overlayBounds: ScreenBounds? = null,
        onAfterAction: () -> Unit = {},
        onStopCommand: () -> Unit = {},
        sleeper: suspend (Long) -> Unit = {},
        canDispatchPhysical: () -> Boolean = { true },
    ): CommandExecutor {
        var now = 1_000L
        return CommandExecutor(
            geometryProvider = { geo },
            overlayBoundsProvider = { overlayBounds },
            backendProvider = backendProvider,
            appLauncher = { AppLauncher.NOT_FOUND },
            onAfterAction = onAfterAction,
            onStopCommand = onStopCommand,
            elapsedClock = { now },
            wallClock = { 1_797_900_000_000L },
            sleeper = {
                sleeper(it)
                now += it
            },
            canDispatchPhysical = canDispatchPhysical,
        )
    }

    private fun update(id: String, json: String, ntpMs: Long? = null): RemoteCommandUpdate =
        RemoteCommandUpdate(id, "ready", ntpMs, JSONObject(json))

    @Test
    fun oppoTextThenEnterDoesNotReportFalseSuccessWhenUnhandled() = runBlocking {
        val backend = FakeBackend().apply {
            textStatus = InputStatus.ACTION_SET_TEXT
            enterStatus = InputStatus.UNHANDLED
        }
        var afterActions = 0
        val ex = newExecutor(
            backendProvider = { backend },
            onAfterAction = { afterActions++ },
        )
        val batch = ex.executeBatch(
            listOf(
                update("c_text", """{"type":"computer.text","text":"query"}"""),
                update("c_enter", """{"type":"computer.press","key":"ENTER"}"""),
            ),
            receivedAtMs = 0L,
        )
        assertEquals("succeeded", batch.results[0].getString("status"))
        assertFalse(batch.results[0].has("code"))
        assertEquals("failed", batch.results[1].getString("status"))
        assertEquals("enter_not_handled", batch.results[1].getString("code"))
        assertEquals(1, batch.physicalActions)
        assertEquals(1, afterActions)

        backend.enterStatus = InputStatus.NO_INPUT_TARGET
        val noTarget = ex.executeBatch(listOf(update("c_enter_2", """{"type":"computer.press","key":"ENTER"}""")), 0L)
        assertEquals("failed", noTarget.results[0].getString("status"))
        assertEquals("no_input_target", noTarget.results[0].getString("code"))
        assertEquals(0, noTarget.physicalActions)
        assertEquals(1, afterActions)
    }

    @Test
    fun enterSucceedsExactlyOnceWhenAccessibilityNodeHandlesImeEnter() = runBlocking {
        val backend = FakeBackend().apply { enterStatus = InputStatus.NODE_IME_ENTER }
        val ex = newExecutor(backendProvider = { backend })
        val batch = ex.executeBatch(listOf(update("c_enter", """{"type":"computer.press","key":"enter"}""")), 0L)
        assertEquals("succeeded", batch.results[0].getString("status"))
        assertFalse(batch.results[0].has("code"))
        assertEquals(1, batch.physicalActions)
        assertEquals(listOf("enter"), backend.calls)
        assertTrue(CommandExecutor.isPhysicalCommand(JSONObject("""{"type":"computer.press","key":"NUMPAD_ENTER"}""")))
    }

    @Test
    fun mappedKeysNeverMaskBackendFailureAsSucceeded() = runBlocking {
        val backend = FakeBackend().apply {
            backspaceStatus = InputStatus.NO_INPUT_TARGET
            textStatus = InputStatus.NO_INPUT_TARGET
            keyCodeResult = false
            globalResult = false
        }
        val ex = newExecutor(backendProvider = { backend })
        val keys = listOf(
            "DELETE" to "no_input_target",
            "SPACE" to "no_input_target",
            "TAB" to "key_not_handled",
            "ARROW_UP" to "key_not_handled",
            "ARROW_DOWN" to "key_not_handled",
            "ARROW_LEFT" to "key_not_handled",
            "ARROW_RIGHT" to "key_not_handled",
            "a" to "no_input_target",
            "BACK" to "global_back_failed",
            "HOME" to "global_home_failed",
        )
        val batch = ex.executeBatch(
            keys.mapIndexed { i, (key, _) -> update("k_$i", JSONObject().put("type", "computer.press").put("key", key).toString()) },
            0L,
        )
        for ((i, pair) in keys.withIndex()) {
            assertEquals("key=${pair.first}", "failed", batch.results[i].getString("status"))
            assertEquals("key=${pair.first}", pair.second, batch.results[i].getString("code"))
        }
        assertEquals(0, batch.physicalActions)
    }

    @Test
    fun pureDisplayCommandsSucceedWithoutAccessibilityOrFrameNudge() = runBlocking {
        var backendQueries = 0
        var afterActions = 0
        var stopCalls = 0
        var sleptMs = 0L
        val ex = newExecutor(
            backendProvider = { backendQueries++; null },
            onAfterAction = { afterActions++ },
            onStopCommand = { stopCalls++ },
            sleeper = { sleptMs += it },
        )
        val displayCommands = listOf(
            """{"type":"computer.label","text":"Search"}""",
            """{"type":"computer.clear"}""",
            """{"type":"computer.drawing.stroke","points":[]}""",
            """{"type":"computer.move","x":120,"y":300}""",
            """{"type":"computer.wait"}""",
            """{"type":"computer.text","text":""}""",
            """{"type":"computer.press","key":"shift"}""",
        )
        for ((i, raw) in displayCommands.withIndex()) {
            val cmd = JSONObject(raw)
            assertFalse(raw, CommandExecutor.isPhysicalCommand(cmd))
            val batch = ex.executeBatch(listOf(update("d_$i", raw)), 0L)
            assertEquals(raw, "succeeded", batch.results[0].getString("status"))
            assertFalse(batch.results[0].has("code"))
            assertEquals(0, batch.physicalActions)
        }
        val idleRelease = JSONObject("""{"type":"computer.release"}""")
        assertTrue(CommandExecutor.isPhysicalCommand(idleRelease))
        val releaseBatch = ex.executeBatch(listOf(update("d_release", idleRelease.toString())), 0L)
        assertEquals("succeeded", releaseBatch.results[0].getString("status"))
        assertEquals(0, releaseBatch.physicalActions)
        assertEquals(0, backendQueries)
        assertEquals(0, afterActions)

        val sleepAndStop = ex.executeBatch(
            listOf(
                update("s_1", """{"type":"computer.sleep","ms":25}"""),
                update("s_2", """{"type":"computer.stop"}"""),
            ),
            0L,
        )
        assertTrue(sleepAndStop.stopRequested)
        assertEquals(25L, sleptMs)
        assertEquals(1, stopCalls)
        assertEquals(0, backendQueries)
        assertEquals(0, afterActions)
    }

    @Test
    fun clickOnOwnOverlayIsIgnoredWithoutDispatchingTouch() = runBlocking {
        val backend = FakeBackend()
        var afterActions = 0
        val ex = newExecutor(
            backendProvider = { backend },
            overlayBounds = ScreenBounds(700, 1500, 760, 1560),
            onAfterAction = { afterActions++ },
        )
        val batch = ex.executeBatch(
            listOf(update("c_overlay", """{"type":"computer.click","x":240,"y":510,"button":"left"}""")),
            0L,
        )
        assertEquals("succeeded", batch.results[0].getString("status"))
        assertEquals(1L, ex.overlayClicksIgnored.get())
        assertTrue(backend.calls.isEmpty())
        assertEquals(0, batch.physicalActions)
        assertEquals(0, afterActions)
    }

    @Test
    fun closedGateRejectsImmediatelyWithoutWaitingOrReplayingAfterRecovery() = runBlocking {
        val backend = FakeBackend()
        var gateOpen = false
        var slept = 0L
        var afterActions = 0
        val ex = newExecutor(
            backendProvider = { backend },
            onAfterAction = { afterActions++ },
            sleeper = { slept += it },
            canDispatchPhysical = { gateOpen },
        )
        val rejected = ex.executeBatch(listOf(update("c_during_outage", """{"type":"computer.press","key":"HOME"}""")), 0L)
        assertEquals("failed", rejected.results[0].getString("status"))
        assertEquals("accessibility_not_connected", rejected.results[0].getString("code"))
        assertEquals(0L, slept)
        assertEquals(0, rejected.physicalActions)
        assertTrue(backend.calls.isEmpty())

        gateOpen = true
        assertEquals(0, ex.actionsExecuted.get())
        val fresh = ex.executeBatch(listOf(update("c_after_recovery", """{"type":"computer.press","key":"HOME"}""")), 0L)
        assertEquals("succeeded", fresh.results[0].getString("status"))
        assertEquals(listOf("home"), backend.calls)
        assertEquals(1L, ex.actionsExecuted.get())
        assertEquals(1, afterActions)
    }

    @Test
    fun midBatchOutageStopsRemainingPhysicalCommandsWithoutReplay() = runBlocking {
        val backend = FakeBackend()
        var gateOpen = true
        var afterActions = 0
        val ex = newExecutor(
            backendProvider = { backend },
            onAfterAction = { afterActions++ },
            sleeper = { gateOpen = false },
            canDispatchPhysical = { gateOpen },
        )
        val batch = ex.executeBatch(
            listOf(
                update("s_sleep", """{"type":"computer.sleep","ms":40}"""),
                update("s_click", """{"type":"computer.click","x":100,"y":200}"""),
                update("s_enter", """{"type":"computer.press","key":"ENTER"}"""),
            ),
            0L,
        )
        assertEquals("succeeded", batch.results[0].getString("status"))
        assertEquals("failed", batch.results[1].getString("status"))
        assertEquals("accessibility_not_connected", batch.results[1].getString("code"))
        assertEquals("failed", batch.results[2].getString("status"))
        assertEquals("accessibility_not_connected", batch.results[2].getString("code"))
        assertEquals(0, batch.physicalActions)
        assertTrue(backend.calls.isEmpty())
        assertEquals(0, afterActions)
    }

    @Test
    fun stopDuringGraceBlocksLateRebindFromDispatchingActions() = runBlocking {
        val backend = FakeBackend()
        val guard = com.skyphone.overlay.service.SessionHealthGuard(graceMs = 3_000L)
        var afterActions = 0
        val ex = newExecutor(
            backendProvider = { backend },
            onAfterAction = { afterActions++ },
            canDispatchPhysical = { guard.canDispatchPhysical },
        )
        guard.observe(connected = false, enabledInSettings = true, nowMs = 100L)
        guard.stop()
        guard.observe(connected = true, enabledInSettings = true, nowMs = 300L)

        val batch = ex.executeBatch(
            listOf(
                update("late_tap", """{"type":"computer.click","x":100,"y":200}"""),
                update("late_home", """{"type":"computer.press","key":"HOME"}"""),
            ),
            0L,
        )
        for (r in batch.results) {
            assertEquals("failed", r.getString("status"))
            assertEquals("accessibility_not_connected", r.getString("code"))
        }
        assertEquals(0, batch.physicalActions)
        assertTrue(backend.calls.isEmpty())
        assertEquals(0, afterActions)
    }

    @Test
    fun unexpectedBackendFailureReturnsFailedReceiptAndKeepsBatchAlive() = runBlocking {
        val backend = FakeBackend()
        var failNext = true
        val ex = newExecutor(
            backendProvider = {
                if (failNext) {
                    failNext = false
                    throw IllegalStateException("binder died")
                }
                backend
            },
        )
        val batch = ex.executeBatch(
            listOf(
                update("c_err", """{"type":"computer.press","key":"ENTER"}"""),
                update("c_ok", """{"type":"computer.press","key":"HOME"}"""),
            ),
            0L,
        )
        assertEquals("failed", batch.results[0].getString("status"))
        assertEquals("execution_exception", batch.results[0].getString("code"))
        assertEquals("succeeded", batch.results[1].getString("status"))
        assertEquals(1, batch.physicalActions)
    }

    @Test
    fun ntpFrameAgeConvertsEpochAndIgnoresZeroSentinel() {
        val nowUnixMs = 1_797_900_000_000L
        val captureNtpMs = (nowUnixMs - 2047L) + CommandExecutor.NTP_UNIX_EPOCH_OFFSET_MS
        assertEquals(2047L, CommandExecutor.frameAgeMs(captureNtpMs, nowUnixMs))
        assertNull(CommandExecutor.frameAgeMs(0L, nowUnixMs))
        assertNull(CommandExecutor.frameAgeMs(null, nowUnixMs))
    }
}
