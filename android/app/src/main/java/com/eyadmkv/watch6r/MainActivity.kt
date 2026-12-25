package com.eyadmkv.watch6r

import android.Manifest
import android.app.Activity
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Four tabs: Today, History, Watch, Settings. */
class MainActivity : ComponentActivity() {
    private lateinit var ui: Ui
    private lateinit var db: HistoryDb
    private lateinit var screens: List<Screen>
    private val views = ArrayList<View>()
    private val tabs = ArrayList<TextView>()
    private lateinit var content: FrameLayout
    private var current = 0
    private var uiJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        // One entry point for the palette: appearance (light/dark/system), the accent and the
        // language all resolve here, before any view is built.
        Theme.apply(this)
        if (!Colors.dark) setTheme(android.R.style.Theme_Material_Light_NoActionBar)
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        db = HistoryDb(this)
        screens = listOf(
            TodayScreen(this, ui, db, { select(3) }) { openHistory(it) },
            HistoryScreen(this, ui, db),
            WatchScreen(this, ui, db, { startOrStop() }) { select(4) },
            SettingsScreen(this, ui, db, {
                if (Config.wantRunning(this)) launchService(restart = true)
                reTheme()
            }) { select(0) },
            ButtonsScreen(this, ui, db) { select(2) },
        )
        val pad = ui.dp(16)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Colors.BG)
            setOnApplyWindowInsetsListener { v, insets ->
                val (top, bottom) = barInsets(insets)
                v.setPadding(0, top, 0, bottom)
                insets
            }
        }
        content = FrameLayout(this)
        screens.forEach { s ->
            val v = ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(s.build().also { it.setPadding(pad, pad, pad, pad + ui.dp(8)) }) }
            views += v; content.addView(v)
        }
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        val bar = LinearLayout(this).apply { setBackgroundColor(Colors.CARD) }
        screens.take(3).forEachIndexed { i, s ->
            val t = TextView(this).apply {
                tag = "tab-$i"
                text = Loc.t(s.title); textSize = 13f; gravity = Gravity.CENTER
                setPadding(0, ui.dp(14), 0, ui.dp(14)); setOnClickListener { select(i) }
            }
            tabs += t; bar.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        }
        root.addView(bar, LinearLayout.LayoutParams(-1, -2))
        root.layoutDirection = if (Loc.rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        setContentView(root)
        applySystemBars()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when (current) {
                    3 -> select(0)
                    4 -> select(2)
                    else -> { isEnabled = false; onBackPressedDispatcher.onBackPressed(); isEnabled = true }
                }
            }
        })
        // A rebuild for a theme or language change must not lose the user's place.
        // The first screen is placed, never animated: the app opens on it, it does not arrive.
        select(pendingTab.coerceIn(0, screens.lastIndex), animate = false)
        views.getOrNull(pendingTab)?.let { v -> v.post { (v as? android.widget.ScrollView)?.scrollTo(0, pendingScroll) } }
    }

    /**
     * Apply appearance, accent or language now rather than at the next launch: remember the tab and
     * the scroll position, rebuild the activity, and put the user back where they were.
     */
    private fun reTheme() {
        pendingTab = current
        pendingScroll = (views.getOrNull(current) as? android.widget.ScrollView)?.scrollY ?: 0
        recreate()
    }



    private fun select(i: Int, animate: Boolean = true) {
        val from = current
        val inView = views[i]
        val outView = views.getOrNull(from)?.takeIf { it !== inView && it.visibility == View.VISIBLE }
        current = i
        tabs.forEachIndexed { k, t ->
            t.text = (if (k == i) "\u25CF " else "") + screens[k].title
            // The active tab is the accent, never the steps green: green is a meaning, a tab is not.
            t.setTextColor(if (k == i) Colors.ACCENT else Colors.MUTED)
            t.setTypeface(null, if (k == i) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        }
        screens[i].render(AppState.data.value)
        // The outgoing view stays alive for the length of the move, so the two can overlap.
        if (outView == null || !animate || animatorOff()) { showOnly(i); return }
        when {
            i >= 3 -> pushIn(outView, inView)
            from >= 3 -> pushOut(outView, inView)
            else -> tabSwitch(outView, inView)
        }
    }

    /** No animation: hide everything but [i] and clear whatever a half-finished move left behind. */
    private fun showOnly(i: Int) {
        views.forEachIndexed { k, v ->
            v.animate().cancel()
            v.visibility = if (k == i) View.VISIBLE else View.GONE
            v.alpha = 1f; v.translationX = 0f; v.scaleX = 1f; v.scaleY = 1f
        }
    }

    /**
     * Animation length in milliseconds, scaled by the system animator duration so "remove animations"
     * in the accessibility settings turns these off rather than leaving them running.
     */
    private fun dur(ms: Long): Long {
        val scale = try {
            android.provider.Settings.Global.getFloat(contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        } catch (e: Exception) { 1f }
        return if (scale <= 0f) 0L else (ms * scale).toLong().coerceAtLeast(1L)
    }

    /** Animations turned off in the accessibility settings: place the screen instead of moving it. */
    private fun animatorOff(): Boolean = dur(1) == 0L

    private fun screenWidth(): Int = content.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels

    /** Tab to tab: a short fade with a 12 dp lift, the incoming side taking the longer of the two. */
    private fun tabSwitch(out: View, inn: View) {
        val d = (ui.dp(12) * (if (Loc.rtl) -1 else 1)).toFloat()
        inn.animate().cancel(); out.animate().cancel()
        inn.visibility = View.VISIBLE
        inn.alpha = 0f; inn.translationX = d; inn.scaleX = 1f; inn.scaleY = 1f
        inn.animate().alpha(1f).translationX(0f).setDuration(dur(200)).start()
        out.animate().alpha(0f).translationX(-d).setDuration(dur(120)).withEndAction {
            // A fast second tap may already have brought this view back.
            if (current != views.indexOf(out)) { out.visibility = View.GONE }
            out.alpha = 1f; out.translationX = 0f
        }.start()
    }

    /** Onto a pushed screen: it slides over, the screen underneath dims and steps back. */
    private fun pushIn(out: View, inn: View) {
        val dir = if (Loc.rtl) -1 else 1
        inn.animate().cancel(); out.animate().cancel()
        inn.visibility = View.VISIBLE
        inn.alpha = 1f; inn.scaleX = 1f; inn.scaleY = 1f; inn.translationX = screenWidth().toFloat() * dir
        inn.animate().translationX(0f).setDuration(dur(280)).start()
        out.animate().alpha(0.9f).scaleX(0.96f).scaleY(0.96f).setDuration(dur(280)).start()
    }

    /** Back off a pushed screen: it slides away and the screen underneath comes back up to size. */
    private fun pushOut(out: View, inn: View) {
        val dir = if (Loc.rtl) -1 else 1
        inn.animate().cancel(); out.animate().cancel()
        inn.visibility = View.VISIBLE
        inn.alpha = 0.9f; inn.scaleX = 0.96f; inn.scaleY = 0.96f; inn.translationX = 0f
        inn.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(dur(280)).start()
        out.animate().translationX(screenWidth().toFloat() * dir).setDuration(dur(280)).withEndAction {
            if (current != views.indexOf(out)) { out.visibility = View.GONE }
            out.translationX = 0f
        }.start()
    }

    private fun openHistory(section: String) {
        select(1)
        val scroll = views[1] as ScrollView
        scroll.post {
            val card = scroll.findViewWithTag<View>(section) ?: return@post
            val body = card.parent as View
            scroll.smoothScrollTo(0, body.top + card.top)
        }
    }

    /**
     * Light theme needs dark icons, dark theme must clear the flags. Called from onCreate and from
     * onResume, so every path into a visible activity - first launch, a recreate after a uiMode
     * change, coming back from another app - sets the icons to match the mode it is now in.
     */
    private fun applySystemBars() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = if (Colors.dark) 0
            else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
    }

    override fun onResume() {
        super.onResume()
        applySystemBars()
    }

    private fun barInsets(insets: WindowInsets): Pair<Int, Int> =
        if (Build.VERSION.SDK_INT >= 30) insets.getInsets(WindowInsets.Type.systemBars()).let { it.top to it.bottom }
        else @Suppress("DEPRECATION") (insets.systemWindowInsetTop to insets.systemWindowInsetBottom)

    override fun onStart() {
        super.onStart()
        uiJob = CoroutineScope(Dispatchers.Main).launch {
            launch {
                while (true) { // once a second so the "s ago" values tick
                    screens[current].render(AppState.data.value)
                    delay(1_000)
                }
            }
        }
    }

    override fun onStop() {
        uiJob?.cancel()
        super.onStop()
    }

    override fun onDestroy() {
        db.close()
        super.onDestroy()
    }

    private fun startOrStop() {
        val running = AppState.data.value.connected || Status.line.value != "stopped"
        if (running) {
            Config.setWantRunning(this, false)
            stopService(Intent(this, WatchService::class.java))
        } else startPressed()
    }

    private fun startPressed() {
        val missing = buildList<String> {
            if (Build.VERSION.SDK_INT >= 31) { add(Manifest.permission.BLUETOOTH_SCAN); add(Manifest.permission.BLUETOOTH_CONNECT) }
            else add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) launchService() else requestPermissions(missing.toTypedArray(), REQUEST_PERMS)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_PERMS) return
        // Denying the notification permission is fine; denying Bluetooth is not.
        val btDenied = permissions.indices.any { permissions[it] != Manifest.permission.POST_NOTIFICATIONS && grantResults[it] != PackageManager.PERMISSION_GRANTED }
        if (btDenied) Status.log("Bluetooth permission denied; cannot start") else launchService()
    }

    private fun launchService(restart: Boolean = false) {
        if (restart) stopService(Intent(this, WatchService::class.java))
        startForegroundService(Intent(this, WatchService::class.java))
    }

    private companion object {
        var pendingTab = 0
        var pendingScroll = 0
 const val REQUEST_PERMS = 1 }
}
