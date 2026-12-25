package com.eyadmkv.watch6r

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Small view-building helpers shared by every screen (plain Views, no XML, no extra dependencies). */
class Ui(val ctx: Context) {
    fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()
    fun dpF(v: Float) = v * ctx.resources.displayMetrics.density

    /** 1.0 to 1.5: controls grow with the text instead of clipping it. */
    fun fontScale(): Float = ctx.resources.configuration.fontScale.coerceIn(1f, 1.5f)

    /** 40 dp at 1x, 56 dp at 1.5x: a fixed-height control clips its own label at large text. */
    fun controlHeightDp(): Float = 40f + 32f * (fontScale() - 1f)

    private val arRegular: Typeface by lazy { runCatching { Typeface.createFromAsset(ctx.assets, "almarai_regular.ttf") }.getOrDefault(Typeface.DEFAULT) }
    private val arBold: Typeface by lazy { runCatching { Typeface.createFromAsset(ctx.assets, "almarai_bold.ttf") }.getOrDefault(Typeface.DEFAULT_BOLD) }

    fun face(bold: Boolean = false): Typeface = when {
        Loc.rtl && bold -> arBold
        Loc.rtl -> arRegular
        bold -> Typeface.DEFAULT_BOLD
        else -> Typeface.DEFAULT
    }

    fun rounded(color: Int, radiusDp: Int = 16) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radiusDp).toFloat()
    }

    fun roundedPx(color: Int, radiusPx: Float) = GradientDrawable().apply {
        setColor(color); cornerRadius = radiusPx
    }

    fun lp(top: Int = 0, h: Int = LinearLayout.LayoutParams.WRAP_CONTENT, weight: Float = 0f, w: Int = LinearLayout.LayoutParams.MATCH_PARENT) =
        LinearLayout.LayoutParams(if (weight > 0) 0 else w, h, weight).apply { topMargin = dp(top) }

    fun text(s: String, size: Float = 14f, color: Int = Colors.TEXT, bold: Boolean = false) = TextView(ctx).apply {
        text = s; textSize = size; setTextColor(color); typeface = face(bold)
    }

    fun caps(s: String) = text(if (Loc.rtl) s else s.uppercase(), 11f, Colors.MUTED, true).apply { if (!Loc.rtl) letterSpacing = 0.08f }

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

    /** Primary action: the accent is the fill, ON_ACCENT is the label. */
    fun pill(label: String, bg: Int = Colors.ACCENT, fg: Int = Colors.ON_ACCENT, onClick: () -> Unit) = Button(ctx).apply {
        text = label; isAllCaps = false; setTextColor(fg); textSize = 15f; typeface = face(true)
        background = rounded(bg, 14); stateListAnimator = null
        setPadding(dp(12), dp(12), dp(12), dp(12))
        setOnClickListener { onClick() }
    }

    /** Secondary action: a quiet surface, not the accent. */
    fun ghost(label: String, onClick: () -> Unit) = Button(ctx).apply {
        text = label; isAllCaps = false; setTextColor(Colors.TEXT); textSize = 15f; typeface = face(true)
        background = rounded(Colors.FIELD, 14); stateListAnimator = null
        setPadding(dp(12), dp(12), dp(12), dp(12))
        setOnClickListener { onClick() }
    }

    fun field(hint: String, value: String, type: Int = InputType.TYPE_CLASS_TEXT) = EditText(ctx).apply {
        this.hint = hint; setText(value); inputType = type; setSingleLine(); textSize = 15f; typeface = face()
        setTextColor(Colors.TEXT); setHintTextColor(Colors.MUTED)
        background = rounded(Colors.FIELD, 12); setPadding(dp(14), dp(12), dp(14), dp(12))
    }

    /** Label on the left, value on the right, hairline above all but the first. */
    /**
     * Two columns: the label takes what is left, the value keeps its own width, and both ellipsize.
     * The gap is a start padding on the value, so in Arabic the columns cannot run together.
     */
    fun kv(k: String, v: String, vColor: Int = Colors.TEXT2) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, dp(9), 0, dp(9))
        addView(text(k).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(text(v, 14f, vColor, true).apply {
            gravity = Gravity.END
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPaddingRelative(dp(12), 0, 0, 0)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    fun toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(6), 0, dp(6))
        addView(text(label), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(Switch(ctx).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, b -> onChange(b) }
        })
    }

    fun hairline() = View(ctx).apply { layoutParams = lp(h = dp(1)); setBackgroundColor(Colors.HAIR) }

    fun spacer(h: Int) = View(ctx).apply { layoutParams = lp(h = dp(h)) }

    /**
     * Segmented control: a track with a selected pill inside. The pill is inset 3 dp so its corner
     * stays concentric with the track's, and the whole control grows with the text size.
     */
    fun segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit): LinearLayout {
        val hPx = dpF(controlHeightDp())
        val inner = hPx - dpF(6f)
        lateinit var track: LinearLayout
        val cells = ArrayList<TextView>()
        fun paint(sel: Int) {
            cells.forEachIndexed { i, t ->
                val on = i == sel
                t.background = if (on) roundedPx(Colors.PILL, inner / 2f) else null
                t.setTextColor(if (on) Colors.TEXT else Colors.TEXT2)
                t.typeface = face(on)
            }
        }
        track = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            background = roundedPx(Colors.TRACK, hPx / 2f)
            setPadding(dp(3), dp(3), dp(3), dp(3))
            options.forEachIndexed { i, label ->
                val t = TextView(ctx).apply {
                    text = label; textSize = 15f; gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(0, inner.toInt(), 1f)
                    setOnClickListener { paint(i); onSelect(i) }
                }
                cells += t
                addView(t)
            }
        }
        paint(selected)
        return track
    }

    /** A row that opens another screen: title, optional summary, chevron. 56 dp tall minimum. */
    fun navRow(title: String, sub: String?, onClick: () -> Unit) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        setPadding(0, dp(14), 0, dp(14))
        minimumHeight = dp(56)
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(title, 16f, Colors.TEXT))
            if (!sub.isNullOrBlank()) addView(text(sub, 13f, Colors.MUTED).apply { setPadding(0, dp(2), 0, 0) })
        }
        addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(text("›", 20f, Colors.MUTED).apply { gravity = Gravity.CENTER }) // mirrored by bidi in Arabic
        setOnClickListener { onClick() }
    }

    /** The gear in the Today header. 48 dp touch target, accent-free until pressed. */
    fun gear(onClick: () -> Unit) = TextView(ctx).apply {
        text = "⚙"
        textSize = 20f
        setTextColor(Colors.TEXT2)
        gravity = Gravity.CENTER
        tag = "gear"
        setPadding(dp(14), dp(12), dp(14), dp(12))
        isClickable = true
        setOnClickListener { onClick() }
    }

    /**
     * The six accents as swatches. Three columns, two once the text is large or the language is
     * Arabic, so a name never has to be cut to fit.
     */
    fun swatchGrid(selectedKey: String, onPick: (Accent) -> Unit): LinearLayout {
        val columns = if (fontScale() >= 1.3) 2 else 3
        val grid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        Accents.all.chunked(columns).forEachIndexed { rowIndex, rowAccents ->
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            rowAccents.forEach { a ->
                val cell = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    isClickable = true
                    setPadding(0, dp(10), 0, dp(10))
                    addView(Swatch(ctx, if (Colors.dark) a.dark else a.light, a.key == selectedKey).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
                    })
                    addView(text(if (Loc.rtl) a.arabic else a.name, 13f, if (a.key == selectedKey) Colors.TEXT else Colors.TEXT2).apply {
                        gravity = Gravity.CENTER
                        setPadding(0, dp(8), 0, 0)
                    })
                    setOnClickListener { onPick(a) }
                }
                row.addView(cell, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
            // keep the last row's cells the same width as a full row
            repeat(columns - rowAccents.size) { row.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f)) }
            grid.addView(row, if (rowIndex == 0) LinearLayout.LayoutParams(-1, -2) else LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        }
        return grid
    }

    /**
     * A 32 dp launcher icon for an app, with a placeholder standing in until the real one arrives.
     * The read happens off the main thread, so a slow or broken app never holds up the list, and a
     * package whose icon cannot be read keeps its placeholder instead of taking its row down.
     */
    fun appIcon(pkg: String, label: String, sizeDp: Int = 32): View {
        val box = FrameLayout(ctx)
        val img = ImageView(ctx)
        val letter = text(label.trim().take(1).uppercase(), 14f, Colors.MUTED, true).apply {
            gravity = Gravity.CENTER
            tag = "icon-placeholder"
        }
        box.addView(img, FrameLayout.LayoutParams(dp(sizeDp), dp(sizeDp)))
        box.addView(letter, FrameLayout.LayoutParams(dp(sizeDp), dp(sizeDp)))
        img.background = rounded(Colors.FIELD, 8)
        img.contentDescription = label
        val ready = icons[pkg]
        if (ready != null) { img.setImageDrawable(ready); letter.visibility = View.GONE }
        else CoroutineScope(Dispatchers.Main).launch {
            val d = withContext(Dispatchers.IO) { runCatching { ctx.packageManager.getApplicationIcon(pkg) }.getOrNull() }
            if (d != null) { icons[pkg] = d; img.setImageDrawable(d); letter.visibility = View.GONE }
        }
        return box
    }

    /** A text field that reports every change, for filtering a list as the user types. */
    fun searchField(hint: String, onChange: (String) -> Unit) = field(hint, "").apply {
        addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) { onChange(s?.toString() ?: "") }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
    }

    /** A sheet that comes up from the bottom, with a title and a list of rows. */
    fun sheet(title: String, onDismiss: () -> Unit = {}): Sheet = Sheet(ctx as android.app.Activity, this, title, onDismiss)

    companion object {
        /** Icons already read, so reopening the list is instant. */
        private val icons = HashMap<String, android.graphics.drawable.Drawable>()
    }
}

/** A filled circle; the selected one carries a ring with a gap so the fill still reads. */
class Swatch(ctx: Context, private val color: Int, private val selected: Boolean) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * d }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val r = minOf(width, height) / 2f - 4f * d
        fill.color = color
        c.drawCircle(cx, cy, r, fill)
        if (selected) {
            ring.color = Colors.TEXT
            c.drawCircle(cx, cy, r + 3.5f * d, ring)
        }
    }
}

/** Formatting helpers (pure, so they are unit-tested). Numbers stay Western in both languages. */
object Fmt {
    /**
     * Arabic month and day names with Western digits. ar-EG alone renders Arabic-Indic digits
     * (٨٠٠٠ for 8000); the -u-nu-latn extension keeps the names and forces Latin digits, so every
     * number on a screen agrees.
     */
    fun dateLocale(): java.util.Locale =
        if (Loc.rtl) java.util.Locale.forLanguageTag("ar-EG-u-nu-latn") else java.util.Locale.getDefault()

    fun age(seconds: Long): String = when {
        seconds < 60 -> Loc.t("%d s ago", seconds)
        seconds < 3600 -> Loc.t("%d min ago", seconds / 60)
        else -> Loc.t("%d h ago", seconds / 3600)
    }

    /**
     * The age of a wall-clock timestamp, in words a person would use. Past the reading's own
     * midnight it names the day instead of counting hours, so a night disconnected cannot read
     * as "18 h ago" under today's date.
     */
    fun since(ms: Long): String {
        if (ms <= 0L) return Loc.t("never")
        val nowMs = System.currentTimeMillis()
        val secs = ((nowMs - ms) / 1000).coerceAtLeast(0)
        val at = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
        val today = java.time.LocalDate.now()
        val time = at.format(DateTimeFormatter.ofPattern("HH:mm", java.util.Locale.US))
        return when {
            secs < 60 -> Loc.t("just now")
            at.toLocalDate() == today && secs < 3600 -> Loc.t("%d min ago", secs / 60)
            at.toLocalDate() == today -> Loc.t("%d h ago", secs / 3600)
            at.toLocalDate() == today.minusDays(1) -> Loc.t("yesterday %s", time)
            else -> Loc.t("%s %s", at.format(DateTimeFormatter.ofPattern("d MMM", java.util.Locale.US)), time)
        }
    }

    fun km(distanceM: Int?): String = if (distanceM == null) "--" else Loc.t("%.1f km", distanceM / 1000.0)

    /** Distance in the unit the user picked. 1 mile = 1609.344 m. */
    fun distance(distanceM: Int?, imperial: Boolean): String = when {
        distanceM == null -> "--"
        imperial -> Loc.t("%.1f mi", distanceM / 1609.344)
        else -> km(distanceM)
    }

    fun steps(n: Int?): String = if (n == null) "--" else String.format(java.util.Locale.US, "%,d", n)
    fun hm(h: Int, m: Int) = String.format(java.util.Locale.US, "%02d:%02d", h, m)
    fun host(url: String): String = runCatching { java.net.URI(url).host }.getOrNull() ?: url
}


/**
 * A bottom sheet: the screen dims, a card comes up from the bottom, and rows go into a scroller.
 * One shape for the app picker, the action list and the prompts, instead of a native dialog each.
 */
class Sheet(private val act: android.app.Activity, private val ui: Ui, private val title: String, private val onDismiss: () -> Unit) {
    private val dialog = android.app.Dialog(act)
    private val rows = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    private val scroller = ScrollView(act).apply { isVerticalScrollBarEnabled = false; addView(rows) }
    private var shown = false

    fun clear() { rows.removeAllViews() }

    fun add(v: View) { rows.addView(v, LinearLayout.LayoutParams(-1, -2)) }

    /** One line: an optional leading view such as an app icon, a label, and a tap target. */
    fun row(label: String, leading: View? = null, onClick: () -> Unit) {
        val line = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ui.dp(52)
            setPadding(ui.dp(20), 0, ui.dp(20), 0)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        if (leading != null) line.addView(leading, LinearLayout.LayoutParams(ui.dp(32), ui.dp(32)).apply { marginEnd = ui.dp(14) })
        line.addView(ui.text(label, 15f, Colors.TEXT).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END },
            LinearLayout.LayoutParams(0, -2, 1f))
        add(line)
    }

    fun show() {
        if (shown) return
        shown = true
        val card = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = ui.rounded(Colors.CARD, 20)
            addView(ui.text(title, 18f, bold = true).apply { setPadding(ui.dp(20), ui.dp(20), ui.dp(20), ui.dp(8)) })
            addView(scroller, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        dialog.setContentView(card)
        dialog.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, (act.resources.displayMetrics.heightPixels * 0.7f).toInt())
            setGravity(Gravity.BOTTOM)
        }
        dialog.setOnDismissListener { onDismiss() }
        dialog.show()
    }

    fun dismiss() { dialog.dismiss() }
}
