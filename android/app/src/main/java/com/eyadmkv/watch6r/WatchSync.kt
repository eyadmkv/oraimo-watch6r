package com.eyadmkv.watch6r

import kotlinx.coroutines.CancellationException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * One full read of everything the Python bridge reads after connecting (watch_manager snapshot):
 * battery, device info, step goal, settings, yesterday's activity, hourly steps, 5-minute heart-rate
 * history, sleep, workouts, blood oxygen, stress and alarms. Each step is independent: a command the
 * watch does not answer is skipped, never fatal, and the four step-7 reads back off to once a day
 * while they have never answered (see [VitalsBackoff]).
 */
class WatchSync(
    private val link: GattLink,
    private val session: WatchSession,
    private val db: HistoryDb,
    private val ctx: android.content.Context,
) {
    private val zone: ZoneId = ZoneId.systemDefault()

    private suspend fun <T> step(label: String, block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Status.log("sync $label: ${e.message ?: e.javaClass.simpleName}")
        null
    }

    suspend fun readBattery(): Int? = step("battery") {
        Protocol.battery(link.read(Protocol.BATTERY))?.also {
            AppState.update { s -> s.copy(battery = it) }
            db.addBattery(System.currentTimeMillis() / 1000, it)
        }
    }

    suspend fun run() {
        AppState.update { it.copy(syncing = true) }
        try {
            readBattery()
            val fw = step("firmware") { String(link.read(Protocol.FIRMWARE), Charsets.UTF_8).trim { c -> c == '\u0000' || c.isWhitespace() } }
            val sw = step("software") { String(link.read(Protocol.SOFTWARE), Charsets.UTF_8).trim { c -> c == '\u0000' || c.isWhitespace() } }
            AppState.update { it.copy(firmware = fw, software = sw, manufacturer = Protocol.MANUFACTURER_NAME) }

            step("goal") { session.query(38, timeoutMs = 3_000)?.let { Decoders.stepGoal(it) } }
                ?.let { g -> AppState.update { it.copy(goal = g) } }

            val now = System.currentTimeMillis() / 1000
            for (cmd in SETTING_COMMANDS) {
                val reply = step("setting $cmd") { session.query(cmd, timeoutMs = 2_500) } ?: continue
                AppState.update { it.copy(settings = Decoders.applySetting(it.settings, cmd, reply)) }
            }

            val today = LocalDate.now(zone)
            val past = ArrayList<DailyActivity>()
            for (idx in 1..2) {
                val d = step("activity $idx") { session.query(51, byteArrayOf(idx.toByte()), 4_000)?.let { Decoders.historicalActivity(it) } } ?: continue
                past += d
                db.putDay(today.minusDays(idx.toLong()), d.steps, d.distanceM, d.calories, now)
            }
            if (past.isNotEmpty()) AppState.update { it.copy(pastDays = past) }

            step("hourly") { session.query(89, byteArrayOf(0), 4_000)?.let { Decoders.hourlyActivity(it) } }
                ?.let { h -> AppState.update { it.copy(hourlyToday = h) } }

            val blocks = ArrayList<HrBlock>()
            for (idx in 0..7) {
                val b = step("hr history $idx") { session.query(53, byteArrayOf(idx.toByte()), 3_000)?.let { Decoders.heartRateHistory(it) } } ?: continue
                blocks += b
                val base = today.minusDays(b.daysAgo.toLong()).atStartOfDay(zone).plusHours(b.startHour.toLong())
                b.samples.forEachIndexed { i, bpm ->
                    if (bpm != 0) db.addHeartRate(base.plusMinutes(5L * i).toEpochSecond(), bpm)
                }
            }
            if (blocks.isNotEmpty()) AppState.update { it.copy(hrBlocks = blocks) }

            // Step 7: four questions, not four cards. Each is asked on the first sync of a day until
            // the band answers, then on every sync; a card appears only when a real value came back.
            // The refusals are named in Diagnostics, where a person can find them.
            if (Config.due(ctx, VitalRead.SLEEP, today)) {
                var stages = 0
                step("sleep today") { session.query(50, timeoutMs = 4_000)?.let { Decoders.sleepStages(it) } }?.let { st ->
                    stages += st.size
                    if (st.isNotEmpty()) { db.putSleep(today, st); AppState.update { it.copy(sleepToday = st) } }
                }
                step("sleep yesterday") { session.query(51, byteArrayOf(3), 4_000)?.let { Decoders.pastSleep(it, 3) } }?.let { st ->
                    stages += st.size
                    if (st.isNotEmpty()) { db.putSleep(today.minusDays(1), st); AppState.update { it.copy(sleepYesterday = st) } }
                }
                Config.noteAsk(ctx, VitalRead.SLEEP, today, stages)
                Status.log("sleep: ${if (stages > 0) "$stages stages" else "no answer"}")
            }

            if (Config.due(ctx, VitalRead.WORKOUTS, today)) {
                var sessions = 0
                step("workouts") { session.query(55, timeoutMs = 4_000)?.let { Decoders.workouts(it) } }?.let { w ->
                    sessions = w.size
                    if (w.isNotEmpty()) { db.putWorkouts(w); AppState.update { it.copy(workouts = db.workouts()) } }
                }
                Config.noteAsk(ctx, VitalRead.WORKOUTS, today, sessions)
                Status.log("workouts: ${if (sessions > 0) "$sessions sessions" else "no answer"}")
            }

            // Blood oxygen: the stored records (0xAB 02), not the sensor. 0x6B starts a measurement,
            // which is a write this app does not do; a 0x6B result the band sends on its own is still
            // decoded, in WatchService, and counts as an answer.
            if (Config.due(ctx, VitalRead.SPO2, today)) {
                var readings = 0
                step("spo2") { session.query(Protocol.SPO2_RECORDS_COMMAND, Protocol.spo2RecordsRequest(), 4_000)?.let { Decoders.spo2Records(it) } }?.let { list ->
                    readings = list.size
                    if (list.isNotEmpty()) db.putSpo2(list)
                }
                Config.noteAsk(ctx, VitalRead.SPO2, today, readings)
                Status.log("blood oxygen: ${if (readings > 0) "$readings readings" else "no answer"}")
            }

            // Stress: the stored records (0xB9 11 02); if that is empty, today's scheduled series
            // (0xB9 11 03 00), one value per 30 minutes.
            if (Config.due(ctx, VitalRead.STRESS, today)) {
                var readings = 0
                step("stress") { session.query(Protocol.STRESS_COMMAND, Protocol.stressRecordsRequest(), 4_000)?.let { Decoders.stressRecords(it) } }?.let { list ->
                    readings = list.size
                    if (list.isNotEmpty()) db.putStress(list)
                }
                if (readings == 0) {
                    step("stress today") { session.query(Protocol.STRESS_COMMAND, Protocol.stressDayRequest(0), 4_000)?.let { Decoders.stressDay(it) } }?.let { d ->
                        readings = d.values.count { it in 1..100 }
                        if (readings > 0) db.putStressDay(today, d.values)
                    }
                }
                Config.noteAsk(ctx, VitalRead.STRESS, today, readings)
                Status.log("stress: ${if (readings > 0) "$readings values" else "no answer"}")
            }
            AppState.update { it.copy(lastSyncAtMs = AppState.wallNow()) }
            Status.log("sync done")
        } finally {
            AppState.update { it.copy(syncing = false) }
        }
    }

    companion object {
        /** Read-only setting commands from the Python allow-list (33 alarms is handled as a setting too). */
        val SETTING_COMMANDS = intArrayOf(39, 42, 43, 46, 36, 40, 45, 136, 129, 130, 131, 41, 57, 164, 33)
    }
}
