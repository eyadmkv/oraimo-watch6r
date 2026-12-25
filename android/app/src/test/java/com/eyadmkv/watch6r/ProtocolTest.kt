package com.eyadmkv.watch6r

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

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

class ProtocolExtraTest {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun hexOf(b: ByteArray) = b.joinToString("") { "%02X".format(it) }

    @Test fun messagePacketMatchesPython() {
        // build_packet(0x41, b"\x01Hi") -> FEEA200841014869
        assertEquals("FEEA200841014869", hexOf(Protocol.messagePacket("Hi")))
    }

    @Test fun messageValidation() {
        for (bad in listOf("", "   ", "caf\u00E9", "a".repeat(121), "tab\there")) {
            try { Protocol.messagePacket(bad); org.junit.Assert.fail("accepted: $bad") } catch (_: IllegalArgumentException) {}
        }
        try { Protocol.messagePacket("ok", 0x20); org.junit.Assert.fail() } catch (_: IllegalArgumentException) {}
    }

    @Test fun reassemblerHandlesSplitAndGluedPackets() {
        val a = Protocol.buildPacket(38, hex("401F0000"))
        val b = Protocol.buildPacket(41, hex("02"))
        val r = Protocol.Reassembler()
        assertEquals(0, r.feed(a.copyOfRange(0, 3)).size)
        val got = r.feed(a.copyOfRange(3, a.size) + b)
        assertEquals(listOf(38, 41), got.map { it.command })
        assertArrayEquals(hex("401F0000"), got[0].payload)
    }

    @Test fun reassemblerSkipsNoise() {
        val r = Protocol.Reassembler()
        val got = r.feed(hex("0102") + Protocol.buildPacket(41, hex("02")))
        assertEquals(1, got.size)
    }

    @Test fun watchEvents() {
        assertEquals(Protocol.WatchEvent.FIND_PHONE, Protocol.decodeWatchEvent(hex("FEEA2006" + "6200")))
        assertEquals(Protocol.WatchEvent.STOP_FIND_PHONE, Protocol.decodeWatchEvent(hex("FEEA20066 2FF".replace(" ", ""))))
        assertEquals(Protocol.WatchEvent.REMOTE_CAMERA, Protocol.decodeWatchEvent(hex("FEEA200566")))
        assertEquals(Protocol.WatchEvent.PLAY_PAUSE, Protocol.decodeWatchEvent(hex("FEEA20066706")))
        assertEquals(Protocol.WatchEvent.NEXT_TRACK, Protocol.decodeWatchEvent(hex("FEEA20066702")))
        assertNull(Protocol.decodeWatchEvent(hex("FEEA2006B050")))
        assertNull(Protocol.decodeWatchEvent(hex("FEEA200667FF")))
    }

    @Test fun batteryByte() {
        assertEquals(87, Protocol.battery(byteArrayOf(87)))
        assertNull(Protocol.battery(byteArrayOf(101)))
        assertNull(Protocol.battery(ByteArray(0)))
    }
}

/** Expected values below were produced by running the Python decoders on the same bytes. */
class DecodersTest {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    @Test fun liveActivity() {
        val a = Decoders.liveActivity(hex("59060 0A20400470000060000".replace(" ", "")))
        assertEquals(LiveActivity(1625, 1186, 71), a)
    }

    @Test fun historicalActivity() {
        assertEquals(DailyActivity(1, 1625, 1186, 71), Decoders.historicalActivity(hex("01590600A20400470000")))
    }

    @Test fun alarms() {
        val a = Decoders.alarms(hex("000100071E00003E0100000800000000"))
        assertEquals(2, a.size)
        assertEquals(listOf("monday", "tuesday", "wednesday", "thursday", "friday"), a[0].weekdays)
        assertEquals(7, a[0].hour); assertEquals(30, a[0].minute); assertEquals(false, a[1].enabled)
        val b = Decoders.alarms(hex("000001000100062D000041"))
        assertEquals(listOf("sunday", "saturday"), b.single().weekdays)
    }

    @Test fun workouts() {
        val w = Decoders.workouts(hex("00812469108F2469AC0D0101681000001C0C0000D2000000")).single()
        assertEquals("run", w.name); assertEquals(4200L, w.steps); assertEquals(3100L, w.distanceM); assertEquals(210, w.calories)
        assertEquals(3500, w.validSeconds)
        assertEquals("2025-11-25T00:00", Decoders.workoutLocal(w.startEpoch).toString())
    }

    @Test fun heartRateHistory() {
        val h = Decoders.heartRateHistory(hex("05003C3E41460000000000000000000058"))
        assertEquals(1, h.daysAgo); assertEquals(6, h.startHour)
        assertEquals(listOf(60, 62, 65, 70, 88), h.valid)
    }

    @Test fun hourly() {
        assertEquals(listOf(1, 2, 0, 3), Decoders.hourlyActivity(hex("00010002000000030005")).buckets)
    }

    @Test fun sleep() {
        val s = Decoders.pastSleep(hex("0301170A02001E030105"), 3)
        assertEquals(listOf("light", "restful", "rem"), s.map { it.name })
        assertEquals(23, s[0].hour); assertEquals(10, s[0].minute)
        try { Decoders.pastSleep(hex("0401170A"), 3); org.junit.Assert.fail() } catch (_: ProtocolException) {}
    }

    @Test fun languageGoalMoveReminder() {
        val l = Decoders.language(hex("0700008081"))
        assertEquals("arabic", l.current); assertEquals(listOf("english", "arabic", "swedish"), l.supported)
        assertEquals(8000, Decoders.stepGoal(hex("401F0000")))
        assertEquals(MoveReminder(60, 50, 10, 0, 22, 0), Decoders.moveReminder(hex("3C320A001600")))
    }

    @Test fun settingsKeepOldValueOnBadPayload() {
        val s = Decoders.applySetting(WatchSettings(units = "metric"), 42, ByteArray(0))
        assertEquals("metric", s.units)
        assertEquals("imperial", Decoders.applySetting(s, 42, byteArrayOf(1)).units)
    }
}

class AlertsAndChartTest {
    @Test fun batteryAlertFiresOnceAndRearms() {
        var armed = true
        val (f1, a1) = Alerts.batteryAlertDecision(14, armed); armed = a1
        assertTrue(f1)
        val (f2, a2) = Alerts.batteryAlertDecision(12, armed); armed = a2
        assertFalse(f2)
        val (f3, a3) = Alerts.batteryAlertDecision(18, armed); armed = a3
        assertFalse(f3); assertFalse(armed) // still disarmed between 15 and 20
        val (_, a4) = Alerts.batteryAlertDecision(60, armed)
        assertTrue(a4)
    }

    @Test fun daysLeftFromDrain() {
        val day = 86_400L
        val samples = listOf(0L to 90, day to 80, 2 * day to 70, 3 * day to 60)
        val d = ChartMath.daysLeft(samples)!!
        assertEquals(6.0, d, 0.01)
        assertNull(ChartMath.daysLeft(listOf(0L to 50, day to 60, 2 * day to 70))) // charging
        assertNull(ChartMath.daysLeft(listOf(0L to 50)))
    }

    @Test fun scaleHandlesFlatAndGaps() {
        val p = ChartMath.scale(listOf(70f, null, 70f), 100f, 50f)
        assertNull(p[1]); assertEquals(0f, p[0]!!.first, 0.01f); assertEquals(100f, p[2]!!.first, 0.01f)
        assertEquals(25f, p[0]!!.second, 0.01f) // flat data sits mid-height, no divide by zero
    }

    /** 0x67 arguments: play (0x00), toggle (0x06) and pause (0x07) are one action on the phone. */
    @Test fun sideButtonTransportArgumentsAllToggle() {
        fun frame(arg: Int) = byteArrayOf(0xFE.toByte(), 0xEA.toByte(), 0x00, 0x06, 0x67, arg.toByte())
        for (arg in listOf(0x00, 0x06, 0x07)) {
            assertEquals("0x67 arg 0x%02x".format(arg), Protocol.WatchEvent.PLAY_PAUSE, Protocol.decodeWatchEvent(frame(arg)))
        }
        assertEquals(Protocol.WatchEvent.PREVIOUS_TRACK, Protocol.decodeWatchEvent(frame(0x01)))
        assertEquals(Protocol.WatchEvent.NEXT_TRACK, Protocol.decodeWatchEvent(frame(0x02)))
        assertEquals(Protocol.WatchEvent.VOLUME_UP, Protocol.decodeWatchEvent(frame(0x04)))
        assertEquals(Protocol.WatchEvent.VOLUME_DOWN, Protocol.decodeWatchEvent(frame(0x05)))
    }

    @Test fun anUnknownSideButtonArgumentIsNotAnEvent() {
        val unknown = byteArrayOf(0xFE.toByte(), 0xEA.toByte(), 0x00, 0x06, 0x67, 0x7F)
        assertNull(Protocol.decodeWatchEvent(unknown))
        val shortFrame = byteArrayOf(0xFE.toByte(), 0xEA.toByte(), 0x00, 0x06, 0x67)
        assertNull(Protocol.decodeWatchEvent(shortFrame))
    }

    @Test fun formatting() {
        assertEquals("12 s ago", Fmt.age(12)); assertEquals("5 min ago", Fmt.age(300)); assertEquals("2 h ago", Fmt.age(7300))
        assertEquals("4.8 km", Fmt.km(4800)); assertEquals("6,603", Fmt.steps(6603)); assertEquals("eyadmkv.vercel.app", Fmt.host("https://eyadmkv.vercel.app/api/watch"))
    }
}

/**
 * The clock write. The band keeps local time in a GMT+8 frame, so these vectors pin both the byte order and
 * the eight-hour shift; change either and a band that was off for a week comes back on the wrong date.
 */
class ClockSyncTest {
    private fun hexOf(b: ByteArray) = b.joinToString("") { "%02X".format(it) }
    private val cairo: ZoneId = ZoneId.of("Africa/Cairo")

    /** Local wall clock in Cairo, the zone the vector was captured in. */
    private fun cairoAt(hour: Int, minute: Int): Instant =
        LocalDateTime.of(2026, 12, 25, hour, minute).atZone(cairo).toInstant()

    @Test fun payloadMatchesTheWorkedVector() {
        // Cairo 2026-12-25 21:30 local -> 6B 2E 6F D8 08 (Gadgetbridge / blerivo layout)
        assertEquals("6B2E6FD808", hexOf(Protocol.syncTimePayload(Protocol.wallClockSeconds(cairoAt(21, 30), cairo))))
    }

    @Test fun packetFraming() {
        // FE EA 20 0A 31 <seconds, big-endian> 08 - header and command byte as the watch expects them
        assertEquals("FEEA200A316B2E6FD808", hexOf(Protocol.syncTimePacket(cairoAt(21, 30), cairo)))
    }

    @Test fun secondsAreTheWallClockInTheBandsGmt8Frame() {
        // 21:30 on the band's screen means 21:30 read as GMT+8, which is 13:30 UTC, i.e. eight hours behind the
        // same wall clock read as UTC. Reading the payload back as GMT+8 must return the wall clock we sent.
        val payload = Protocol.syncTimePayload(Protocol.wallClockSeconds(cairoAt(21, 30), cairo))
        val sent = ((payload[0].toLong() and 0xFF) shl 24) or ((payload[1].toLong() and 0xFF) shl 16) or
            ((payload[2].toLong() and 0xFF) shl 8) or (payload[3].toLong() and 0xFF)
        assertEquals(LocalDateTime.of(2026, 12, 25, 21, 30), Instant.ofEpochSecond(sent).atZone(ZoneOffset.ofHours(8)).toLocalDateTime())
        assertEquals(8, payload[4].toInt())
        assertEquals(Protocol.wallClockSeconds(cairoAt(21, 30), cairo) - 8 * 3600L, sent)
    }

    @Test fun wallClockIsZoneIndependentOfTheBandsFrame() {
        // Same instant, two phones in different zones: the payload must follow the wall clock, not the instant.
        val instant = cairoAt(21, 30)
        val payload = Protocol.syncTimePayload(Protocol.wallClockSeconds(instant, ZoneId.of("Asia/Kolkata")))
        val sent = ((payload[0].toLong() and 0xFF) shl 24) or ((payload[1].toLong() and 0xFF) shl 16) or
            ((payload[2].toLong() and 0xFF) shl 8) or (payload[3].toLong() and 0xFF)
        assertEquals(LocalDateTime.of(2026, 12, 26, 1, 0), Instant.ofEpochSecond(sent).atZone(ZoneOffset.ofHours(8)).toLocalDateTime())
    }

    @Test fun rejectsAWallClockBeforeTheBandsEpoch() {
        try {
            Protocol.syncTimePayload(3_600)
            throw AssertionError("a wall clock before 1970-01-01 08:00 must be rejected")
        } catch (expected: IllegalArgumentException) {
            // the band's seconds are unsigned
        }
    }
}
