package com.eyadmkv.watch6r

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Date
import java.util.Locale

/** User settings. The secret is NOT here: it lives encrypted in [SecretStore]. */
object Config {
    const val DEFAULT_URL = "https://eyadmkv.vercel.app/api/watch"

    private fun p(c: Context) = c.getSharedPreferences("watch6r", Context.MODE_PRIVATE)

    fun url(c: Context): String = p(c).getString("url", DEFAULT_URL)?.ifBlank { DEFAULT_URL } ?: DEFAULT_URL
    fun setUrl(c: Context, v: String) = p(c).edit().putString("url", v.trim()).apply()
    fun secret(c: Context): String = SecretStore.get(c)
    fun setSecret(c: Context, v: String) = SecretStore.set(c, v)

    fun publishEnabled(c: Context) = p(c).getBoolean("publish", true)
    fun setPublishEnabled(c: Context, v: Boolean) = p(c).edit().putBoolean("publish", v).apply()

    fun keepHeartRate(c: Context) = p(c).getBoolean("keep_hr", true)
    fun setKeepHeartRate(c: Context, v: Boolean) = p(c).edit().putBoolean("keep_hr", v).apply()

    fun hrBatteryGuard(c: Context) = p(c).getBoolean("hr_guard", true)
    fun setHrBatteryGuard(c: Context, v: Boolean) = p(c).edit().putBoolean("hr_guard", v).apply()

    /** Seconds between step polls; same bounds as the bridge (1..60). */
    fun stepIntervalS(c: Context) = p(c).getInt("step_s", 3).coerceIn(1, 60)
    fun setStepIntervalS(c: Context, v: Int) = p(c).edit().putInt("step_s", v.coerceIn(1, 60)).apply()

    fun startOnBoot(c: Context) = p(c).getBoolean("boot", false)
    fun setStartOnBoot(c: Context, v: Boolean) = p(c).edit().putBoolean("boot", v).apply()

    /** True while the user wants the service running (set by Start, cleared by Stop); used after boot. */
    fun wantRunning(c: Context) = p(c).getBoolean("want_running", false)
    fun setWantRunning(c: Context, v: Boolean) = p(c).edit().putBoolean("want_running", v).apply()

    fun alertGoal(c: Context) = p(c).getBoolean("alert_goal", true)
    fun setAlertGoal(c: Context, v: Boolean) = p(c).edit().putBoolean("alert_goal", v).apply()
    fun alertBattery(c: Context) = p(c).getBoolean("alert_batt", true)
    fun setAlertBattery(c: Context, v: Boolean) = p(c).edit().putBoolean("alert_batt", v).apply()
    fun alertDisconnect(c: Context) = p(c).getBoolean("alert_disc", true)
    fun setAlertDisconnect(c: Context, v: Boolean) = p(c).edit().putBoolean("alert_disc", v).apply()

    fun lastGoalAlertDay(c: Context): String = p(c).getString("goal_day", "") ?: ""
    fun setLastGoalAlertDay(c: Context, d: LocalDate) = p(c).edit().putString("goal_day", d.toString()).apply()

    // Appearance, accent, language and units. A change to any of these recreates the activity.
    fun appearance(c: Context) = p(c).getString("appearance", Appearance.SYSTEM) ?: Appearance.SYSTEM
    fun setAppearance(c: Context, v: String) = p(c).edit().putString("appearance", v).apply()

    fun accent(c: Context) = p(c).getString("accent", Accents.default.key) ?: Accents.default.key
    fun setAccent(c: Context, v: String) = p(c).edit().putString("accent", v).apply()

    fun taught(c: Context): List<Taught> = Taught.decode(p(c).getString("taught", "") ?: "")
    fun setTaught(c: Context, v: List<Taught>) = p(c).edit().putString("taught", Taught.encode(v)).apply()

    fun language(c: Context) = p(c).getString("language", Loc.EN) ?: Loc.EN
    fun setLanguage(c: Context, v: String) = p(c).edit().putString("language", v).apply()

    fun units(c: Context) = p(c).getString("units", UnitSystem.METRIC) ?: UnitSystem.METRIC
    fun setUnits(c: Context, v: String) = p(c).edit().putString("units", v).apply()
    fun imperial(c: Context) = units(c) == UnitSystem.IMPERIAL

    /**
     * Sleep, workouts, blood oxygen and stress: what the app knows about whether the band answers
     * each one. A read that has never answered is asked once a day; one that answers is asked on
     * every sync. See [VitalsBackoff].
     */
    fun ask(c: Context, vital: VitalRead): AskState {
        val prefs = p(c)
        if (vital == VitalRead.SLEEP && !prefs.contains("ask_sleep_n")) migrateSleep(prefs)
        return AskState(
            askedDay = prefs.getString("ask_${vital.key}_day", null),
            askedCount = prefs.getInt("ask_${vital.key}_n", 0),
            answers = prefs.getInt("ask_${vital.key}_answers", 0),
            lastAnswerMs = prefs.getLong("ask_${vital.key}_last", 0L),
        )
    }

    /** Record one ask. [readings] is how many real values came back; 0 means the band did not answer. */
    fun noteAsk(c: Context, vital: VitalRead, today: LocalDate, readings: Int) {
        val old = ask(c, vital)
        p(c).edit()
            .putString("ask_${vital.key}_day", today.toString())
            .putInt("ask_${vital.key}_n", old.askedCount + 1)
            .putInt("ask_${vital.key}_answers", old.answers + if (readings > 0) 1 else 0)
            .putLong("ask_${vital.key}_last", if (readings > 0) System.currentTimeMillis() else old.lastAnswerMs)
            .apply()
    }

    /** A reading that arrived without the app asking, because the band measured on its own. */
    fun noteReading(c: Context, vital: VitalRead) {
        val old = ask(c, vital)
        p(c).edit()
            .putInt("ask_${vital.key}_answers", old.answers + 1)
            .putLong("ask_${vital.key}_last", System.currentTimeMillis())
            .apply()
    }

    /** Whether this read is due on this sync: first sync of the day, or any sync once it has answered. */
    fun due(c: Context, vital: VitalRead, today: LocalDate): Boolean = VitalsBackoff.due(ask(c, vital), today)

    /** The old sleep keys become the new record, so a phone that has been running does not start over. */
    private fun migrateSleep(prefs: android.content.SharedPreferences) {
        val asked = prefs.getLong("sleep_asked", 0L)
        if (asked <= 0L) return
        val day = java.time.Instant.ofEpochMilli(asked).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()
        val had = prefs.getBoolean("sleep_had", false)
        prefs.edit().putString("ask_sleep_day", day).putInt("ask_sleep_n", 1)
            .putInt("ask_sleep_answers", if (had) 1 else 0)
            .putLong("ask_sleep_last", if (had) asked else 0L).apply()
    }

    /** The old "watch buttons control phone media" switch. It no longer has a toggle; it is the
     *  fallback default for a button that has never been remapped, so a user who had it off stays off. */
    fun mediaKeys(c: Context) = p(c).getBoolean("media_keys", true)

    fun mapping(c: Context, e: Protocol.WatchEvent): Mapping =
        Mapping.decode(p(c).getString("map_${e.name}", null), ButtonMap.default(e, mediaKeys(c)))
    fun setMapping(c: Context, e: Protocol.WatchEvent, m: Mapping) = p(c).edit().putString("map_${e.name}", m.encode()).apply()


    // Phone notifications forwarded to the band.
    fun forwardNotifications(c: Context) = p(c).getBoolean("fwd_notify", false)
    fun setForwardNotifications(c: Context, v: Boolean) = p(c).edit().putBoolean("fwd_notify", v).apply()

    /** The apps the user picked; empty means every app except this one. */
    fun forwardedApps(c: Context): Set<String> = p(c).getStringSet("fwd_apps", emptySet()) ?: emptySet()
    fun setForwardedApps(c: Context, v: Set<String>) = p(c).edit().putStringSet("fwd_apps", v).apply()

    /**
     * What the second frame of a double-press does, or null when the control has none. Null means the
     * second press does exactly what the first one did, which is how the app behaved before this
     * existed: a double-tap on "next" still skips two tracks unless the user maps something else.
     */
    fun doubleMapping(c: Context, e: Protocol.WatchEvent): Mapping? =
        p(c).getString("map2_${e.name}", null)?.let { Mapping.decode(it, mapping(c, e)) }
    fun setDoubleMapping(c: Context, e: Protocol.WatchEvent, m: Mapping) =
        p(c).edit().putString("map2_${e.name}", m.encode()).apply()
    fun clearDoubleMapping(c: Context, e: Protocol.WatchEvent) = p(c).edit().remove("map2_${e.name}").apply()
}

/** Everything the screens show. One immutable snapshot so the UI can never see half an update. */
data class WatchData(
    val connected: Boolean = false,
    val watchName: String? = null,
    val hr: Int? = null, val hrAtMs: Long = 0,
    val steps: Int? = null, val stepsAtMs: Long = 0,
    val distanceM: Int? = null, val calories: Int? = null,
    val battery: Int? = null,
    val goal: Int? = null,
    val manufacturer: String? = null, val firmware: String? = null, val software: String? = null,
    val pastDays: List<DailyActivity> = emptyList(),
    val hrBlocks: List<HrBlock> = emptyList(),
    val hourlyToday: HourlyActivity? = null,
    val sleepToday: List<SleepStage>? = null,
    val sleepYesterday: List<SleepStage>? = null,
    val workouts: List<Workout> = emptyList(),
    val settings: WatchSettings = WatchSettings(),
    val syncing: Boolean = false,
    val lastSyncAtMs: Long = 0,
    val lastPushAtMs: Long = 0, val lastPushOk: Boolean? = null, val lastPushDetail: String = "",
    val findingPhone: Boolean = false,
    // A reading the user asked for, in flight or finished. Never set by a sync.
    val measuring: VitalRead? = null,
    val measureStartedAtMs: Long = 0,
    val measureValues: Map<VitalRead, Int> = emptyMap(),
    val measureValueAtMs: Map<VitalRead, Long> = emptyMap(),
    val measureFailed: VitalRead? = null,
)

object AppState {
    val data = MutableStateFlow(WatchData())
    fun update(f: (WatchData) -> WatchData) = data.update(f)
    fun reset() = data.update { WatchData(lastPushAtMs = it.lastPushAtMs, lastPushOk = it.lastPushOk, lastPushDetail = it.lastPushDetail) }
    /** Uptime clock, for UI cadence only; it does not survive a reboot. */
    fun now() = SystemClock.elapsedRealtime()

    /** Wall clock, for anything whose age a person reads. */
    fun wallNow() = System.currentTimeMillis()
    fun onHeartRate(bpm: Int) = update { it.copy(hr = bpm, hrAtMs = wallNow()) }
    fun onActivity(a: LiveActivity) = update { it.copy(steps = a.steps, stepsAtMs = wallNow(), distanceM = a.distanceM, calories = a.calories) }
    fun onSteps(n: Int) = update { it.copy(steps = n, stepsAtMs = wallNow()) }
}

/** Process-wide status line and rolling log the service writes and the screens display. */
object Status {
    val line = MutableStateFlow("stopped")
    val lines = MutableStateFlow<List<String>>(emptyList())
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    val lineFlow: StateFlow<String> get() = line

    fun log(msg: String) {
        val stamp = synchronized(fmt) { fmt.format(Date()) }
        lines.update { (it + "$stamp $msg").takeLast(120) }
    }

    fun set(state: String) {
        line.value = state
        log(state)
    }
}
