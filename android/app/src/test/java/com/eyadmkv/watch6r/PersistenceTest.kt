package com.eyadmkv.watch6r

import android.content.Context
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
 * The three preferences have to survive more than a rebuild: a force stop ends the process, so the
 * value must already be on disk and the next launch must read it from there. This checks the disk
 * half, then launches again with the device in the opposite mode and checks the stored value wins.
 */
@RunWith(RobolectricTestRunner::class)
@RoboConfig(sdk = [34], qualifiers = "w411dp-h891dp-notnight-xxhdpi")
class PersistenceTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    @Test fun settingsAreOnDiskNotOnlyInMemory() {
        Config.setAppearance(ctx, Appearance.DARK)
        Config.setAccent(ctx, "clay")
        Config.setLanguage(ctx, Loc.AR)
        val prefs = ctx.getSharedPreferences("watch6r", Context.MODE_PRIVATE).all
        assertEquals(Appearance.DARK, prefs["appearance"])
        assertEquals("clay", prefs["accent"])
        assertEquals(Loc.AR, prefs["language"])
    }

    @Test fun aFreshLaunchReadsTheStoredAppearance() {
        // Written the way the Settings screen writes it, then launched from nothing.
        Config.setAppearance(ctx, Appearance.DARK)
        Config.setAccent(ctx, "clay")
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue("dark was chosen and the device is light", Colors.dark)
        assertEquals(0xFF0F1112.toInt(), Colors.BG)
        assertEquals(Accents.byKey("clay").dark, Colors.ACCENT)
        a.finish()
        Config.setAppearance(ctx, Appearance.SYSTEM)
    }
}
