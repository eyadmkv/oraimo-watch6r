package com.eyadmkv.watch6r

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

/** MOYOUNG-V2 constants, packet framing and message building. Port of src/oraimo_watch6r/protocol.py. */
object Protocol {
    private fun u(short: String): UUID = UUID.fromString("0000$short-0000-1000-8000-00805f9b34fb")

    val FEE1: UUID = u("fee1")          // live activity: read + notify
    val FEE2: UUID = u("fee2")          // command channel (write)
    val FEE3: UUID = u("fee3")          // command replies and watch events (notify)
    val FEA1: UUID = u("fea1")          // compact step notifications
    val HEART_RATE: UUID = u("2a37")    // standard Heart Rate Measurement
    val BATTERY: UUID = u("2a19")
    val MANUFACTURER: UUID = u("2a29")
    val FIRMWARE: UUID = u("2a26")
    val SOFTWARE: UUID = u("2a28")
    val CCCD: UUID = u("2902")

    const val MANUFACTURER_NAME = "MOYOUNG-V2"
    const val HR_TRIGGER_COMMAND = 109
    const val MESSAGE_COMMAND = 0x41
    const val SYNC_TIME_COMMAND = 0x31

    // -- step 7 reads, from the public Moyoung reference (Gadgetbridge's protocol page and the
    //    blerivo-core Moyoung implementation, which carries the documented frames in its tests) --

    /** 0xAB asks for stored measurements; the first payload byte picks the kind. 0x02 is SpO2. */
    const val SPO2_RECORDS_COMMAND = 0xAB
    const val SPO2_RECORDS_KIND = 0x02

    /** 0x6B is the SpO2 measurement: 0x00 starts the sensor and its result arrives as a 0x6B notify. */
    const val SPO2_MEASURE_COMMAND = 0x6B

    /** 0xB9 is the extended command; stress lives in reply group 0x11 (request group 0x01 + 0x10). */
    const val STRESS_COMMAND = 0xB9
    const val STRESS_REPLY_GROUP = 0x11
    const val STRESS_RECORDS_SUBCOMMAND = 0x02
    const val STRESS_DAY_SUBCOMMAND = 0x03
    const val STRESS_SUPPORT_SUBCOMMAND = 0x04
    const val STRESS_MEASURE_SUBCOMMAND = 0x00
    /** The band keeps local time in a GMT+8 frame; see syncTimePayload. */
    const val WATCH_ZONE_SECONDS = 8 * 3600L
    const val WATCH_ZONE_MARKER = 0x08
    const val MAX_MESSAGE_BYTES = 120
    const val HR_MIN_BPM = 30
    const val HR_MAX_BPM = 240

    const val HEADER_SIZE = 5
    const val MAX_PACKET_SIZE = 4096

    /** FE EA <len-high> <len-low> <command> <payload>; len includes the 5-byte header (mtu 247 form). */
    fun buildPacket(command: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        require(command in 0..255) { "command must be between 0 and 255" }
        val total = HEADER_SIZE + payload.size
        require(total <= MAX_PACKET_SIZE) { "packet exceeds maximum size" }
        val high = 0x20 + (total shr 8)
        return byteArrayOf(
            0xFE.toByte(), 0xEA.toByte(), high.toByte(), (total and 0xFF).toByte(), command.toByte(),
        ) + payload
    }

    /**
     * The band's own clock, counted as seconds of the local wall clock "as if it were UTC". 21:30 in Cairo on
     * 2026-12-25 is 1,798,205,400 here whether Cairo is on UTC+2 or UTC+3, which is the whole point: the band
     * has no time zone of its own and is told what its screen should read.
     */
    fun wallClockSeconds(instant: Instant, zone: ZoneId): Long =
        instant.atZone(zone).toLocalDateTime().toInstant(ZoneOffset.UTC).epochSecond

    /**
     * Payload for [SYNC_TIME_COMMAND]: the wall clock moved into the band's GMT+8 frame, four bytes big-endian,
     * plus the 0x08 zone marker the vendor app always sends. This is what makes a band that has been off for
     * days come back on the right date, because every record it stores is stamped in the same frame.
     */
    fun syncTimePayload(wallClockSecond: Long): ByteArray {
        val watchSeconds = wallClockSecond - WATCH_ZONE_SECONDS
        require(watchSeconds in 0..0xFFFF_FFFFL) { "wall clock out of range for the band's epoch: $wallClockSecond" }
        return byteArrayOf(
            (watchSeconds ushr 24).toByte(),
            (watchSeconds ushr 16).toByte(),
            (watchSeconds ushr 8).toByte(),
            watchSeconds.toByte(),
            WATCH_ZONE_MARKER.toByte(),
        )
    }

    /** Fire-and-forget clock packet. The band does not answer 0x31. */
    fun syncTimePacket(instant: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): ByteArray =
        buildPacket(SYNC_TIME_COMMAND, syncTimePayload(wallClockSeconds(instant, zone)))

    /** Total packet length from the 4 header bytes, or -1 when this is not a packet start. */
    fun packetLength(b: ByteArray, from: Int = 0, size: Int = b.size - from): Int {
        if (size < 4 || b[from] != 0xFE.toByte() || b[from + 1] != 0xEA.toByte()) return -1
        val hb = b[from + 2].toInt() and 0xFF
        val high = when {
            hb == 0x10 -> 0
            hb >= 0x20 -> hb - 0x20
            else -> return -1
        }
        return (high shl 8) or (b[from + 3].toInt() and 0xFF)
    }

    class Packet(val command: Int, val payload: ByteArray, val raw: ByteArray)

    /** Mirrors PacketReassembler: notifications may split or glue packets. */
    class Reassembler(private val maxPacket: Int = MAX_PACKET_SIZE) {
        private var buf = ByteArray(0)

        fun reset() { buf = ByteArray(0) }

        fun feed(fragment: ByteArray): List<Packet> {
            buf += fragment
            val out = ArrayList<Packet>()
            while (buf.size >= 4) {
                if (buf[0] != 0xFE.toByte() || buf[1] != 0xEA.toByte()) { buf = buf.copyOfRange(1, buf.size); continue }
                val total = packetLength(buf)
                if (total < HEADER_SIZE || total > maxPacket) { buf = buf.copyOfRange(1, buf.size); continue }
                if (buf.size < total) break
                val raw = buf.copyOfRange(0, total)
                buf = buf.copyOfRange(total, buf.size)
                out += Packet(raw[4].toInt() and 0xFF, raw.copyOfRange(5, raw.size), raw)
            }
            if (buf.size > maxPacket) reset()
            return out
        }
    }

    /** Same checks as WatchClient.send_message: printable ASCII, 1..120 bytes, icon 0..31. */
    fun messagePacket(message: String, icon: Int = 1): ByteArray {
        require(message.isNotBlank()) { "Message cannot be empty." }
        val bytes = message.toByteArray(Charsets.US_ASCII)
        require(message.all { it.code in 0x20..0x7E }) { "Only printable ASCII messages are supported." }
        require(bytes.size <= MAX_MESSAGE_BYTES) { "Message cannot exceed $MAX_MESSAGE_BYTES characters." }
        require(icon in 0 until 0x20) { "Unsupported message icon type." }
        return buildPacket(MESSAGE_COMMAND, byteArrayOf(icon.toByte()) + bytes)
    }


    /**
     * Commands the app sends as queries. Anything the watch sends back for one of these is data - a battery
     * percentage, a step count, a settings block - never a control, so a taught frame must not be one.
     */
    val DATA_COMMANDS: Set<Int> = setOf(
        33, 36, 38, 39, 40, 41, 42, 43, 45, 46, 50, 51, 53, 55, 57, 89, 109, 129, 130, 131, 136, 164,
    )

    // -- step 7 request payloads ------------------------------------------------------------------

    /** 0xAB 02: the stored SpO2 records. Read-only: nothing is started, nothing is written to the band. */
    fun spo2RecordsRequest(): ByteArray = byteArrayOf(SPO2_RECORDS_KIND.toByte())

    /** 0xB9 11 02: the stored stress records. */
    fun stressRecordsRequest(): ByteArray =
        byteArrayOf(STRESS_REPLY_GROUP.toByte(), STRESS_RECORDS_SUBCOMMAND.toByte())

    /** 0xB9 11 03 <day>: today's (0) or yesterday's (1) scheduled stress, one value per 30 minutes. */
    fun stressDayRequest(daysAgo: Int): ByteArray {
        require(daysAgo in 0..1) { "stress day must be 0 (today) or 1 (yesterday)" }
        return byteArrayOf(STRESS_REPLY_GROUP.toByte(), STRESS_DAY_SUBCOMMAND.toByte(), daysAgo.toByte())
    }

    /**
     * 0x6B 00 starts the SpO2 sensor. The vendor app sends 0x00 to start and 0xFF to stop; the band
     * reports one result when it finishes and stops on its own, so the stop form is not needed.
     * This is one of only two packets in the app that start a sensor, and both are sent only when
     * the user taps for that reading.
     */
    fun spo2MeasureRequest(): ByteArray = byteArrayOf(0x00)

    /** 0xB9 01 00 00: the stress measurement, group 0x01, sub-command 0x00, argument 0x00 (start). */
    fun stressMeasureRequest(): ByteArray = byteArrayOf(0x01, 0x00, 0x00)

    /**
     * True for the commands the watch answers on FEE3 and whose reply must match the request's first byte.
     * The two step-7 reads are here too: 0xAB echoes the kind byte (0x02 for blood oxygen) and 0xB9
     * echoes its reply group (0x11 for stress), so a stray measurement cannot answer a records query.
     */
    fun replyMustMatchFirstByte(command: Int) =
        command == 51 || command == 53 || command == 89 ||
            command == SPO2_RECORDS_COMMAND || command == STRESS_COMMAND

    // -- little decoders for the notification characteristics -----------------------------------

    internal fun le(b: ByteArray, offset: Int, count: Int): Int {
        var v = 0
        for (i in 0 until count) v = v or ((b[offset + i].toInt() and 0xFF) shl (8 * i))
        return v
    }

    /** FEE1: steps, distance (m), calories as three little-endian 24-bit fields. Returns steps. */
    fun liveSteps(p: ByteArray): Int? = if (p.size >= 9) le(p, 0, 3) else null

    fun liveActivity(p: ByteArray): LiveActivity? =
        if (p.size >= 9) LiveActivity(le(p, 0, 3), le(p, 3, 3), le(p, 6, 3)) else null

    /** FEA1: 01 + 24-bit little-endian steps. */
    fun compactSteps(p: ByteArray): Int? =
        if (p.size == 4 && p[0] == 1.toByte()) le(p, 1, 3) else null

    /** Standard Heart Rate Measurement: flags bit 0 selects 8- or 16-bit bpm. */
    fun heartRate(p: ByteArray): Int? {
        if (p.size < 2) return null
        val flags = p[0].toInt() and 0xFF
        return if ((flags and 0x01) != 0) {
            if (p.size < 3) null else le(p, 1, 2)
        } else {
            p[1].toInt() and 0xFF
        }
    }

    /** Battery Level characteristic: one byte, 0..100. */
    fun battery(p: ByteArray): Int? =
        if (p.isEmpty()) null else (p[0].toInt() and 0xFF).takeIf { it <= 100 }

    /** 0 means "sensor warming up / no skin contact"; never treat it as a reading. */
    fun plausibleBpm(bpm: Int): Boolean = bpm in HR_MIN_BPM..HR_MAX_BPM

    // -- unsolicited watch events on FEE3 (bridge/windows_media.py decode_media_event) -----------

    enum class WatchEvent {
        REMOTE_CAMERA, FIND_PHONE, STOP_FIND_PHONE, PREVIOUS_TRACK, NEXT_TRACK, VOLUME_UP, VOLUME_DOWN, PLAY_PAUSE,
    }

    fun decodeWatchEvent(p: ByteArray): WatchEvent? {
        if (p.size == 5 && p[0] == 0xFE.toByte() && p[1] == 0xEA.toByte() && p[3] == 0x05.toByte() && p[4] == 0x66.toByte()) {
            return WatchEvent.REMOTE_CAMERA
        }
        if (p.size != 6 || p[0] != 0xFE.toByte() || p[1] != 0xEA.toByte() || p[3] != 0x06.toByte()) return null
        val cmd = p[4].toInt() and 0xFF
        val arg = p[5].toInt() and 0xFF
        if (cmd == 0x62 && arg == 0x00) return WatchEvent.FIND_PHONE
        if (cmd == 0x62 && arg == 0xFF) return WatchEvent.STOP_FIND_PHONE
        if (cmd == 0x67) return when (arg) {
            0x01 -> WatchEvent.PREVIOUS_TRACK
            0x02 -> WatchEvent.NEXT_TRACK
            0x04 -> WatchEvent.VOLUME_UP
            0x05 -> WatchEvent.VOLUME_DOWN
            // 0x00 play/pause, 0x06 toggle and 0x07 pause are one transport action on the phone:
            // the app has no separate pause, so all three toggle playback.
            0x00, 0x06, 0x07 -> WatchEvent.PLAY_PAUSE
            else -> null
        }
        return null
    }
}
