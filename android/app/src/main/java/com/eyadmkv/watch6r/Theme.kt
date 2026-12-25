package com.eyadmkv.watch6r

import android.content.Context
import android.content.res.Configuration

/** The three appearance choices, as stored in prefs. */
object Appearance {
    const val LIGHT = "light"
    const val DARK = "dark"
    const val SYSTEM = "system"
    val all = listOf(LIGHT, DARK, SYSTEM)
}

object UnitSystem {
    const val METRIC = "metric"
    const val IMPERIAL = "imperial"
}

/**
 * One accent, with the value used on a light surface and the one used on a dark surface.
 * Both are chosen so the accent clears 4.5:1 as text on the card and canvas, and so white (light)
 * or ink (dark) on top of it clears 4.5:1 as a filled button. ThemeTest enforces this.
 */
data class Accent(val key: String, val name: String, val arabic: String, val light: Int, val dark: Int)

object Accents {
    val all = listOf(
        Accent("forest", "Forest", "غابة", 0xFF256548.toInt(), 0xFF86C7A2.toInt()),
        Accent("teal", "Teal", "فيروزي", 0xFF0B5F63.toInt(), 0xFF5FD0CE.toInt()),
        Accent("indigo", "Indigo", "نيلي", 0xFF3B3F9E.toInt(), 0xFFA7B4FF.toInt()),
        Accent("plum", "Plum", "برقوقي", 0xFF6E2A6E.toInt(), 0xFFE0A6E0.toInt()),
        Accent("clay", "Clay", "طيني", 0xFF8C3A1E.toInt(), 0xFFF0A184.toInt()),
        Accent("slate", "Slate", "أردوازي", 0xFF3D4E5F.toInt(), 0xFFAFC0D2.toInt()),
    )
    val default: Accent get() = all[0]
    fun byKey(k: String?): Accent = all.firstOrNull { it.key == k } ?: default
}

/**
 * The active palette. Theme.apply fills it before any view is built; changing appearance, accent or
 * language recreates the activity, so every screen is rebuilt against the new values.
 *
 * Accent touches buttons, tabs and switches only. Steps green, heart red and the sleep ramp are
 * meanings: they must not move when the accent changes, and ThemeTest checks that.
 */
object Colors {
    var dark = true
    var BG = 0xFF0F1112.toInt()
    var CARD = 0xFF16191A.toInt()
    var FIELD = 0xFF1E2223.toInt()
    var TRACK = 0xFF2C2C2E.toInt()
    var PILL = 0xFF3A3E40.toInt()
    var HAIR = 0xFF24282A.toInt()
    var TEXT = 0xFFECEFF4.toInt()
    var TEXT2 = 0xFFC7CCCA.toInt()
    var MUTED = 0xFFA8AEAB.toInt()
    var ACCENT = 0xFF86C7A2.toInt()
    var ON_ACCENT = 0xFF0F1112.toInt()

    /** Steps, connection and battery: a meaning, never the accent, so it does not move with it. */
    var GREEN = 0xFF4CC38A.toInt()
    var ON_GREEN = 0xFF07210F.toInt()
    var HEART = 0xFFFF6F6F.toInt()
    var AMBER = 0xFFF5B83D.toInt()
    var DANGER = 0xFF3A1F22.toInt()
    var DANGER_TEXT = 0xFFFF8A8A.toInt()

    /** Sleep stage ramp, darkest first. A scale, never decoration, and never the accent. */
    var SLEEP_RAMP = listOf(0xFF5B6BFF.toInt(), 0xFF7F8EFF.toInt(), 0xFFB3BCFF.toInt())

    /** Sleep as one colour, for a label or a total. Indigo: a meaning, not the accent. */
    val SLEEP get() = SLEEP_RAMP[0]

    /** Blood oxygen and stress: their own meanings, like heart red, so they never move with the accent. */
    var OXYGEN = 0xFF7FD3EC.toInt()
    var STRESS = 0xFFD6A8F5.toInt()

    /** Secondary surface; his name for the field colour. */
    val BUTTON get() = FIELD

    fun sleepFor(code: Int): Int = SLEEP_RAMP[code.coerceIn(0, SLEEP_RAMP.size - 1)]
}

object Theme {
    fun isDark(ctx: Context): Boolean = when (Config.appearance(ctx)) {
        Appearance.LIGHT -> false
        Appearance.DARK -> true
        else -> (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    fun apply(ctx: Context) {
        val dark = isDark(ctx)
        val a = Accents.byKey(Config.accent(ctx))
        Colors.dark = dark
        if (dark) {
            Colors.BG = 0xFF0F1112.toInt(); Colors.CARD = 0xFF16191A.toInt(); Colors.FIELD = 0xFF1E2223.toInt()
            Colors.TRACK = 0xFF2C2C2E.toInt(); Colors.PILL = 0xFF3A3E40.toInt(); Colors.HAIR = 0xFF24282A.toInt()
            Colors.TEXT = 0xFFECEFF4.toInt(); Colors.TEXT2 = 0xFFC7CCCA.toInt(); Colors.MUTED = 0xFFA8AEAB.toInt()
            Colors.ACCENT = a.dark; Colors.ON_ACCENT = 0xFF0F1112.toInt()
            Colors.GREEN = 0xFF4CC38A.toInt(); Colors.ON_GREEN = 0xFF07210F.toInt()
            Colors.HEART = 0xFFFF6F6F.toInt(); Colors.AMBER = 0xFFF5B83D.toInt()
            Colors.DANGER = 0xFF3A1F22.toInt(); Colors.DANGER_TEXT = 0xFFFF8A8A.toInt()
            Colors.SLEEP_RAMP = listOf(0xFF5B6BFF.toInt(), 0xFF7F8EFF.toInt(), 0xFFB3BCFF.toInt())
            Colors.OXYGEN = 0xFF7FD3EC.toInt(); Colors.STRESS = 0xFFD6A8F5.toInt()
        } else {
            Colors.BG = 0xFFF2F2F4.toInt(); Colors.CARD = 0xFFFFFFFF.toInt(); Colors.FIELD = 0xFFEFF0F2.toInt()
            Colors.TRACK = 0xFFE6E6E8.toInt(); Colors.PILL = 0xFFFFFFFF.toInt(); Colors.HAIR = 0xFFE8E9EB.toInt()
            Colors.TEXT = 0xFF111315.toInt(); Colors.TEXT2 = 0xFF3C4147.toInt(); Colors.MUTED = 0xFF63686D.toInt()
            Colors.ACCENT = a.light; Colors.ON_ACCENT = 0xFFFFFFFF.toInt()
            Colors.GREEN = 0xFF256548.toInt(); Colors.ON_GREEN = 0xFFFFFFFF.toInt()
            Colors.HEART = 0xFFC4291C.toInt(); Colors.AMBER = 0xFF855800.toInt()
            Colors.DANGER = 0xFFFBEAE8.toInt(); Colors.DANGER_TEXT = 0xFFB3261E.toInt()
            Colors.SLEEP_RAMP = listOf(0xFF3343B4.toInt(), 0xFF5A69E0.toInt(), 0xFF7C8AE8.toInt())
            Colors.OXYGEN = 0xFF0B6280.toInt(); Colors.STRESS = 0xFF7A3E9D.toInt()
        }
        Loc.apply(ctx)
    }

    /** WCAG relative luminance, used by the contrast test and to pick a readable ink for a swatch. */
    fun luminance(color: Int): Double {
        fun ch(c: Int): Double {
            val v = (c and 0xFF) / 255.0
            return if (v <= 0.03928) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * ch(color shr 16) + 0.7152 * ch(color shr 8) + 0.0722 * ch(color)
    }

    fun contrast(a: Int, b: Int): Double {
        val la = luminance(a); val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }
}
