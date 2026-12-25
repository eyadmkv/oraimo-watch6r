package com.eyadmkv.watch6r

import android.content.Context
import android.provider.Settings
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config as RoboConfig
import java.time.Duration

/**
 * Screen changes animate, except where an animation would be wrong: the first screen is placed, not
 * animated, and "remove animations" in the accessibility settings turns the moves off entirely.
 */
@RunWith(RobolectricTestRunner::class)
@RoboConfig(sdk = [34], qualifiers = "w411dp-h891dp-notnight-xxhdpi")
class TransitionsTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private fun animScale(v: Float) = Settings.Global.putFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, v)

    @After fun resetScale() { animScale(1f) }

    private fun launch(): android.app.Activity {
        Config.setAppearance(ctx, Appearance.LIGHT)
        Config.setLanguage(ctx, Loc.EN)
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        return a
    }

    private fun visible(a: android.app.Activity): List<View> {
        val out = ArrayList<View>()
        fun walk(v: View) {
            if (v.visibility == View.VISIBLE) out += v
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(a.window.decorView)
        return out
    }

    private fun click(a: android.app.Activity, tag: String) {
        var found: View? = null
        fun walk(v: View) { if (v.tag == tag) found = v; if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i)) }
        walk(a.window.decorView)
        found!!.performClick()
    }

    /** The screens are the only direct children of the content FrameLayout. */
    private fun screenViews(a: android.app.Activity): List<View> {
        val root = a.window.decorView as android.view.ViewGroup
        fun findFrame(v: View): android.widget.FrameLayout? {
            if (v is android.widget.FrameLayout && v.childCount == 5) return v
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) findFrame(v.getChildAt(i))?.let { return it }
            return null
        }
        val f = findFrame(root)!!
        return (0 until f.childCount).map { f.getChildAt(it) }
    }

    @Test fun firstScreenIsPlacedNotAnimated() {
        animScale(1f)
        val a = launch()
        val screens = screenViews(a)
        assertEquals(1, screens.count { it.visibility == View.VISIBLE })
        assertEquals(1f, screens[0].alpha, 0.001f)
        assertEquals(0f, screens[0].translationX, 0.001f)
    }

    @Test fun aTabSwitchKeepsTheOutgoingScreenAliveWhileItFades() {
        animScale(1f)
        val a = launch()
        click(a, "tab-1")
        // Both are on screen for the length of the move; nothing is torn down at the tap.
        val screens = screenViews(a)
        assertEquals(2, screens.count { it.visibility == View.VISIBLE })
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertEquals(1, screenViews(a).count { it.visibility == View.VISIBLE })
        assertEquals(1f, screenViews(a)[1].alpha, 0.001f)
    }

    @Test fun aPushedScreenSlidesOverADimmedScreenBehind() {
        animScale(1f)
        val a = launch()
        click(a, "tab-2")
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        // The Buttons screen is pushed from Watch.
        click(a, "open-buttons")
        // During the move both are on screen: the incoming one slides over the outgoing one.
        assertEquals(View.VISIBLE, screenViews(a)[4].visibility)
        assertEquals(View.VISIBLE, screenViews(a)[2].visibility)
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        val screens = screenViews(a)
        val pushed = screens[4]
        val behind = screens[2]
        assertEquals(View.VISIBLE, pushed.visibility)
        assertEquals(0f, pushed.translationX, 0.001f)
        // The screen underneath is there for the length of the move and no longer. It used to stay
        // visible at 0.9 alpha and 0.96 scale, which showed through the pushed screen on a phone.
        assertEquals(View.GONE, behind.visibility)
        assertEquals(1f, behind.alpha, 0.001f)
        assertEquals(1f, behind.scaleX, 0.001f)
        assertEquals(1, screenViews(a).count { it.visibility == View.VISIBLE })
    }

    @Test fun removeAnimationsTurnsTheMovesOff() {
        animScale(0f)
        val a = launch()
        click(a, "tab-1")
        // No overlap, no translation, no fade left in flight.
        assertEquals(1, screenViews(a).count { it.visibility == View.VISIBLE })
        assertEquals(1f, screenViews(a)[1].alpha, 0.001f)
        assertEquals(0f, screenViews(a)[1].translationX, 0.001f)
    }
}
