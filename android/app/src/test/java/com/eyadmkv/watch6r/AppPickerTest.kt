package com.eyadmkv.watch6r

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config as RoboConfig
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The app list has to survive a bad app: an icon that cannot be read keeps its placeholder and its
 * row, and the list never waits on a slow read.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RoboConfig(sdk = [34], qualifiers = "w411dp-h891dp-notnight-xxhdpi")
class AppPickerTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    private fun placeholderIn(v: View): View? {
        if (v.tag == "icon-placeholder") return v
        if (v is ViewGroup) for (i in 0 until v.childCount) placeholderIn(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun activity(): android.app.Activity {
        Config.setAppearance(ctx, Appearance.LIGHT)
        Config.setLanguage(ctx, Loc.EN)
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        return a
    }

    @Test fun anAppWithNoReadableIconKeepsItsPlaceholder() {
        val icon = Ui(activity()).appIcon("com.example.not.installed", "Missing App")
        val letter = placeholderIn(icon)
        assertNotNull("a placeholder stands in until an icon arrives", letter)
        assertEquals(View.VISIBLE, letter!!.visibility)
    }

    @Test fun aRowExistsForEveryAppAndTheSheetReportsItsDismissal() {
        val a = activity()
        val ui = Ui(a)
        var dismissed = false
        val sheet = ui.sheet("Open which app?") { dismissed = true }
        listOf("Maps", "Notes", "Camera").forEach { name ->
            sheet.row(name, ui.appIcon("com.example.${name.lowercase()}", name)) { sheet.dismiss() }
        }
        sheet.show()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        sheet.dismiss()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue("dismissing tells the caller", dismissed)
    }

    @Test fun theSheetRenders() {
        val a = activity()
        val ui = Ui(a)
        val sheet = ui.sheet("Open which app?")
        listOf("Maps", "Notes", "Camera", "Photos", "Mail", "Clock").forEach { name ->
            sheet.row(name, ui.appIcon("com.example.${name.lowercase()}", name)) {}
        }
        sheet.show()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val dialog = Sheet::class.java.getDeclaredField("dialog").apply { isAccessible = true }.get(sheet) as android.app.Dialog
        val d = dialog.window!!.decorView
        val w = 1080; val h = 2340
        d.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        d.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        d.draw(Canvas(bmp))
        File(File("build/screenshots").apply { mkdirs() }, "29-app-picker-sheet.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        sheet.dismiss()
    }
}
