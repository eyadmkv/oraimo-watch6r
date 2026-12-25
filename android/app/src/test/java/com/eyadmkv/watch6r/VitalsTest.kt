package com.eyadmkv.watch6r

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import java.util.TimeZone

/**
 * Step 7's four reads. The frames here are the ones the public Moyoung reference documents: 0xAB 02
 * for stored blood oxygen, and the 0xB9 extended space for stress (reply group 0x11, sub-commands
 * 0x02 records, 0x03 day series, 0x04 support). The band's stored times are wall-clock in its GMT+8
 * frame, so the tests pin the default zone to UTC and check the conversion explicitly.
 */
class VitalsTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    private fun hexOf(b: ByteArray) = b.joinToString("") { "%02X".format(it) }
    private lateinit var zone: TimeZone

    /** 08:00 on 2026-11-29 in the band's own frame, the reference's sample timestamp. */
    private val at = 1_795_910_400L

    /** The same moment as a phone epoch in UTC: the band's frame is GMT+8, so 08:00 there is 08:00 UTC. */
    private val atMs = (at + 8 * 3600) * 1000
    private fun stamp(t: Long) = bytes(
        (t and 0xFF).toInt(), ((t shr 8) and 0xFF).toInt(), ((t shr 16) and 0xFF).toInt(), ((t shr 24) and 0xFF).toInt(),
    )

    @Before fun utc() {
        zone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }

    @After fun restore() = TimeZone.setDefault(zone)

    // -- the frames ------------------------------------------------------------------------------

    @Test fun spo2RecordsQueryIsTheDocumentedFrame() {
        // 0xAB 02 with no payload: FE EA 20 06 AB 02
        assertEquals("FEEA2006AB02", hexOf(Protocol.buildPacket(Protocol.SPO2_RECORDS_COMMAND, Protocol.spo2RecordsRequest())))
    }

    @Test fun stressRecordsQueryIsTheDocumentedFrame() {
        // 0xB9 11 02: FE EA 20 07 B9 11 02
        assertEquals("FEEA2007B91102", hexOf(Protocol.buildPacket(Protocol.STRESS_COMMAND, Protocol.stressRecordsRequest())))
    }

    @Test fun stressDayQueryIsTheDocumentedFrame() {
        // 0xB9 11 03 00 for today: FE EA 20 08 B9 11 03 00
        assertEquals("FEEA2008B9110300", hexOf(Protocol.buildPacket(Protocol.STRESS_COMMAND, Protocol.stressDayRequest(0))))
        assertEquals("FEEA2008B9110301", hexOf(Protocol.buildPacket(Protocol.STRESS_COMMAND, Protocol.stressDayRequest(1))))
    }

    @Test fun vitalsRepliesMustEchoTheirKindByte() {
        assertTrue(Protocol.replyMustMatchFirstByte(Protocol.SPO2_RECORDS_COMMAND))
        assertTrue(Protocol.replyMustMatchFirstByte(Protocol.STRESS_COMMAND))
    }

    @Test fun theTwoManualMeasurementFramesAreTheDocumentedOnes() {
        // 0x6B 00 starts the SpO2 sensor; 0xB9 01 00 00 starts the stress sensor.
        assertEquals("FEEA20066B00", hexOf(Protocol.buildPacket(Protocol.SPO2_MEASURE_COMMAND, Protocol.spo2MeasureRequest())))
        assertEquals("FEEA2008B9010000", hexOf(Protocol.buildPacket(Protocol.STRESS_COMMAND, Protocol.stressMeasureRequest())))
    }

    // -- blood oxygen ----------------------------------------------------------------------------

    @Test fun readsSpo2Records() {
        // kind 0x02, one unread byte, then a percent and its u32 LE time
        val payload = bytes(0x02, 0x00) + bytes(97) + stamp(at)
        val list = Decoders.spo2Records(payload)
        assertEquals(1, list.size)
        assertEquals(97, list[0].percent)
        assertEquals(atMs, list[0].atMs)
    }

    @Test fun spo2DropsARecordWithNoReading() {
        val payload = bytes(0x02, 0x00) + bytes(0) + stamp(at) + bytes(95) + stamp(at + 60)
        val list = Decoders.spo2Records(payload)
        assertEquals(1, list.size)
        assertEquals(95, list[0].percent)
    }

    @Test fun spo2RejectsAnotherKindAndABrokenLength() {
        for (bad in listOf(bytes(0x00, 0x00) + bytes(97) + stamp(at), bytes(0x02, 0x00, 97, 1, 2))) {
            try { Decoders.spo2Records(bad); org.junit.Assert.fail("accepted ${hexOf(bad)}") } catch (_: ProtocolException) {}
        }
    }

    @Test fun liveSpo2IsOneByteAndZeroIsNoReading() {
        assertEquals(97, Decoders.spo2Live(bytes(97)))
        assertNull(Decoders.spo2Live(bytes(0)))
        assertNull(Decoders.spo2Live(bytes()))
    }

    // -- stress ----------------------------------------------------------------------------------

    @Test fun readsStressRecords() {
        val payload = bytes(0x11, 0x02, 0x00) + bytes(57) + stamp(at)
        val list = Decoders.stressRecords(payload)
        assertEquals(1, list.size)
        assertEquals(57, list[0].score)
        assertEquals(atMs, list[0].atMs)
    }

    @Test fun stressDropsAZeroScoreAndRejectsAnotherGroup() {
        assertEquals(1, Decoders.stressRecords(bytes(0x11, 0x02, 0x00) + bytes(0) + stamp(at) + bytes(64) + stamp(at)).size)
        try {
            Decoders.stressRecords(bytes(0x01, 0x02, 0x00) + bytes(57) + stamp(at))
            org.junit.Assert.fail("accepted a request group as a reply")
        } catch (_: ProtocolException) {}
    }

    @Test fun readsStressDaySeries() {
        val day = Decoders.stressDay(bytes(0x11, 0x03, 0x00, 40, 0, 55))
        assertEquals(0, day.daysAgo)
        assertEquals(listOf(40, 0, 55), day.values)
        assertEquals(1, Decoders.stressDay(bytes(0x11, 0x03, 0x01, 30)).daysAgo)
    }

    @Test fun readsStressSupport() {
        assertEquals(true, Decoders.stressSupport(bytes(0x11, 0x04, 0x01)))
        assertEquals(false, Decoders.stressSupport(bytes(0x11, 0x04, 0x00)))
        assertNull(Decoders.stressSupport(bytes(0x11, 0x02, 0x01)))
    }

    @Test fun readsStressMeasurementAndTreatsZeroAsNoReading() {
        assertEquals(57, Decoders.stressMeasure(bytes(0x11, 0x00, 57)))
        assertNull(Decoders.stressMeasure(bytes(0x11, 0x00, 0)))
        assertNull(Decoders.stressMeasure(bytes(0x11, 0x02, 57)))
    }

    // -- the backoff -----------------------------------------------------------------------------

    @Test fun asksOnceADayUntilTheBandAnswers() {
        val today = LocalDate.of(2026, 12, 25)
        val never = AskState()
        assertTrue("never asked", VitalsBackoff.due(never, today))

        val askedToday = AskState(askedDay = today.toString(), askedCount = 1)
        assertFalse("asked today with no answer", VitalsBackoff.due(askedToday, today))
        assertTrue("a new day", VitalsBackoff.due(askedToday, today.plusDays(1)))

        val answeredToday = askedToday.copy(answers = 1, lastAnswerMs = 1L)
        assertTrue("a read that answers is asked every sync", VitalsBackoff.due(answeredToday, today))
    }
}
