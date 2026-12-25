package com.eyadmkv.watch6r

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config as RoboConfig

/**
 * The heart rate card says one thing at a time. With nothing measured there is no number, and the
 * card does not also claim a reading somewhere else.
 */
@RunWith(RobolectricTestRunner::class)
@RoboConfig(sdk = [34], qualifiers = "w411dp-h891dp-notnight-xxhdpi")
class TodayStatesTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    private fun data(hr: Int?) = WatchData(
        connected = true, watchName = "oraimo Watch 6R_5947", lastSyncAtMs = AppState.wallNow() - 240_000,
        hr = hr, hrAtMs = AppState.wallNow() - 3000, steps = 6603, stepsAtMs = AppState.now(), distanceM = 4800,
        calories = 271, battery = 87, goal = 8000, manufacturer = "MOYOUNG-V2", firmware = "JLQFNLKV3.5",
        software = "823-8AW4-1.3.0", hourlyToday = HourlyActivity(0, List(24) { 300 }),
        lastPushAtMs = AppState.now() - 12_000, lastPushOk = true,
    )

    private fun texts(v: View, out: MutableList<String>) {
        if (v is TextView && v.visibility == View.VISIBLE) out += v.text.toString()
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
    }

    private fun shown(hr: Int?, lang: String): List<String> {
        Config.setAppearance(ctx, Appearance.LIGHT); Config.setLanguage(ctx, lang)
        AppState.update { data(hr) }
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val out = ArrayList<String>()
        texts(a.window.decorView, out)
        return out
    }

    @Test fun withNoReadingTheCardShowsNoNumberAndSaysSoOnce() {
        val t = shown(null, Loc.EN)
        assertTrue("no bpm number when nothing was measured", t.none { it.contains("bpm") })
        assertTrue("the empty state is stated", t.any { it.contains("No reading yet") })
        assertTrue("and the chart does not repeat it", t.none { it == "no data yet" })
    }

    @Test fun aReadingWithoutHistoryShowsTheNumberAndOneLine() {
        val t = shown(72, Loc.EN)
        assertTrue(t.any { it.contains("72 bpm") })
        assertTrue(t.none { it == "no data yet" })
        assertEquals(1, t.count { it.contains("Collecting readings") })
    }

    @Test fun theEmptyStateIsArabicInArabic() {
        val t = shown(null, Loc.AR)
        assertTrue("no English left in the Arabic empty state", t.none { it.contains("No reading yet") || it == "no data yet" })
        assertTrue(t.any { it.contains("لا قراءة بعد") })
    }
}
