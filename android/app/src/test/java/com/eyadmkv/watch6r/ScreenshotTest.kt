package com.eyadmkv.watch6r

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config as RoboConfig
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/**
 * Renders the four screens with sample data into PNGs (build/screenshots). Not an assertion test: CI uploads
 * the images so a design change can be reviewed without a phone. Sample numbers only, nothing from a real watch.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RoboConfig(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ScreenshotTest {
    private fun seed(db: HistoryDb) {
        val now = System.currentTimeMillis() / 1000
        val rnd = java.util.Random(7)
        var bpm = 70
        for (i in 0 until 12 * 60) { bpm = (bpm + rnd.nextInt(5) - 2).coerceIn(58, 96); db.addHeartRate(now - 3600L * 12 + i * 60L, bpm) }
        val today = LocalDate.now(ZoneId.systemDefault())
        val steps = listOf(8120, 9400, 5200, 10150, 7300, 8800)
        steps.forEachIndexed { i, s -> db.putDay(today.minusDays((6 - i).toLong()), s, s * 7 / 10, s / 24, now) }
        for (i in 0..12) db.addBattery(now - (12 - i) * 86_400L / 3, 100 - i * 3)
        db.putSleep(today, listOf(SleepStage(1, "light", 23, 10), SleepStage(2, "restful", 0, 30), SleepStage(3, "rem", 2, 5), SleepStage(1, "light", 3, 20), SleepStage(0, "sober", 6, 40)))
        db.putWorkouts(listOf(Workout(1764000000, 1764003600, 3500, 1, 1, "run", 4200, 3100, 210)))
        // Step 7: a few readings, so the cards that only appear when the band answers appear here.
        val morning = today.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() + 8 * 3_600_000
        db.putSpo2(listOf(Spo2Reading(97, morning), Spo2Reading(95, morning + 2 * 3_600_000), Spo2Reading(98, morning + 4 * 3_600_000)))
        db.putStress(listOf(StressReading(41, morning + 3_600_000), StressReading(57, morning + 5 * 3_600_000)))
    }

    private fun shot(activity: android.app.Activity, name: String) {
        val w = 1080; val h = 2340
        val decor = activity.window.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bmp))
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Scrolls a screen before drawing, so a restore can be compared against a known offset. */
    private fun shotScrolled(activity: android.app.Activity, name: String, y: Int) {
        val w = 1080; val h = 2340
        val decor = activity.window.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, w, h)
        var sv: android.widget.ScrollView? = null
        fun find(v: View) { if (v is android.widget.ScrollView && v.height > 0) sv = v; if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i)) }
        find(decor)
        if (y >= 0) sv?.scrollTo(0, y)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bmp))
        File(File("build/screenshots").apply { mkdirs() }, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SHOT $name scrollY=" + (sv?.scrollY ?: -1))
    }

    /** Last match wins: the tab bar is added after the screens, whose own titles share the same words. */
    private fun findText(v: View, text: String): TextView? {
        var found: TextView? = null
        if (v is TextView && v.text.toString().endsWith(text) && v.isClickable) found = v
        if (v is ViewGroup) for (i in 0 until v.childCount) findText(v.getChildAt(i), text)?.let { found = it }
        return found
    }

    /** The visible screen's ScrollView: every tab has one, and the hidden ones cannot be scrolled. */
    private fun findScroll(v: View): android.widget.ScrollView? {
        if (v.visibility != View.VISIBLE) return null
        if (v is android.widget.ScrollView) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findScroll(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun findByTag(v: View, tag: String): View? {
        if (v.tag == tag) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findByTag(v.getChildAt(i), tag)?.let { return it }
        return null
    }

    @Test fun screens() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val db = HistoryDb(ctx); seed(db)
        Config.setSecret(ctx, "")
        AppState.update {
            WatchData(
                connected = true, watchName = "oraimo Watch 6R_5947", lastSyncAtMs = AppState.wallNow() - 240_000, hr = 72, hrAtMs = AppState.wallNow() - 3000,
                steps = 6603, stepsAtMs = AppState.now(), distanceM = 4800, calories = 271, battery = 87, goal = 8000,
                manufacturer = "MOYOUNG-V2", firmware = "JLQFNLKV3.5", software = "823-8AW4-1.3.0",
                hourlyToday = HourlyActivity(0, listOf(0, 0, 0, 0, 0, 0, 120, 540, 800, 400, 300, 650, 900, 700, 500, 800, 1100, 600, 193, 0, 0, 0, 0, 0)),
                settings = WatchSettings(timeFormat = "24-hour", units = "metric", language = LanguageInfo("arabic", listOf("english", "arabic")),
                    deviceVersion = "international", dominantHand = "left", quickView = true, sedentaryReminder = true,
                    dnd = TimeRange(22, 0, 7, 0), moveReminder = MoveReminder(60, 50, 10, 0, 22, 0), alarms = emptyList()),
                lastPushAtMs = AppState.now() - 12_000, lastPushOk = true,
            )
        }
        // Diagnostics: two reads the band answers and two it has never answered, as they would read
        // on a phone that has been syncing for a few days.
        val today = LocalDate.now(ZoneId.systemDefault())
        Config.noteAsk(ctx, VitalRead.SPO2, today.minusDays(2), 3)
        Config.noteAsk(ctx, VitalRead.STRESS, today.minusDays(1), 2)
        Config.noteAsk(ctx, VitalRead.SLEEP, today, 0)
        repeat(3) { Config.noteAsk(ctx, VitalRead.SLEEP, today.minusDays((3 - it).toLong()), 0) }
        Config.noteAsk(ctx, VitalRead.WORKOUTS, today, 0)
        Status.set("connected")
        // Renders are still frames: with the system animator off, every screen is placed at once
        // instead of being caught mid-slide.
        android.provider.Settings.Global.putFloat(ctx.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        com.eyadmkv.watch6r.Config.setPublishEnabled(ctx, true)
        Config.setAppearance(ctx, Appearance.LIGHT)
        Config.setLanguage(ctx, Loc.EN)
        Config.setAccent(ctx, Accents.default.key)
        // One control with its own double-press action, so the Buttons render shows the second line.
        Config.setDoubleMapping(ctx, Protocol.WatchEvent.NEXT_TRACK, Mapping(PhoneAction.RING))
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val a = c.get()
        for ((i, t) in listOf("Today", "History", "Watch").withIndex()) {
            findByTag(a.window.decorView, "tab-$i")!!.performClick()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            shot(a, "${i + 1}-${t.lowercase()}-light")
            // Today runs past one screen once the band answers any of step 7's four reads: a second
            // frame scrolled to the bottom shows the cards that appear only with real data.
            if (t == "Today") {
                val scroll = findScroll(a.window.decorView)!!
                scroll.scrollTo(0, scroll.getChildAt(0).height)
                shadowOf(android.os.Looper.getMainLooper()).idle()
                shot(a, "1b-today-light-bottom")
                scroll.scrollTo(0, 0)
                shadowOf(android.os.Looper.getMainLooper()).idle()
            }
        }
        // A manual reading has three visible states: running, answered, and the window passing with
        // no answer. The Watch tab is the only place any of them can start.
        val beforeReading = AppState.data.value
        AppState.data.value = beforeReading.copy(measuring = VitalRead.SPO2, measureStartedAtMs = AppState.wallNow() - 12_000)
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        shot(a, "3b-watch-measuring-light")
        AppState.data.value = beforeReading.copy(
            measureValues = mapOf(VitalRead.SPO2 to 97),
            measureValueAtMs = mapOf(VitalRead.SPO2 to AppState.wallNow() - 60_000),
        )
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        shot(a, "3c-watch-result-light")
        AppState.data.value = beforeReading.copy(measureFailed = VitalRead.STRESS)
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        shot(a, "3d-watch-no-answer-light")
        AppState.data.value = beforeReading
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))

        // The bottom of the Watch screen, scrolled fully: the check is whether the last card
        // clears the tab bar or runs under it.
        findScroll(a.window.decorView)?.let { sc ->
            // The cards are rebuilt on a state change, so force a layout pass before scrolling:
            // otherwise scrollTo clamps against the previous child height and the shot lies.
            val decor = a.window.decorView
            decor.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY),
            )
            decor.layout(0, 0, 1080, 2340)
            sc.scrollTo(0, sc.getChildAt(0).height)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            shot(a, "3e-watch-end")
            sc.scrollTo(0, 0)
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }

        // The gear is the fourth tab now, not a pill in the Today header.
        findByTag(a.window.decorView, "tab-3")!!.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        shot(a, "4-settings-light")
        // The Diagnostics card sits at the bottom of Settings: it is where a read the band never
        // answers is named, so the render set has to show it.
        findScroll(a.window.decorView)?.let { s ->
            s.scrollTo(0, s.getChildAt(0).height)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            shot(a, "4b-settings-light-bottom")
            shot(a, "4c-settings-end")
            s.scrollTo(0, 0)
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }
        findByTag(a.window.decorView, "back")?.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        findByTag(a.window.decorView, "tab-2")!!.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        findByTag(a.window.decorView, "open-buttons")!!.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        shot(a, "5-buttons-light")

        // Dark appearance and a second accent, then Arabic: the same screens, rebuilt.
        Config.setAppearance(ctx, Appearance.DARK)
        Config.setAccent(ctx, "teal")
        val d = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        shot(d, "6-today-dark-teal")
        findByTag(d.window.decorView, "tab-3")!!.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        shot(d, "7-settings-dark-teal")

        Config.setAppearance(ctx, Appearance.LIGHT)
        Config.setLanguage(ctx, Loc.AR)
        val r = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        shot(r, "8-today-ar")
        findScroll(r.window.decorView)?.let { s ->
            s.scrollTo(0, s.getChildAt(0).height)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            shot(r, "8b-today-ar-bottom")
            s.scrollTo(0, 0)
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }
        // The Watch tab carries the days-left line, where an Arabic day count shows
        // both its plural and its digit order.
        findByTag(r.window.decorView, "tab-2")!!.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        shot(r, "9-watch-ar")
        findByTag(r.window.decorView, "tab-0")!!.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        findByTag(r.window.decorView, "tab-3")!!.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        shot(r, "10-settings-ar")
        findByTag(r.window.decorView, "back")?.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        findByTag(r.window.decorView, "tab-2")!!.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        findByTag(r.window.decorView, "open-buttons")!!.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        shot(r, "11-buttons-ar")
        findByTag(r.window.decorView, "back")?.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        findByTag(r.window.decorView, "tab-1")!!.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        shot(r, "12-history-ar")

        // The same two screens at 1.5x text, in Arabic: the scale the header and the cards must survive.
        val res = r.resources
        val cfg = android.content.res.Configuration(res.configuration)
        cfg.fontScale = 1.5f
        res.updateConfiguration(cfg, res.displayMetrics)
        val big = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        shot(big, "13-today-ar-150")
        findByTag(big.window.decorView, "tab-3")!!.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        shot(big, "14-settings-ar-150")
        findByTag(big.window.decorView, "back")!!.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        findByTag(big.window.decorView, "tab-2")!!.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        findByTag(big.window.decorView, "open-buttons")!!.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        shot(big, "15-buttons-ar-150")
        // The same screen in English at the same scale, so the two columns can be compared directly.
        Config.setLanguage(ctx, Loc.EN)
        val bigEn = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        findByTag(bigEn.window.decorView, "tab-2")!!.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        findByTag(bigEn.window.decorView, "open-buttons")!!.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        shot(bigEn, "16-buttons-en-150")
        Config.setLanguage(ctx, Loc.AR)
        cfg.fontScale = 1.0f
        res.updateConfiguration(cfg, res.displayMetrics)
        // Dark, English, Forest: the plain case he asked to see, on all five screens.
        Config.setLanguage(ctx, Loc.EN)


        // The disagreement cases: the stored choice has to beat the phone's own mode, which is the one
        // thing a quick check on a phone that matches the setting cannot catch.
        org.robolectric.RuntimeEnvironment.setQualifiers("+night")
        Config.setAppearance(ctx, Appearance.LIGHT)
        val lightOnDark = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        shot(lightOnDark, "23-light-on-dark-phone")
        org.robolectric.RuntimeEnvironment.setQualifiers("+notnight")
        Config.setAppearance(ctx, Appearance.DARK)
        val darkOnLight = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        shot(darkOnLight, "24-dark-on-light-phone")

        // Two accents on the same screen: buttons, the tab and the switch move, the steps green does not.
        Config.setAppearance(ctx, Appearance.LIGHT)
        Config.setAccent(ctx, "forest")
        val forest = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        shot(forest, "25-accent-forest")
        Config.setAccent(ctx, "clay")
        val clay = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        shot(clay, "26-accent-clay")

        // The language switch, end to end through the real save path: Settings open and scrolled,
        // pick Arabic, and the screen must come back in Arabic at the same offset it was left at.
        Config.setAccent(ctx, "forest")
        Config.setLanguage(ctx, Loc.EN)
        val ctl = Robolectric.buildActivity(MainActivity::class.java).setup()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val before = ctl.get()
        findByTag(before.window.decorView, "tab-3")?.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        shotScrolled(before, "27-settings-en-before-language", 240)
        val picked = findText(before.window.decorView, "\u0627\u0644\u0639\u0631\u0628\u064a\u0629")
        println("LANG CLICK " + (picked != null))
        picked?.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val after = ctl.get()
        shotScrolled(after, "28-settings-ar-after-language", -1)
        Config.setLanguage(ctx, Loc.EN)

        Config.setAppearance(ctx, Appearance.DARK)
        Config.setAccent(ctx, "forest")
        cfg.fontScale = 1.0f
        res.updateConfiguration(cfg, res.displayMetrics)
        val dk = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        shot(dk, "17-dark-today")
        findByTag(dk.window.decorView, "tab-1")!!.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        shot(dk, "18-dark-history")
        findByTag(dk.window.decorView, "tab-2")!!.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        shot(dk, "19-dark-watch")
        findByTag(dk.window.decorView, "open-buttons")!!.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        shot(dk, "20-dark-buttons")
        findByTag(dk.window.decorView, "back")!!.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        findByTag(dk.window.decorView, "tab-0")!!.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        findByTag(dk.window.decorView, "tab-3")!!.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        shot(dk, "21-dark-settings")
        // Arabic in dark, the same build.
        Config.setLanguage(ctx, Loc.AR)
        val dkAr = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        shot(dkAr, "22-dark-arabic-today")
        Config.setLanguage(ctx, Loc.EN)
        Config.setAppearance(ctx, Appearance.LIGHT)
    }
}
