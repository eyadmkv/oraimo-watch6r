package com.eyadmkv.watch6r

data class LiveActivity(val steps: Int, val distanceM: Int, val calories: Int)
data class DailyActivity(val dayIndex: Int, val steps: Int, val distanceM: Int, val calories: Int)
data class HrBlock(val index: Int, val daysAgo: Int, val startHour: Int, val samples: List<Int>) {
    val valid get() = samples.filter { it != 0 }
}
data class HourlyActivity(val dayIndex: Int, val buckets: List<Int>)
data class SleepStage(val code: Int, val name: String, val hour: Int, val minute: Int)
data class Alarm(val index: Int, val enabled: Boolean, val hour: Int, val minute: Int, val repeatMask: Int, val weekdays: List<String>)
data class Workout(
    val startEpoch: Long, val endEpoch: Long, val validSeconds: Int, val entry: Int,
    val type: Int, val name: String, val steps: Long, val distanceM: Long, val calories: Int,
)
data class TimeRange(val startHour: Int, val startMinute: Int, val endHour: Int, val endMinute: Int)
data class MoveReminder(val periodMin: Int, val steps: Int, val startHour: Int, val startMinute: Int, val endHour: Int, val endMinute: Int)
data class LanguageInfo(val current: String, val supported: List<String>)
data class WatchFaceLayout(val timePosition: Int, val timeTop: Int, val timeBottom: Int, val textColorRgb565: Int)

/** Settings the watch reports. Null means "not asked yet or no answer". Raw bytes are kept for unknown layouts. */
data class WatchSettings(
    val timeFormat: String? = null,
    val units: String? = null,
    val language: LanguageInfo? = null,
    val deviceVersion: String? = null,
    val dominantHand: String? = null,
    val quickView: Boolean? = null,
    val sedentaryReminder: Boolean? = null,
    val breathingLight: Boolean? = null,
    val dnd: TimeRange? = null,
    val quickViewSchedule: TimeRange? = null,
    val moveReminder: MoveReminder? = null,
    val activeWatchFace: Int? = null,
    val watchFaceLayout: WatchFaceLayout? = null,
    val powerSavingRaw: String? = null,
    val alarms: List<Alarm>? = null,
)

/** A blood-oxygen reading the band stored: percent, at the moment it was taken, as a phone epoch. */
data class Spo2Reading(val percent: Int, val atMs: Long)

/** A stress score the band stored, 1..100, at the moment it was taken, as a phone epoch. */
data class StressReading(val score: Int, val atMs: Long)

/** One day of scheduled stress values, one per 30 minutes from midnight. */
data class StressDay(val daysAgo: Int, val values: List<Int>)
