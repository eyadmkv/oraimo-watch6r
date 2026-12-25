package com.eyadmkv.watch6r

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config as RoboConfig
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Locale

/**
 * Renders the home screen widget into build/screenshots at 1.0x and 1.5x text, English and Arabic,
 * light and dark, at the 110dp minimum size and at a typical 150dp cell. Asserts every line gets at
 * least the height its own text needs, which is what the fixed sp sizes fail at a large font scale.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RoboConfig(sdk = [34])
class WidgetScreenshotTest {
    private val today = "2026-12-25"

    private fun snapshot() = WidgetSnapshot(
        steps = 6603, stepsDay = today, goal = 8000,
        hr = 72, hrDay = today, hrTime = "9:41",
        battery = 87, connected = true,
    )

    @Test fun shots() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val dir = File("build/screenshots").apply { mkdirs() }
        val problems = mutableListOf<String>()
        val metrics = StringBuilder()
        for (sizeDp in listOf(110, 150)) for (scale in listOf(1.0f, 1.5f))
            for (arabic in listOf(false, true)) for (dark in listOf(false, true)) {
                val locale = if (arabic) Locale.forLanguageTag("ar-EG") else Locale.US
                val conf = Configuration(app.resources.configuration).apply {
                    fontScale = scale
                    densityDpi = 480
                    setLocale(locale)
                    setLayoutDirection(locale)
                    uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                        (if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                }
                val ctx = app.createConfigurationContext(conf)
                val root = LayoutInflater.from(ctx).inflate(R.layout.home_widget, null)
                val t = WidgetText.lines(snapshot(), today, arabic)
                root.findViewById<TextView>(R.id.widget_steps).text = t.steps
                root.findViewById<TextView>(R.id.widget_goal).text = t.goal
                root.findViewById<TextView>(R.id.widget_heart).text = t.heart
                root.findViewById<TextView>(R.id.widget_watch).text = t.watch

                val dm = ctx.resources.displayMetrics
                val side = Math.round(sizeDp * dm.density)
                root.measure(
                    View.MeasureSpec.makeMeasureSpec(side, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(side, View.MeasureSpec.EXACTLY),
                )
                root.layout(0, 0, side, side)

                val tag = "${sizeDp}dp-%.1fx-%s-%s".format(Locale.US, scale, if (arabic) "ar" else "en", if (dark) "dark" else "light")
                val bmp = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                canvas.drawColor(if (dark) 0xFF121212.toInt() else 0xFFE8E8E8.toInt())
                root.draw(canvas)
                File(dir, "widget-$tag.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }

                // A line squeezed below the height its own text needs is a clipped line.
                for (id in listOf(R.id.widget_steps, R.id.widget_goal, R.id.widget_heart, R.id.widget_watch)) {
                    val tv = root.findViewById<TextView>(id)
                    val name = ctx.resources.getResourceEntryName(id)
                    val wide = tv.layout?.let { if (it.lineCount != 1) -1f else it.getLineWidth(0) } ?: 0f
                    metrics.append(
                        "$tag $name h=${tv.height} needs=${tv.lineHeight} w=${tv.width} text=${wide.toInt()} size=${tv.textSize.toInt()} text=\"${tv.text}\"\n"
                    )
                    if (tv.height < tv.lineHeight) {
                        problems += "$tag $name: ${tv.height}px tall, needs ${tv.lineHeight}px"
                    }
                    if (wide < 0f || wide > tv.width) {
                        problems += "$tag $name: text is ${wide.toInt()}px wide in a ${tv.width}px box"
                    }
                }
            }
        File(dir, "widget-metrics.txt").writeText(metrics.toString())
        assertEquals(problems.joinToString("\n"), 0, problems.size)
    }
}
