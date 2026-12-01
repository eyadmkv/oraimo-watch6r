package com.eyadmkv.watch6r

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test fun heartRateTriggerPacketMatchesPython() {
        // build_packet(109, b"\x01", mtu=247) -> FE EA 20 06 6D 01
        assertArrayEquals(bytes(0xFE, 0xEA, 0x20, 0x06, 0x6D, 0x01), Protocol.buildPacket(109, bytes(1)))
        assertArrayEquals(bytes(0xFE, 0xEA, 0x20, 0x06, 0x6D, 0x00), Protocol.buildPacket(109, bytes(0)))
    }

    @Test fun liveActivityCaptureFromReadme() {
        // README capture: 59 06 00 A2 04 00 47 00 00 06 00 00 -> 1,625 steps
        assertEquals(1625, Protocol.liveSteps(bytes(0x59, 0x06, 0x00, 0xA2, 0x04, 0x00, 0x47, 0x00, 0x00, 0x06, 0x00, 0x00)))
        assertNull(Protocol.liveSteps(bytes(1, 2, 3)))
    }

    @Test fun compactSteps() {
        assertEquals(1625, Protocol.compactSteps(bytes(0x01, 0x59, 0x06, 0x00)))
        assertNull(Protocol.compactSteps(bytes(0x02, 0x59, 0x06, 0x00)))
        assertNull(Protocol.compactSteps(bytes(0x01, 0x59, 0x06)))
    }

    @Test fun heartRateMeasurement() {
        assertEquals(72, Protocol.heartRate(bytes(0x00, 72)))
        assertEquals(300, Protocol.heartRate(bytes(0x01, 0x2C, 0x01)))
        assertNull(Protocol.heartRate(bytes(0x00)))
        assertFalse(Protocol.plausibleBpm(0))
        assertTrue(Protocol.plausibleBpm(72))
    }
}
