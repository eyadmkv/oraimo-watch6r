package com.eyadmkv.watch6r

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The last values worth showing. Times are wall clock; a value older than today is not today's. */
data class WidgetSnapshot(
    val steps: Int? = null, val stepsDay: String = "", val goal: Int? = null,
    val hr: Int? = null, val hrDay: String = "", val hrTime: String = "",
    val battery: Int? = null, val connected: Boolean = false,
)

data class WidgetLines(val steps: String, val goal: String, val heart: String, val watch: String)

/** Pure text for the home screen widget, Western digits in both languages. */
object WidgetText {
    /**
     * ISO day of a wall-clock timestamp. The snapshot's times come from [AppState.wallNow] (Support.kt),
     * so they are already wall clock and must not be rebased against the uptime clock.
     */
    fun day(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().toString()

    /** 24-hour wall clock of a timestamp, Western digits. */
    fun clock(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(ms).atZone(zone).format(DateTimeFormatter.ofPattern("H:mm", Locale.US))

    fun lines(s: WidgetSnapshot, today: String, arabic: Boolean): WidgetLines {
        fun n(v: Int) = String.format(Locale.US, "%,d", v)
        val steps = s.steps?.takeIf { s.stepsDay == today }?.let { n(it) } ?: "--"
        val goal = when {
            s.goal == null -> if (arabic) "خطوة" else "steps"
            arabic -> "من ${n(s.goal)} خطوة"
            else -> "of ${n(s.goal)} steps"
        }
        val bpm = if (arabic) "نبضة/د" else "bpm"
        val heart = if (s.hr != null && s.hrDay == today) "\u2665 ${s.hr} $bpm \u00B7 ${s.hrTime}" else "\u2665 --"
        val state = if (s.connected) (if (arabic) "متصل" else "Connected") else (if (arabic) "غير متصل" else "Not connected")
        val battery = s.battery?.let { " \u00B7 " + (if (arabic) "البطارية" else "Battery") + " $it%" } ?: ""
        return WidgetLines(steps, goal, heart, state + battery)
    }
}
