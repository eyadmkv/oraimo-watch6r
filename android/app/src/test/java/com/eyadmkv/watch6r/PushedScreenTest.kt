package com.eyadmkv.watch6r

import android.graphics.Bitmap
import android.graphics.Canvas
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config as RoboConfig
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

/**
 * A pushed screen owns the window once it has arrived: nothing is left drawn behind it. The other
 * screenshot test runs with the system animator off, where a screen change is placed instead of
 * animated, so it never took the push path that a phone with animations on takes.
 *
 * The renders land in build/screenshots next to the rest of them.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RoboConfig(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class PushedScreenTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun launch(dark: Boolean): android.app.Activity {
        Config.setAppearance(ctx, if (dark) Appearance.DARK else Appearance.LIGHT)
        Config.setLanguage(ctx, Loc.EN)
        Config.setAccent(ctx, Accents.default.key)
        Settings.Global.putFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        return a
    }

    private fun click(a: android.app.Activity, tag: String) {
        var found: View? = null
        fun walk(v: View) {
            if (v.tag == tag) found = v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(a.window.decorView)
        found!!.performClick()
    }

    /** The screens are the only direct children of the content FrameLayout. */
    private fun screenViews(a: android.app.Activity): List<View> {
        fun findFrame(v: View): android.widget.FrameLayout? {
            if (v is android.widget.FrameLayout && v.childCount == 5) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) findFrame(v.getChildAt(i))?.let { return it }
            return null
        }
        val f = findFrame(a.window.decorView)!!
        return (0 until f.childCount).map { f.getChildAt(it) }
    }

    private fun shot(a: android.app.Activity, name: String): Bitmap {
        val w = 1080; val h = 2340
        val decor = a.window.decorView
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
        )
        decor.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bmp))
        File(File("build/screenshots").apply { mkdirs() }, "$name.png").outputStream().use {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        return bmp
    }

    @Test fun pushingSettingsFromTheTabBarLeavesNothingBehind() {
        val a = launch(dark = true)
        click(a, "tab-3")
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        val screens = screenViews(a)
        assertEquals(View.VISIBLE, screens[3].visibility)
        assertEquals(View.GONE, screens[0].visibility)
        assertEquals(1, screens.count { it.visibility == View.VISIBLE })
        shot(a, "5-settings-pushed-dark")
    }

    @Test fun theMoveItselfStillShowsBothScreens() {
        val a = launch(dark = true)
        click(a, "tab-3")
        // The first frame of the move, before the looper has run it: the incoming screen is placed
        // off to the side and the outgoing one is still drawn, which is the overlap, on purpose.
        // Robolectric runs a view animation to its end as soon as the looper is idled at all, so
        // there is no reliable mid-animation frame to catch here.
        assertEquals(View.VISIBLE, screenViews(a)[0].visibility)
        assertEquals(View.VISIBLE, screenViews(a)[3].visibility)
        shot(a, "5b-settings-push-mid-dark")
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertEquals(View.GONE, screenViews(a)[0].visibility)
    }

    @Test fun lightThemePutsDarkIconsOnALightBarAndDarkThemeTheOtherWayRound() {
        val dark = launch(dark = true)
        assertEquals(Colors.BG, dark.window.navigationBarColor)
        assertEquals(Colors.BG, dark.window.statusBarColor)
        assertFalse(dark.window.isNavigationBarContrastEnforced)
        val darkAppearance = dark.window.insetsController!!.systemBarsAppearance
        assertEquals(0, darkAppearance and android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
        assertEquals(0, darkAppearance and android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS)

        val light = launch(dark = false)
        assertEquals(Colors.BG, light.window.navigationBarColor)
        val lightAppearance = light.window.insetsController!!.systemBarsAppearance
        assertEquals(
            android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
            lightAppearance and android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
        )
        assertEquals(
            android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,
            lightAppearance and android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,
        )
    }

    /** The app's own side of the bars: the root background fills the window, content is inset. */
    @Test fun theRootPaintsTheBarAreasAndInsetsTheContent() {
        val a = launch(dark = true)
        // A targetSdk 35 app gets an edge-to-edge window on Android 15 and up, so the root owns the
        // bars. Robolectric's content parent still fits them, which would pad it instead and leave
        // the strips unpainted: turn that off so this render matches the phone.
        val contentParent = a.findViewById<ViewGroup>(android.R.id.content)
        contentParent.fitsSystemWindows = false
        val root = contentParent.getChildAt(0)
        val d = ctx.resources.displayMetrics.density
        val insets = android.view.WindowInsets.Builder()
            .setInsets(
                android.view.WindowInsets.Type.systemBars(),
                android.graphics.Insets.of(0, (63 * d).toInt(), 0, (48 * d).toInt()),
            )
            .build()
        root.dispatchApplyWindowInsets(insets)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals((63 * d).toInt(), root.paddingTop)
        assertEquals((48 * d).toInt(), root.paddingBottom)
        val bmp = shot(a, "5c-bar-insets-dark")
        // The bar areas are painted with the app's own background, not the platform window colour.
        assertEquals(Colors.BG, bmp.getPixel(5, 10))
        assertEquals(Colors.BG, bmp.getPixel(5, bmp.height - 10))
    }
}
