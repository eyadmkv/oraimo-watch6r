package com.eyadmkv.watch6r

import android.Manifest
import android.app.Activity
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
class MainActivity : Activity() {
    private lateinit var ui: Ui
    private lateinit var db: HistoryDb
    private lateinit var screens: List<Screen>
    private val views = ArrayList<View>()
    private val tabs = ArrayList<TextView>()
    private lateinit var content: FrameLayout
    private var current = 0
    private var uiJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        db = HistoryDb(this)
        screens = listOf(
            TodayScreen(this, ui, db) { startOrStop() },
            HistoryScreen(this, ui, db),
            WatchScreen(this, ui, db),
            SettingsScreen(this, ui, db) { if (Config.wantRunning(this)) launchService(restart = true) },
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
        screens.forEachIndexed { i, s ->
            val t = TextView(this).apply { text = s.title; textSize = 13f; gravity = Gravity.CENTER; setPadding(0, ui.dp(14), 0, ui.dp(14)); setOnClickListener { select(i) } }
            tabs += t; bar.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        }
        root.addView(bar, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
        select(0)
    }

    private fun select(i: Int) {
        current = i
        views.forEachIndexed { k, v -> v.visibility = if (k == i) View.VISIBLE else View.GONE }
        tabs.forEachIndexed { k, t ->
            t.text = (if (k == i) "\u25CF " else "") + screens[k].title
            t.setTextColor(if (k == i) Colors.GREEN else Colors.MUTED)
            t.setTypeface(null, if (k == i) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        }
        screens[i].render(AppState.data.value)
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
