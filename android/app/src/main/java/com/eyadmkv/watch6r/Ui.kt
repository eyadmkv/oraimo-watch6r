package com.eyadmkv.watch6r

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView

object Colors {
    const val BG = 0xFF0E1013.toInt()
    const val CARD = 0xFF181B20.toInt()
    const val FIELD = 0xFF1F232A.toInt()
    const val BUTTON = 0xFF262B33.toInt()
    const val TEXT = 0xFFECEFF4.toInt()
    const val MUTED = 0xFF8B93A1.toInt()
    const val GREEN = 0xFF2ECC71.toInt()
    const val ON_GREEN = 0xFF07210F.toInt()
    const val AMBER = 0xFFF5B83D.toInt()
    const val HEART = 0xFFFF4D6D.toInt()
    const val DANGER = 0xFF5A2530.toInt()
    const val DANGER_TEXT = 0xFFFF6B6B.toInt()
}

/** Small view-building helpers shared by the four screens (plain Views, no XML, no extra dependencies). */
class Ui(val ctx: Context) {
    fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    fun rounded(color: Int, radiusDp: Int = 16) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radiusDp).toFloat()
    }

    fun lp(top: Int = 0, h: Int = LinearLayout.LayoutParams.WRAP_CONTENT, weight: Float = 0f, w: Int = LinearLayout.LayoutParams.MATCH_PARENT) =
        LinearLayout.LayoutParams(if (weight > 0) 0 else w, h, weight).apply { topMargin = dp(top) }

    fun text(s: String, size: Float = 14f, color: Int = Colors.TEXT, bold: Boolean = false) = TextView(ctx).apply {
        text = s; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    fun caps(s: String) = text(s.uppercase(), 11f, Colors.MUTED, true).apply { letterSpacing = 0.08f }

    fun card(vararg views: View, padDp: Int = 16) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(Colors.CARD)
        setPadding(dp(padDp), dp(padDp - 2), dp(padDp), dp(padDp - 2))
        views.forEach { addView(it, lp()) }
    }

    fun row(vararg views: View, gap: Int = 8) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        views.forEachIndexed { i, v ->
            addView(v, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) marginStart = dp(gap) })
        }
    }

    fun pill(label: String, bg: Int = Colors.BUTTON, fg: Int = Colors.TEXT, onClick: () -> Unit) = Button(ctx).apply {
        text = label; isAllCaps = false; setTextColor(fg); textSize = 15f
        background = rounded(bg, 14); stateListAnimator = null
        setPadding(dp(12), dp(12), dp(12), dp(12))
        setOnClickListener { onClick() }
    }

    fun field(hint: String, value: String, type: Int = InputType.TYPE_CLASS_TEXT) = EditText(ctx).apply {
        this.hint = hint; setText(value); inputType = type; setSingleLine(); textSize = 15f
        setTextColor(Colors.TEXT); setHintTextColor(Colors.MUTED)
        background = rounded(Colors.FIELD, 12); setPadding(dp(14), dp(12), dp(14), dp(12))
    }

    /** Label on the left, value on the right, hairline above all but the first. */
    fun kv(k: String, v: String, vColor: Int = Colors.MUTED) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, dp(9), 0, dp(9))
        addView(text(k), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(text(v, 14f, vColor).apply { gravity = Gravity.END })
    }

    fun toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(6), 0, dp(6))
        addView(text(label), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(Switch(ctx).apply { isChecked = checked; setOnCheckedChangeListener { _, b -> onChange(b) } })
    }

    fun spacer(h: Int) = View(ctx).apply { layoutParams = lp(h = dp(h)) }
}

/** Formatting helpers (pure, so they are unit-tested). */
object Fmt {
    fun age(seconds: Long): String = when {
        seconds < 60 -> "${seconds} s ago"
        seconds < 3600 -> "${seconds / 60} min ago"
        else -> "${seconds / 3600} h ago"
    }
    fun km(distanceM: Int?): String = if (distanceM == null) "--" else String.format(java.util.Locale.US, "%.1f km", distanceM / 1000.0)
    fun steps(n: Int?): String = if (n == null) "--" else String.format(java.util.Locale.US, "%,d", n)
    fun hm(h: Int, m: Int) = String.format(java.util.Locale.US, "%02d:%02d", h, m)
    fun host(url: String): String = runCatching { java.net.URI(url).host }.getOrNull() ?: url
}
