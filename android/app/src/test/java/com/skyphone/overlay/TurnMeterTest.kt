package com.skyphone.overlay

import com.skyphone.overlay.webrtc.TurnMeter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class TurnMeterTest {
    @Test fun pcm16EnergyDoesNotConsumeBuffer() {
        val pcm = ByteBuffer.allocateDirect(960).order(ByteOrder.LITTLE_ENDIAN)
        assertFalse(TurnMeter.audible(pcm, 160))
        repeat(480) { pcm.putShort((3000 * sin(it * Math.PI / 60)).toInt().toShort()) }
        pcm.flip()
        assertTrue(TurnMeter.audible(pcm, 700))
        assertEquals(0, pcm.position())
    }

    @Test fun rejectsClickAndCountsOnlyFirstResponsePerTurn() {
        val events = mutableListOf<String>()
        val meter = TurnMeter { events.add(it) }
        assertNull(meter.input(0, true))
        assertNull(meter.input(10, false))
        meter.response(100, true)
        assertTrue(events.isEmpty())
        for (offset in listOf(1000L, 2000L)) {
            assertNull(meter.input(offset, true))
            assertEquals(true, meter.input(offset + 30, true))
            meter.response(offset + 40, true)
            assertNull(meter.input(offset + 180, false))
            assertEquals(false, meter.input(offset + 190, false))
            meter.response(offset + 200, false)
            meter.response(offset + 210, false)
            meter.response(offset + 300, true)
        }
        assertEquals(listOf("voice turn=1 warm=false actionMs=170", "voice turn=1 warm=false decodedMs=270",
            "voice turn=2 warm=true actionMs=170", "voice turn=2 warm=true decodedMs=270"), events)
    }
}
