package com.eyadmkv.watch6r

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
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

/**
 * Three tabs: Today, History, Watch. Settings is a pushed screen behind the gear in the Today header,
 * and Publishing, Diagnostics and About are pushed from Settings. Changing appearance, accent,
 * language or units recreates the activity so every view is rebuilt against the new palette.
 */
class MainActivity : Activity() {
    private lateinit var ui: Ui
    private lateinit var db: HistoryDb
    private lateinit var tabs: List<Screen>
    private lateinit var content: FrameLayout
    private lateinit var bar: LinearLayout
    private val tabViews = ArrayList<TextView>()
    private val pushed = ArrayList<Screen>()
    private val built = HashMap<Screen, View>()
    private var current = 0
    private var uiJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Theme.apply(this)
        ui = Ui(this)
        db = HistoryDb(this)
        tabs = listOf(
            TodayScreen(this, ui, db, { startOrStop() }, { openSettings() }),
            HistoryScreen(this, ui, db),
            WatchScreen(this, ui, db),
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
        tabs.forEach { s ->
            val v = scrollFor(s)
            built[s] = v
            content.addView(v)
        }
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        bar = LinearLayout(this).apply { setBackgroundColor(Colors.CARD) }
        tabs.forEachIndexed { i, s ->
            val t = TextView(this).apply {
                tag = "tab-$i"
                textSize = 13f
                gravity = Gravity.CENTER
                setPadding(0, ui.dp(14), 0, ui.dp(14))
                setOnClickListener { select(i) }
            }
            tabViews += t; bar.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        }
        root.addView(bar, LinearLayout.LayoutParams(-1, -2))
        root.layoutDirection = if (Loc.rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        setContentView(root)
        window.decorView.layoutDirection = if (Loc.rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        root.requestLayout()
        select(0)
    }

    private fun scrollFor(s: Screen): View = ScrollView(this).apply {
        isVerticalScrollBarEnabled = false
        setBackgroundColor(Colors.BG)
        val pad = ui.dp(16)
        addView(s.build().also { it.setPadding(pad, pad, pad, pad + ui.dp(8)) })
    }

    private fun viewOf(s: Screen): View = built.getOrPut(s) {
        val v = scrollFor(s)
        content.addView(v)
        v
    }

    private fun select(i: Int) {
        current = i
        pushed.clear()
        show()
    }

    private fun show() {
        val top = pushed.lastOrNull()
        tabs.forEachIndexed { k, s -> built[s]?.visibility = if (top == null && k == current) View.VISIBLE else View.GONE }
        pushed.forEach { s -> viewOf(s).visibility = if (s === top) View.VISIBLE else View.GONE }
        built[tabs[current]]?.visibility = if (top == null) View.VISIBLE else View.GONE
        bar.visibility = if (top == null) View.VISIBLE else View.GONE
        tabViews.forEachIndexed { k, t ->
            val on = k == current && top == null
            t.text = tabs[k].title
            t.setTextColor(if (on) Colors.ACCENT else Colors.MUTED)
            t.typeface = ui.face(on)
        }
        if (top != null) top.render(AppState.data.value) else tabs[current].render(AppState.data.value)
    }

    private fun push(s: Screen) {
        pushed.add(s)
        show()
    }

    private fun pop() {
        if (pushed.isNotEmpty()) pushed.removeAt(pushed.size - 1)
        show()
    }

    private fun openSettings() {
        push(SettingsScreen(this, ui, db, onBack = { pop() }, onChanged = { recreate() },
            onPublishing = { push(PublishingScreen(this, ui, db, onBack = { pop() }, onSaveRestart = { if (Config.wantRunning(this)) launchService(restart = true) })) },
            onDiagnostics = { push(DiagnosticsScreen(this, ui, db, onBack = { pop() })) },
            onAbout = { push(AboutScreen(this, ui, db, onBack = { pop() })) }))
    }

    @Deprecated("Plain Activity: the back button is the system back.")
    override fun onBackPressed() {
        if (pushed.isNotEmpty()) pop() else super.onBackPressed()
    }

    private fun barInsets(insets: WindowInsets): Pair<Int, Int> =
        if (Build.VERSION.SDK_INT >= 30) insets.getInsets(WindowInsets.Type.systemBars()).let { it.top to it.bottom }
        else @Suppress("DEPRECATION") (insets.systemWindowInsetTop to insets.systemWindowInsetBottom)

    override fun onStart() {
        super.onStart()
        uiJob = CoroutineScope(Dispatchers.Main).launch {
            while (true) { // once a second so the "s ago" values tick
                val top = pushed.lastOrNull()
                if (top != null) top.render(AppState.data.value) else tabs[current].render(AppState.data.value)
                delay(1_000)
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

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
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

    private companion object { const val REQUEST_PERMS = 1 }
}
