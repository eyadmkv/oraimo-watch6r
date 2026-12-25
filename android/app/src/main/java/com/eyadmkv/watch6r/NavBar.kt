package com.eyadmkv.watch6r

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.widget.FrameLayout

/**
 * The four screens as icons with a pill that slides to the one in use. No labels: the words are
 * there for a screen reader through each icon's content description, in both languages.
 *
 * The pill and the icons are drawn rather than assembled from image files, so they take the accent
 * and the dark palette the way the rest of the app does, at any density.
 */
class NavBar(context: Context, private val ui: Ui) : FrameLayout(context) {

    private val pill = Pill(context)
    private val icons = ArrayList<Icon>()
    var onPick: (Int) -> Unit = {}
    private var selected = 0
    private var slide: ValueAnimator? = null

    init {
        setBackgroundColor(Colors.CARD)
        addView(pill, LayoutParams(0, 0))
        for (i in 0 until 4) {
            val icon = Icon(context, i)
            icon.tag = "tab-$i"
            icon.isClickable = true
            icon.setOnClickListener { onPick(i) }
            icons += icon
            addView(icon, LayoutParams(0, 0))
        }
    }

    fun titles(t: List<String>) {
        icons.forEachIndexed { i, v -> v.contentDescription = t.getOrElse(i) { "" } }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = ui.dp(56)
        setMeasuredDimension(w, h)
        val slot = w / icons.size
        icons.forEach { v -> v.measure(MeasureSpec.makeMeasureSpec(slot, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)) }
        pill.measure(MeasureSpec.makeMeasureSpec(ui.dp(56), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(ui.dp(34), MeasureSpec.EXACTLY))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val slot = width / icons.size
        icons.forEachIndexed { i, v ->
            val k = slotOf(i)
            v.layout(k * slot, 0, (k + 1) * slot, height)
        }
        val pillW = ui.dp(56); val pillH = ui.dp(34)
        val x = (slot * (slotOf(selected) + 0.5f) - pillW / 2f).toInt()
        pill.layout(x, (height - pillH) / 2, x + pillW, (height - pillH) / 2 + pillH)
    }

    fun setSelected(i: Int, animate: Boolean) {
        val from = selected
        selected = i
        icons.forEachIndexed { k, v -> v.active = k == i; v.invalidate() }
        if (!animate || from == i) { pill.translationX = 0f; requestLayout(); return }
        val slot = (width / icons.size).toFloat()
        if (slot <= 0f) { pill.translationX = 0f; requestLayout(); return }
        val delta = slot * (slotOf(from) - slotOf(i))
        requestLayout()
        val scale = try {
            android.provider.Settings.Global.getFloat(context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        } catch (e: Exception) { 1f }
        slide?.cancel()
        if (scale <= 0f) { pill.translationX = 0f; return }
        pill.translationX = delta
        slide = ValueAnimator.ofFloat(delta, 0f).apply {
            duration = (220L * scale).toLong().coerceAtLeast(1L)
            addUpdateListener { pill.translationX = it.animatedValue as Float }
            start()
        }
    }

    /** Slot number for a screen index: Arabic reads right to left, so the first screen sits last. */
    private fun slotOf(i: Int): Int = if (Loc.rtl) icons.size - 1 - i else i

    /** The accent pill behind the icon in use. */
    private class Pill(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = (Colors.ACCENT and 0x00FFFFFF) or 0x29000000
        }
        private val box = RectF()
        override fun onDraw(canvas: Canvas) {
            box.set(0f, 0f, width.toFloat(), height.toFloat())
            canvas.drawRoundRect(box, height / 2f, height / 2f, paint)
        }
    }

    /** One icon, drawn in a 24 by 24 space and scaled to the view. */
    private class Icon(context: Context, private val which: Int) : View(context) {
        var active = false
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3.4f }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val path = Path()

        override fun onDraw(canvas: Canvas) {
            val c = if (active) Colors.ACCENT else Colors.MUTED
            paint.color = c; fill.color = c
            val s = minOf(width, height) * 0.46f / 24f
            val cx = width / 2f; val cy = height / 2f
            canvas.save()
            canvas.translate(cx - 12f * s, cy - 12f * s)
            canvas.scale(s, s)
            path.reset()
            when (which) {
                0 -> { // a day: a closed ring, open at the top right
                    canvas.drawArc(RectF(4f, 4f, 20f, 20f), -60f, 330f, false, paint)
                    canvas.drawCircle(12f, 12f, 2.2f, fill)
                }
                1 -> { // history: a clock
                    canvas.drawCircle(12f, 12f, 8f, paint)
                    canvas.drawLine(12f, 7.5f, 12f, 12f, paint)
                    canvas.drawLine(12f, 12f, 15.5f, 13.6f, paint)
                }
                2 -> { // the band: a face between two straps
                    path.addRoundRect(RectF(7f, 6.5f, 17f, 17.5f), 3.2f, 3.2f, Path.Direction.CW)
                    canvas.drawPath(path, paint)
                    canvas.drawRect(9.5f, 2.5f, 14.5f, 6f, fill)
                    canvas.drawRect(9.5f, 18f, 14.5f, 21.5f, fill)
                }
                else -> { // settings: three sliders
                    for ((i, y) in floatArrayOf(6.5f, 12f, 17.5f).withIndex()) {
                        canvas.drawLine(3.5f, y, 20.5f, y, paint)
                        val knob = if (i == 1) 15f else 9f
                        canvas.drawCircle(knob, y, 2.6f, fill)
                    }
                }
            }
            canvas.restore()
        }
    }
}
