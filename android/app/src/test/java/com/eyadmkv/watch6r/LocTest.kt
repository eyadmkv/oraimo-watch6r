package com.eyadmkv.watch6r

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The language switch: English falls through, Arabic has an entry, and numbers stay Western. */
class LocTest {
    @After fun reset() { Loc.lang = Loc.EN }

    @Test fun englishIsTheKeyItself() {
        Loc.lang = Loc.EN
        assertEquals("Settings", Loc.t("Settings"))
        assertEquals("Last hour   min %d · avg %d · max %d".format(58, 71, 96), Loc.t("Last hour   min %d · avg %d · max %d", 58, 71, 96))
    }

    @Test fun arabicCoversTheScreenChrome() {
        Loc.lang = Loc.AR
        val keys = listOf(
            "Today", "History", "Watch", "Settings", "Heart rate", "Steps", "Distance", "Calories",
            "Start", "Stop", "Publish now", "Appearance", "Light", "Dark", "System", "Accent",
            "Language", "Units", "Metric", "Imperial", "Publishing", "Battery optimisation",
            "Diagnostics", "About", "Sleep", "Battery", "Device", "Watch settings", "Alerts", "Tools",
            "Connected", "stopped", "no data from the watch", "Copy output", "Clear history",
            "Not publishing", "Add a secret to publish", "Secret (the same one the bridge uses)",
            "Synced %s", "Not synced yet", "just now", "yesterday %s", "Resting %d · last 24 h",
            "Collecting readings", "No sleep recorded", "Steps by bucket today", "Workouts",
            "Move reminder",
        )
        for (k in keys) {
            val v = Loc.t(k)
            assertTrue("missing Arabic for: $k", v.isNotBlank())
            assertNotEquals("still English: $k", k, v)
        }
    }

    @Test fun arabicKeepsWesternDigits() {
        Loc.lang = Loc.AR
        val s = Loc.t("battery %d%%", 87)
        assertTrue(s, s.contains("87"))
        assertTrue(Fmt.steps(6603).contains("6,603"))
        assertTrue(Fmt.age(12).contains("12"))
        assertTrue(Fmt.distance(4800, false).contains("4.8"))
    }

    @Test fun distanceFollowsTheUnitSetting() {
        assertEquals("4.8 km", Fmt.distance(4800, false))
        assertEquals("3.0 mi", Fmt.distance(4800, true))
        assertEquals("--", Fmt.distance(null, true))
    }

    @Test fun anUnknownStringStillShows() {
        Loc.lang = Loc.AR
        assertEquals("something nobody translated", Loc.t("something nobody translated"))
    }
}
