package com.skyphone.overlay

import com.skyphone.overlay.ui.*
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeStateTest {
    @Test
    fun eachGrantUnlocksOnlyTheNextStep() {
        val status = SessionStatus.DISCONNECTED
        assertEquals(Step.ACCOUNT, nextStep(status, Account.MISSING, false, false, false, false))
        assertEquals(Step.EXPIRED, nextStep(status, Account.EXPIRED, true, true, false, false))
        assertEquals(Step.MIC, nextStep(status, Account.READY, false, false, false, false))
        assertEquals(Step.ACCESS, nextStep(status, Account.READY, true, false, false, false))
        assertEquals(Step.READY, nextStep(status, Account.READY, true, true, false, false))
        assertEquals(Step.MUTED, nextStep(SessionStatus.CONNECTED, Account.READY, true, true, true, false))
    }

    @Test
    fun consentAndNetworkRecoveryAreExplicit() {
        assertEquals(Step.CANCELLED, nextStep(SessionStatus.DISCONNECTED, Account.READY, true, true, true, true))
        assertEquals(Step.RETRY, nextStep(SessionStatus.ERROR, Account.READY, true, true, true, false))
    }

    @Test
    fun stopRemainsReachableEvenIfAccountOrPermissionsChange() {
        for ((status, expected) in mapOf(SessionStatus.CONNECTING to Step.CONNECTING,
            SessionStatus.CONNECTED to Step.LIVE, SessionStatus.EXECUTING to Step.RUNNING)) {
            assertEquals(expected, nextStep(status, Account.EXPIRED, false, false, false, true))
        }
    }
}
