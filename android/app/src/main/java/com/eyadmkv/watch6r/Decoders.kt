package com.eyadmkv.watch6r

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset

class ProtocolException(message: String) : Exception(message)

/** Ports of src/oraimo_watch6r/decoders.py. All payloads are FEE3 reply payloads (header stripped). */
object Decoders {
    val LANGUAGES = listOf(
        "english", "chinese", "japanese", "korean", "german", "french", "spanish", "arabic", "russian",
        "traditional", "ukrainian", "italian", "portuguese", "dutch", "polish", "swedish", "finnish",
        "danish", "norwegian", "hungarian", "czech", "bulgarian", "romanian", "slovak", "latvian",
    )
    val WORKOUT_TYPES = listOf(
        "walk", "run", "biking", "rope", "badminton", "basketball", "football", "swim", "mountaineering",
        "tennis", "rugby", "golf", "yoga", "fitness", "dancing", "baseball", "elliptical",
        "indoor_cycling", "free_exercise", "rowing_machine",
    )
    val WEEKDAYS = listOf("sunday", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday")
    private val SLEEP_NAMES = mapOf(0 to "sober", 1 to "light", 2 to "restful", 3 to "rem")

    fun sleepName(code: Int): String = SLEEP_NAMES[code] ?: "unknown ($code)"

    /** The Python decoder reads workout epochs as wall-clock in UTC+8. Provisional, see README. */
    const val WATCH_UTC_OFFSET_HOURS = 8

    private fun need(p: ByteArray, n: Int, label: String) {
        if (p.size < n) throw ProtocolException("$label response requires at least $n bytes; got ${p.size}")
    }

    private fun u8(p: ByteArray, i: Int) = p[i].toInt() and 0xFF
    private fun le(p: ByteArray, off: Int, n: Int) = Protocol.le(p, off, n)
    private fun leLong(p: ByteArray, off: Int, n: Int): Long {
        var v = 0L
        for (i in 0 until n) v = v or ((p[off + i].toLong() and 0xFF) shl (8 * i))
        return v
    }

    fun stepGoal(p: ByteArray): Int { need(p, 4, "step goal"); return le(p, 0, 4) }

    fun timeFormat(p: ByteArray): String { need(p, 1, "time format"); return when (u8(p, 0)) { 0 -> "12-hour"; 1 -> "24-hour"; else -> "unknown (${u8(p, 0)})" } }
    fun units(p: ByteArray): String { need(p, 1, "units"); return when (u8(p, 0)) { 0 -> "metric"; 1 -> "imperial"; else -> "unknown (${u8(p, 0)})" } }
    fun deviceVersion(p: ByteArray): String { need(p, 1, "device version"); return when (u8(p, 0)) { 0 -> "chinese"; 1 -> "international"; else -> "unknown (${u8(p, 0)})" } }
    fun dominantHand(p: ByteArray): String { need(p, 1, "dominant hand"); return when (u8(p, 0)) { 0 -> "left"; 1 -> "right"; else -> "unknown (${u8(p, 0)})" } }
    fun activeWatchFace(p: ByteArray): Int { need(p, 1, "active watch face"); return u8(p, 0) }

    fun language(p: ByteArray): LanguageInfo {
        need(p, 5, "device language")
        val mask = ((u8(p, 1).toLong() shl 24) or (u8(p, 2).toLong() shl 16) or (u8(p, 3).toLong() shl 8) or u8(p, 4).toLong())
        val supported = LANGUAGES.filterIndexed { i, _ -> (mask shr i) and 1L == 1L }
        return LanguageInfo(LANGUAGES.getOrElse(u8(p, 0)) { "unknown (${u8(p, 0)})" }, supported)
    }

    fun watchFaceLayout(p: ByteArray): WatchFaceLayout {
        need(p, 37, "watch-face layout")
        return WatchFaceLayout(u8(p, 0), u8(p, 1), u8(p, 2), (u8(p, 3) shl 8) or u8(p, 4))
    }

    /** null when the payload is not a plain 0/1 byte (the Python code keeps those as raw settings). */
    fun boolSetting(p: ByteArray): Boolean? =
        if (p.size == 1 && (p[0].toInt() == 0 || p[0].toInt() == 1)) p[0].toInt() == 1 else null

    fun timeRange(p: ByteArray): TimeRange? =
        if (p.size == 4) TimeRange(u8(p, 0), u8(p, 1), u8(p, 2), u8(p, 3)) else null

    /** Layout inferred from one capture (3C 32 0A 00 16 00); provisional. */
    fun moveReminder(p: ByteArray): MoveReminder? =
        if (p.size < 6) null else MoveReminder(u8(p, 0), u8(p, 1), u8(p, 2), u8(p, 3), u8(p, 4), u8(p, 5))

    fun liveActivity(p: ByteArray): LiveActivity {
        need(p, 9, "live activity")
        return LiveActivity(le(p, 0, 3), le(p, 3, 3), le(p, 6, 3))
    }

    /** Command 51 with index 1 or 2: [index, steps24, distance24, calories24]. */
    fun historicalActivity(p: ByteArray): DailyActivity {
        need(p, 10, "historical activity")
        return DailyActivity(u8(p, 0), le(p, 1, 3), le(p, 4, 3), le(p, 7, 3))
    }

    fun heartRateHistory(p: ByteArray): HrBlock {
        need(p, 1, "heart-rate history")
        val index = u8(p, 0)
        val samples = p.drop(1).take(72).map { it.toInt() and 0xFF }
        return HrBlock(index, index / 4, (index % 4) * 6, samples)
    }

    fun sleepStages(p: ByteArray): List<SleepStage> {
        if (p.size % 3 != 0) throw ProtocolException("sleep response length must be a multiple of 3; got ${p.size}")
        return (0 until p.size step 3).map {
            val code = u8(p, it)
            SleepStage(code, SLEEP_NAMES[code] ?: "unknown ($code)", u8(p, it + 1), u8(p, it + 2))
        }
    }

    fun pastSleep(p: ByteArray, expectedIndex: Int? = null): List<SleepStage> {
        need(p, 1, "historical sleep")
        if (expectedIndex != null && u8(p, 0) != expectedIndex) {
            throw ProtocolException("sleep history index mismatch: expected $expectedIndex, got ${u8(p, 0)}")
        }
        return sleepStages(p.copyOfRange(1, p.size))
    }

    fun hourlyActivity(p: ByteArray): HourlyActivity {
        need(p, 1, "hourly activity")
        val body = p.copyOfRange(1, p.size)
        val usable = body.size - body.size % 2
        return HourlyActivity(u8(p, 0), (0 until usable step 2).map { le(body, it, 2) })
    }

    fun alarms(p: ByteArray): List<Alarm> {
        var data = p
        val count: Int
        if (p.size % 8 == 3) { count = u8(p, 2); data = p.copyOfRange(3, p.size) }
        else if (p.size % 8 == 0) count = p.size / 8
        else throw ProtocolException("invalid alarm payload length: ${p.size}")
        return (0 until minOf(count, data.size / 8)).map { i ->
            val e = data.copyOfRange(i * 8, i * 8 + 8)
            val mask = u8(e, 7)
            Alarm(u8(e, 0), u8(e, 1) != 0, u8(e, 3), u8(e, 4), mask, WEEKDAYS.filterIndexed { bit, _ -> mask and (1 shl bit) != 0 })
        }
    }

    fun workouts(p: ByteArray): List<Workout> {
        val out = ArrayList<Workout>()
        var off = 0
        while (off <= p.size - 24) {
            val e = p.copyOfRange(off, off + 24)
            off += 24
            if (e.all { it.toInt() == 0 }) continue
            val type = u8(e, 11)
            out += Workout(
                leLong(e, 0, 4), leLong(e, 4, 4), le(e, 8, 2), u8(e, 10), type,
                WORKOUT_TYPES.getOrElse(type) { "unknown ($type)" },
                leLong(e, 12, 4), leLong(e, 16, 4), le(e, 20, 2),
            )
        }
        return out
    }

    /** Wall-clock time the way the Python decoder shows it (static UTC+8). Provisional. */
    fun workoutLocal(epoch: Long): LocalDateTime =
        LocalDateTime.ofInstant(Instant.ofEpochSecond(epoch), ZoneOffset.ofHours(WATCH_UTC_OFFSET_HOURS))

    /** Fold one raw setting reply into [WatchSettings], keeping the old value when decoding fails. */
    fun applySetting(s: WatchSettings, command: Int, p: ByteArray): WatchSettings = runCatching {
        when (command) {
            39 -> s.copy(timeFormat = timeFormat(p))
            42 -> s.copy(units = units(p))
            43 -> s.copy(language = language(p))
            46 -> s.copy(deviceVersion = deviceVersion(p))
            36 -> s.copy(dominantHand = dominantHand(p))
            40 -> s.copy(quickView = boolSetting(p))
            45 -> s.copy(sedentaryReminder = boolSetting(p))
            136 -> s.copy(breathingLight = boolSetting(p))
            129 -> s.copy(dnd = timeRange(p))
            130 -> s.copy(quickViewSchedule = timeRange(p))
            131 -> s.copy(moveReminder = moveReminder(p))
            41 -> s.copy(activeWatchFace = activeWatchFace(p))
            57 -> s.copy(watchFaceLayout = watchFaceLayout(p))
            164 -> s.copy(powerSavingRaw = p.joinToString(" ") { "%02X".format(it) })
            33 -> s.copy(alarms = alarms(p))
            else -> s
        }
    }.getOrDefault(s)
}
