package com.eyadmkv.watch6r

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.view.View
import kotlin.math.max
import kotlin.math.min

/** Pure scaling helpers, kept free of Android types so they are unit-testable. */
object ChartMath {
    /** Map [values] into x/y inside a box, with a safe range even for flat data. Null entries break the line. */
    fun scale(values: List<Float?>, width: Float, height: Float, minV: Float? = null, maxV: Float? = null): List<Pair<Float, Float>?> {
        val real = values.filterNotNull()
        if (real.isEmpty()) return values.map { null }
        var lo = minV ?: real.min()
        var hi = maxV ?: real.max()
        if (hi - lo < 1f) { lo -= 1f; hi += 1f }
        val n = values.size
        return values.mapIndexed { i, v ->
            if (v == null) null
            else {
                val x = if (n == 1) width / 2 else width * i / (n - 1)
                x to (height - (v - lo) / (hi - lo) * height)
            }
        }
    }

    /**
     * Resting rate: the median of the lowest tenth of the last 24 h. Null until there are enough
     * readings over enough time for the number to mean anything - an hour of min/avg/max is noise.
     */
    fun restingHr(samples: List<Pair<Long, Int>>): Int? {
        val real = samples.filter { it.second > 0 }
        if (real.size < 24) return null
        if (real.maxOf { it.first } - real.minOf { it.first } < 6 * 3600) return null
        val sorted = real.map { it.second }.sorted()
        val low = sorted.take(maxOf(1, sorted.size / 10))
        return low[low.size / 2]
    }

    /** Estimated days left from (epochSeconds, percent) samples via a least-squares slope, or null when not draining. */
    fun daysLeft(samples: List<Pair<Long, Int>>): Double? {
        if (samples.size < 3) return null
        val t0 = samples.first().first
        val xs = samples.map { (it.first - t0) / 86_400.0 }
        val ys = samples.map { it.second.toDouble() }
        val mx = xs.average(); val my = ys.average()
        val den = xs.sumOf { (it - mx) * (it - mx) }
        if (den < 1e-9) return null
        val slope = xs.indices.sumOf { (xs[it] - mx) * (ys[it] - my) } / den
        if (slope >= -0.5) return null // charging or flat: no estimate
        return samples.last().second / -slope
    }
}

/** A thin line chart with inner padding so the stroke never touches the card edge. */
class Sparkline(ctx: Context) : View(ctx) {
    var values: List<Float?> = emptyList(); set(v) { field = v; invalidate() }
    var color: Int = Colors.HEART
    var fixedMin: Float? = null
    var fixedMax: Float? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f * resources.displayMetrics.density; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val empty = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Colors.MUTED; textSize = 12f * resources.displayMetrics.scaledDensity; textAlign = Paint.Align.CENTER }

    override fun onDraw(c: Canvas) {
        val pad = 6f * resources.displayMetrics.density
        val w = width - 2 * pad; val h = height - 2 * pad
        if (values.none { it != null } || w <= 0 || h <= 0) {
            c.drawText(Loc.t("no data yet"), width / 2f, height / 2f, empty); return
        }
        paint.color = color
        val pts = ChartMath.scale(values, w, h, fixedMin, fixedMax)
        val path = Path(); var pen = false
        for (p in pts) {
            if (p == null) { pen = false; continue }
            if (!pen) { path.moveTo(p.first + pad, p.second + pad); pen = true } else path.lineTo(p.first + pad, p.second + pad)
        }
        if (pts.count { it != null } == 1) pts.first { it != null }!!.let { c.drawCircle(it.first + pad, it.second + pad, paint.strokeWidth, paint.apply { style = Paint.Style.FILL }) }
        paint.style = Paint.Style.STROKE
        c.drawPath(path, paint)
    }
}

/** Progress ring with big centre text and a small caption. */
class Ring(ctx: Context) : View(ctx) {
    var progress = 0f; set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    var centre = "--"; set(v) { field = v; invalidate() }
    var caption = ""; set(v) { field = v; invalidate() }
    var accent = Colors.ACCENT
    private val d = resources.displayMetrics
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 10f * d.density; color = Colors.TRACK; strokeCap = Paint.Cap.ROUND }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 10f * d.density; strokeCap = Paint.Cap.ROUND }
    private val big = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Colors.TEXT; textSize = 20f * d.scaledDensity; textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Colors.MUTED; textSize = 12f * d.scaledDensity; textAlign = Paint.Align.CENTER }

    /**
     * Canvas.drawText lays a string out left to right and never reorders it, so a caption like
     * "من 8,000" would come out with the number on the wrong side in Arabic. StaticLayout with an
     * explicit direction runs the same bidi algorithm a TextView does.
     */
    private fun layout(text: String, paint: TextPaint): StaticLayout? {
        if (text.isEmpty() || width <= 0) return null
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setTextDirection(if (Loc.rtl) TextDirectionHeuristics.RTL else TextDirectionHeuristics.LTR)
            .setIncludePad(false)
            .build()
    }

    override fun onDraw(c: Canvas) {
        val pad = arc.strokeWidth
        val size = min(width, height) - 2 * pad
        val r = RectF((width - size) / 2f, (height - size) / 2f, (width + size) / 2f, (height + size) / 2f)
        c.drawArc(r, 0f, 360f, false, track)
        arc.color = accent
        if (progress > 0f) c.drawArc(r, -90f, 360f * progress, false, arc)
        val num = layout(centre, big)
        val cap = layout(caption, small)
        if (num == null) return
        val total = num.height + (cap?.height ?: 0)
        var y = (height - total) / 2f
        c.save(); c.translate(0f, y); num.draw(c); c.restore()
        if (cap != null) { y += num.height; c.save(); c.translate(0f, y); cap.draw(c); c.restore() }
    }
}

/** Vertical bars with labels underneath; the last bar is highlighted. Inner padding keeps bars off the card edge. */
class Bars(ctx: Context) : View(ctx) {
    var values: List<Float> = emptyList(); set(v) { field = v; invalidate() }
    var labels: List<String> = emptyList(); set(v) { field = v; invalidate() }
    var colorOld = Colors.TRACK
    var colorLast = Colors.ACCENT
    private val d = resources.displayMetrics
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Colors.MUTED; textSize = 11f * d.scaledDensity; textAlign = Paint.Align.CENTER }

    override fun onDraw(c: Canvas) {
        if (values.isEmpty()) { t.textAlign = Paint.Align.CENTER; c.drawText(Loc.t("no data yet"), width / 2f, height / 2f, t); return }
        val pad = 8f * d.density
        val labelH = t.textSize * 1.8f
        val chartH = height - labelH - pad
        val top = max(values.max(), 1f)
        val n = values.size
        val slot = (width - 2 * pad) / n
        val bw = slot * 0.62f
        values.forEachIndexed { i, v ->
            val h = max(v / top * chartH, 3f * d.density)
            val cx = pad + slot * (i + 0.5f)
            p.color = if (i == n - 1) colorLast else colorOld
            c.drawRoundRect(RectF(cx - bw / 2, pad / 2 + chartH - h, cx + bw / 2, pad / 2 + chartH), 6f * d.density, 6f * d.density, p)
            labels.getOrNull(i)?.let { c.drawText(it, cx, height - labelH / 3f, t) }
        }
    }
}

/**
 * A night of sleep as one bar: each stage a segment sized by how long it lasted. The ramp is the
 * fixed sleep scale (never the accent), and the lightest step still clears 3:1 against the card.
 */
class StageBar(ctx: Context) : View(ctx) {
    /** (stage code, minutes). Codes are the watch's: 0 awake, 1 light, 2 deep, 3 rem. */
    var segments: List<Pair<Int, Float>> = emptyList(); set(v) { field = v; invalidate() }
    private val d = resources.displayMetrics
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(c: Canvas) {
        if (segments.isEmpty()) return
        val total = segments.sumOf { it.second.toDouble() }.toFloat().coerceAtLeast(1f)
        val gap = 2f * d.density
        val h = height.toFloat() - gap * 2
        val r = 5f * d.density
        var x = 0f
        val usable = width - gap * (segments.size - 1)
        segments.forEach { (code, minutes) ->
            val w = usable * (minutes / total)
            p.color = Colors.sleepFor(code)
            c.drawRoundRect(RectF(x, gap, x + w, gap + h), r, r, p)
            x += w + gap
        }
    }
}
