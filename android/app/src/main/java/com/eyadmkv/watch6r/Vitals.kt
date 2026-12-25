package com.eyadmkv.watch6r

import java.time.LocalDate

/**
 * The four questions roadmap step 7 asks the band, and the record of whether it has ever answered
 * each. Steps, heart rate and battery come back every time; these four may never come back at all,
 * so each one is a question with an answer, not a card with a placeholder.
 */
enum class VitalRead(val key: String, val timeoutMs: Long) {
    /** The band measures for about 75 s and then reports once; two minutes is the window before "no answer". */
    SPO2("spo2", 120_000),
    STRESS("stress", 60_000),
    SLEEP("sleep", 0),
    WORKOUTS("workouts", 0);

    /** The name a person reads in Diagnostics. */
    fun label(): String = when (this) {
        SPO2 -> Loc.t("Blood oxygen")
        STRESS -> Loc.t("Stress")
        SLEEP -> Loc.t("Sleep")
        WORKOUTS -> Loc.t("Workouts")
    }
}

/** What the app knows about one question: when it was last asked, and whether the band answered. */
data class AskState(
    val askedDay: String? = null,
    val askedCount: Int = 0,
    val answers: Int = 0,
    val lastAnswerMs: Long = 0,
) {
    val everAnswered: Boolean get() = answers > 0
}

object VitalsBackoff {
    /**
     * Ask on the first sync of a day, and keep asking on every sync only once the band has answered.
     * A command that has never answered is asked once a day at most, so a sync is not two wasted
     * round trips per connection; a command that answers is never throttled, because a working read
     * is worth the round trip.
     */
    fun due(state: AskState, today: LocalDate): Boolean =
        state.askedCount == 0 || state.everAnswered || state.askedDay != today.toString()
}

/**
 * The word next to a stress score. The band sends a number from 1 to 100 and no label; these bands
 * are the app's own presentation, not something the watch reports, and they are here only so a
 * number reads as something a person can act on.
 */
fun stressWord(score: Int): String = when {
    score < 30 -> Loc.t("Low")
    score < 60 -> Loc.t("Normal")
    score < 80 -> Loc.t("High")
    else -> Loc.t("Very high")
}
