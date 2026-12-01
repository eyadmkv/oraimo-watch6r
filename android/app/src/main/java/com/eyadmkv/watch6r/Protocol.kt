package com.eyadmkv.watch6r

import java.util.UUID

/** MOYOUNG-V2 constants and decoders, ported from src/oraimo_watch6r (protocol.py, decoders.py). */
object Protocol {
    private fun u(short: String): UUID = UUID.fromString("0000$short-0000-1000-8000-00805f9b34fb")

    val FEE1: UUID = u("fee1")          // live activity: read + notify
    val FEE2: UUID = u("fee2")          // command channel (write)
    val FEA1: UUID = u("fea1")          // compact step notifications
    val HEART_RATE: UUID = u("2a37")    // standard Heart Rate Measurement
    val MANUFACTURER: UUID = u("2a29")
    val CCCD: UUID = u("2902")

    const val MANUFACTURER_NAME = "MOYOUNG-V2"
    const val HR_TRIGGER_COMMAND = 109
    const val HR_MIN_BPM = 30
    const val HR_MAX_BPM = 240

    /** FE EA <len-high> <len-low> <command> <payload>; len includes the 5-byte header (mtu 247 form). */
    fun buildPacket(command: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        val total = 5 + payload.size
        val high = 0x20 + (total shr 8)
        return byteArrayOf(
            0xFE.toByte(), 0xEA.toByte(), high.toByte(), (total and 0xFF).toByte(), command.toByte(),
        ) + payload
    }

    private fun le(b: ByteArray, offset: Int, count: Int): Int {
        var v = 0
        for (i in 0 until count) v = v or ((b[offset + i].toInt() and 0xFF) shl (8 * i))
        return v
    }

    /** FEE1: steps, distance (m), calories as three little-endian 24-bit fields. Returns steps. */
    fun liveSteps(p: ByteArray): Int? = if (p.size >= 9) le(p, 0, 3) else null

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

    /** 0 means "sensor warming up / no skin contact"; never treat it as a reading. */
    fun plausibleBpm(bpm: Int): Boolean = bpm in HR_MIN_BPM..HR_MAX_BPM
}
