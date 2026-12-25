package com.eyadmkv.watch6r

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** The widget's four lines. Times are wall clock, and a value from another day is not today's. */
class WidgetTextTest {
    private val today = "2026-12-25"
    private val yesterday = "2026-12-24"
    private val cairo: ZoneId = ZoneId.of("Africa/Cairo")

    private fun snap(
        steps: Int? = 8123, stepsDay: String = today, goal: Int? = 8000,
        hr: Int? = 72, hrDay: String = today, hrTime: String = "9:41",
        battery: Int? = 87, connected: Boolean = true,
    ) = WidgetSnapshot(steps, stepsDay, goal, hr, hrDay, hrTime, battery, connected)

    @Test fun stepsFromTodayAreGrouped() {
        assertEquals("8,123", WidgetText.lines(snap(), today, false).steps)
    }

    @Test fun stepsFromYesterdayShowDashes() {
        assertEquals("--", WidgetText.lines(snap(stepsDay = yesterday), today, false).steps)
    }

    @Test fun stepsFromYesterdayShowDashesInArabicToo() {
        assertEquals("--", WidgetText.lines(snap(stepsDay = yesterday), today, true).steps)
    }

    @Test fun noStepsAtAllShowsDashes() {
        assertEquals("--", WidgetText.lines(snap(steps = null), today, false).steps)
    }

    @Test fun heartFromTodayCarriesRateAndTime() {
        assertEquals("\u2665 72 bpm \u00B7 9:41", WidgetText.lines(snap(), today, false).heart)
        assertEquals("\u2665 72 \u0646\u0628\u0636\u0629/\u062F \u00B7 9:41", WidgetText.lines(snap(), today, true).heart)
    }

    @Test fun heartFromYesterdayShowsDashes() {
        assertEquals("\u2665 --", WidgetText.lines(snap(hrDay = yesterday), today, false).heart)
        assertEquals("\u2665 --", WidgetText.lines(snap(hrDay = yesterday), today, true).heart)
    }

    @Test fun noHeartRateAtAllShowsDashes() {
        assertEquals("\u2665 --", WidgetText.lines(snap(hr = null), today, false).heart)
    }

    @Test fun goalLineInBothLanguages() {
        assertEquals("of 8,000 steps", WidgetText.lines(snap(), today, false).goal)
        assertEquals("\u0645\u0646 8,000 \u062E\u0637\u0648\u0629", WidgetText.lines(snap(), today, true).goal)
    }

    @Test fun nullGoalFallsBackToTheWordOnly() {
        assertEquals("steps", WidgetText.lines(snap(goal = null), today, false).goal)
        assertEquals("\u062E\u0637\u0648\u0629", WidgetText.lines(snap(goal = null), today, true).goal)
    }

    @Test fun connectedAndDisconnectedLinesInBothLanguages() {
        assertEquals("Connected \u00B7 Battery 87%", WidgetText.lines(snap(), today, false).watch)
        assertEquals("Not connected \u00B7 Battery 87%", WidgetText.lines(snap(connected = false), today, false).watch)
        assertEquals("\u0645\u062A\u0635\u0644 \u00B7 \u0627\u0644\u0628\u0637\u0627\u0631\u064A\u0629 87%", WidgetText.lines(snap(), today, true).watch)
        assertEquals("\u063A\u064A\u0631 \u0645\u062A\u0635\u0644 \u00B7 \u0627\u0644\u0628\u0637\u0627\u0631\u064A\u0629 87%", WidgetText.lines(snap(connected = false), today, true).watch)
    }

    @Test fun batteryIsOmittedWhenUnknown() {
        assertEquals("Connected", WidgetText.lines(snap(battery = null), today, false).watch)
        assertEquals("\u0645\u062A\u0635\u0644", WidgetText.lines(snap(battery = null), today, true).watch)
    }

    @Test fun arabicKeepsWesternDigits() {
        val t = WidgetText.lines(snap(steps = 12345, goal = 15000), today, true)
        assertEquals("12,345", t.steps)
        assertEquals("\u0645\u0646 15,000 \u062E\u0637\u0648\u0629", t.goal)
    }

    /** A wall-clock timestamp is already wall clock: it must not be rebased against the uptime clock. */
    @Test fun dayOfAWallClockTimestampIsItsOwnDay() {
        val ms = LocalDateTime.of(2026, 12, 24, 23, 30).atZone(cairo).toInstant().toEpochMilli()
        assertEquals(yesterday, WidgetText.day(ms, cairo))
    }

    @Test fun clockOfAWallClockTimestampIsItsOwnTime() {
        val ms = LocalDateTime.of(2026, 12, 25, 9, 41).atZone(cairo).toInstant().toEpochMilli()
        assertEquals("9:41", WidgetText.clock(ms, cairo))
    }
}
