package com.eyadmkv.watch6r

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config as RoboConfig
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Throwaway harness: the four bar checks, each from a fresh activity in a known state. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RoboConfig(sdk = [34], qualifiers = "w411dp-h891dp-notnight-xxhdpi")
class CheckRenders {
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    private fun shot(a: android.app.Activity, name: String) {
        val w = 1080; val h = 2340
        val d = a.window.decorView
        d.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        d.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        d.draw(Canvas(bmp))
        File(File("build/screenshots").apply { mkdirs() }, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun launch(): android.app.Activity {
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        return a
    }

    @Test fun bar() {
        android.provider.Settings.Global.putFloat(ctx.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        Config.setSecret(ctx, "")
        AppState.update {
            WatchData(
                connected = true, watchName = "oraimo Watch 6R_5947", lastSyncAtMs = AppState.wallNow() - 240_000, hr = 72, hrAtMs = AppState.wallNow() - 3000,
                steps = 6603, stepsAtMs = AppState.now(), distanceM = 4800, calories = 271, battery = 87, goal = 8000,
                manufacturer = "MOYOUNG-V2", firmware = "JLQFNLKV3.5", software = "823-8AW4-1.3.0",
                hourlyToday = HourlyActivity(0, listOf(0, 0, 0, 0, 0, 0, 120, 540, 800, 400, 300, 650, 900, 700, 500, 800, 1100, 600, 193, 0, 0, 0, 0, 0)),
                settings = WatchSettings(timeFormat = "24-hour", units = "metric", language = LanguageInfo("english", listOf("english", "arabic")),
                    deviceVersion = "international", dominantHand = "left", quickView = true, sedentaryReminder = true,
                    dnd = TimeRange(22, 0, 7, 0), moveReminder = MoveReminder(60, 50, 10, 0, 22, 0), alarms = emptyList()),
                lastPushAtMs = AppState.now() - 12_000, lastPushOk = true,
            )
        }
        Config.setLanguage(ctx, Loc.EN); Config.setAccent(ctx, "forest"); Config.setAppearance(ctx, Appearance.LIGHT)
        shot(launch(), "bar-1-today-light")
        Config.setAppearance(ctx, Appearance.DARK)
        shot(launch(), "bar-2-today-dark")
        Config.setAppearance(ctx, Appearance.LIGHT)
        Config.setLanguage(ctx, Loc.AR)
        shot(launch(), "bar-3-today-arabic")
        Config.setLanguage(ctx, Loc.EN)
        val s = launch()
        var t: View? = null
        fun walk(v: View) { if (v.tag == "tab-3") t = v; if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i)) }
        walk(s.window.decorView)
        t!!.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        shot(s, "bar-4-settings-light")
    }
}
