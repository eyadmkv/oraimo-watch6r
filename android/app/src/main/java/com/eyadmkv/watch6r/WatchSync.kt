package com.eyadmkv.watch6r

import kotlinx.coroutines.CancellationException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * One full read of everything the Python bridge reads after connecting (watch_manager snapshot):
 * battery, device info, step goal, settings, yesterday's activity, hourly steps, 5-minute heart-rate
 * history, sleep, workouts and alarms. Each step is independent: a command the watch does not answer
 * (sleep, alarms and workouts have never returned data on the author's watch) is skipped, never fatal.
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

            // The band has never answered the sleep query. Ask on every sync while it answers,
            // then once a day, so a sync is not two wasted round trips per connection.
            if (Config.sleepDue(ctx)) {
                var gotSleep = false
                step("sleep today") { session.query(50, timeoutMs = 4_000)?.let { Decoders.sleepStages(it) } }?.let { st ->
                    gotSleep = true
                    db.putSleep(today, st); AppState.update { it.copy(sleepToday = st) }
                }
                step("sleep yesterday") { session.query(51, byteArrayOf(3), 4_000)?.let { Decoders.pastSleep(it, 3) } }?.let { st ->
                    gotSleep = true
                    db.putSleep(today.minusDays(1), st); AppState.update { it.copy(sleepYesterday = st) }
                }
                Config.noteSleepAsk(ctx, System.currentTimeMillis(), gotSleep)
            }
            step("workouts") { session.query(55, timeoutMs = 4_000)?.let { Decoders.workouts(it) } }?.let { w ->
                db.putWorkouts(w); AppState.update { it.copy(workouts = db.workouts()) }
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
