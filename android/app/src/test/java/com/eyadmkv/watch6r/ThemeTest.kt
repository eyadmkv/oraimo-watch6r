package com.eyadmkv.watch6r

import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config as RoboConfig

/**
 * The palette rules, checked as numbers rather than trusted as intentions: every accent clears 4.5:1
 * as text on the card and canvas and 4.5:1 as a fill under its own label, the accents are far enough
 * apart to read as different choices, and the sleep ramp stays visible without borrowing the accent.
 */
@RunWith(RobolectricTestRunner::class)
@RoboConfig(sdk = [34])
class ThemeTest {
    private val white = 0xFFFFFFFF.toInt()
    private val lightCanvas = 0xFFF2F2F4.toInt()
    private val darkCard = 0xFF16191A.toInt()
    private val darkCanvas = 0xFF0F1112.toInt()

    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @After fun reset() {
        Config.setAppearance(ctx, Appearance.SYSTEM)
        Config.setAccent(ctx, Accents.default.key)
        Config.setLanguage(ctx, Loc.EN)
    }

    @Test fun everyAccentIsReadableAsText() {
        for (a in Accents.all) {
            assertTrue("${a.key} light on card: ${Theme.contrast(a.light, white)}", Theme.contrast(a.light, white) >= 4.5)
            assertTrue("${a.key} light on canvas: ${Theme.contrast(a.light, lightCanvas)}", Theme.contrast(a.light, lightCanvas) >= 4.5)
            assertTrue("${a.key} dark on card: ${Theme.contrast(a.dark, darkCard)}", Theme.contrast(a.dark, darkCard) >= 4.5)
            assertTrue("${a.key} dark on canvas: ${Theme.contrast(a.dark, darkCanvas)}", Theme.contrast(a.dark, darkCanvas) >= 4.5)
        }
    }

    @Test fun everyAccentIsReadableUnderItsOwnLabel() {
        for (a in Accents.all) {
            assertTrue("${a.key} white on light fill", Theme.contrast(white, a.light) >= 4.5)
            assertTrue("${a.key} ink on dark fill", Theme.contrast(darkCanvas, a.dark) >= 4.5)
        }
    }

    @Test fun accentsAreFarEnoughApartToTellApart() {
        fun rgb(c: Int) = intArrayOf((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF)
        fun dist(a: Int, b: Int): Double {
            val x = rgb(a); val y = rgb(b)
            return Math.sqrt(((x[0] - y[0]) * (x[0] - y[0]) + (x[1] - y[1]) * (x[1] - y[1]) + (x[2] - y[2]) * (x[2] - y[2])).toDouble())
        }
        for (i in Accents.all.indices) for (j in i + 1 until Accents.all.size) {
            val a = Accents.all[i]; val b = Accents.all[j]
            assertTrue("${a.key}/${b.key} light ${dist(a.light, b.light)}", dist(a.light, b.light) > 30)
            assertTrue("${a.key}/${b.key} dark ${dist(a.dark, b.dark)}", dist(a.dark, b.dark) > 30)
        }
    }

    @Test fun sixAccentsNoMore() {
        assertEquals(6, Accents.all.size)
        assertEquals(6, Accents.all.map { it.key }.toSet().size)
    }

    @Test fun textRolesAreReadableInBothAppearances() {
        Config.setAppearance(ctx, Appearance.LIGHT); Theme.apply(ctx)
        for (c in listOf(Colors.TEXT, Colors.TEXT2, Colors.MUTED, Colors.HEART, Colors.AMBER, Colors.ACCENT, Colors.OXYGEN, Colors.STRESS)) {
            assertTrue("light ${Integer.toHexString(c)} on card", Theme.contrast(c, Colors.CARD) >= 4.5)
            assertTrue("light ${Integer.toHexString(c)} on canvas", Theme.contrast(c, Colors.BG) >= 4.5)
        }
        assertTrue("danger label on danger fill", Theme.contrast(Colors.DANGER_TEXT, Colors.DANGER) >= 4.5)

        Config.setAppearance(ctx, Appearance.DARK); Theme.apply(ctx)
        for (c in listOf(Colors.TEXT, Colors.TEXT2, Colors.MUTED, Colors.HEART, Colors.AMBER, Colors.ACCENT, Colors.OXYGEN, Colors.STRESS)) {
            assertTrue("dark ${Integer.toHexString(c)} on card", Theme.contrast(c, Colors.CARD) >= 4.5)
            assertTrue("dark ${Integer.toHexString(c)} on canvas", Theme.contrast(c, Colors.BG) >= 4.5)
        }
        assertTrue("danger label on danger fill", Theme.contrast(Colors.DANGER_TEXT, Colors.DANGER) >= 4.5)
    }

    @Test fun sleepRampStaysVisibleInBothAppearances() {
        Config.setAppearance(ctx, Appearance.LIGHT); Theme.apply(ctx)
        for (c in Colors.SLEEP_RAMP) assertTrue("light sleep ${Integer.toHexString(c)}", Theme.contrast(c, Colors.CARD) >= 3.0)
        Config.setAppearance(ctx, Appearance.DARK); Theme.apply(ctx)
        for (c in Colors.SLEEP_RAMP) assertTrue("dark sleep ${Integer.toHexString(c)}", Theme.contrast(c, Colors.CARD) >= 3.0)
    }

    @Test fun theAccentNeverBecomesTheHeartOrTheWarning() {
        Config.setAppearance(ctx, Appearance.LIGHT); Theme.apply(ctx)
        for (a in Accents.all) {
            Config.setAccent(ctx, a.key); Theme.apply(ctx)
            assertTrue("heart stays red for ${a.key}", Theme.contrast(Colors.HEART, 0xFFC4291C.toInt()) < 1.01)
            assertTrue("amber stays amber for ${a.key}", Theme.contrast(Colors.AMBER, 0xFF855800.toInt()) < 1.01)
            assertTrue("sleep stays indigo for ${a.key}", Colors.SLEEP_RAMP == listOf(0xFF3343B4.toInt(), 0xFF5A69E0.toInt(), 0xFF7C8AE8.toInt()))
        }
    }
}
