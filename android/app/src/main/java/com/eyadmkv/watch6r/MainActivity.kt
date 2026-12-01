package com.eyadmkv.watch6r

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Dark, minimal: big heart-rate and steps numbers, a colored status line, a few buttons, a log. */
class MainActivity : Activity() {
    private lateinit var urlEdit: EditText
    private lateinit var secretEdit: EditText
    private lateinit var statusView: TextView
    private lateinit var hrValue: TextView
    private lateinit var hrAge: TextView
    private lateinit var stepsValue: TextView
    private lateinit var stepsAge: TextView
    private lateinit var logView: TextView
    private var uiJob: Job? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radiusDp: Int = 16) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun pill(label: String, bg: Int, fg: Int = TEXT, onClick: () -> Unit) = Button(this).apply {
        text = label
        setAllCaps(false)
        setTextColor(fg)
        textSize = 15f
        background = rounded(bg, 14)
        stateListAnimator = null
        setPadding(dp(12), dp(12), dp(12), dp(12))
        setOnClickListener { onClick() }
    }

    private fun field(hintText: String, value: String, type: Int) = EditText(this).apply {
        hint = hintText
        setText(value)
        inputType = type
        setSingleLine()
        textSize = 15f
        setTextColor(TEXT)
        setHintTextColor(MUTED)
        background = rounded(FIELD, 12)
        setPadding(dp(14), dp(12), dp(14), dp(12))
    }

    private fun row(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        views.forEachIndexed { i, v ->
            addView(v, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (i > 0) marginStart = dp(8)
            })
        }
    }

    private fun statCard(label: String, value: TextView, age: TextView) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(CARD)
        setPadding(dp(16), dp(14), dp(16), dp(14))
        addView(TextView(this@MainActivity).apply {
            text = label
            textSize = 13f
            setTextColor(MUTED)
        })
        addView(value)
        addView(age)
    }

    private fun bigNumber() = TextView(this).apply {
        text = "--"
        textSize = 40f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(MUTED)
    }

    private fun smallMuted() = TextView(this).apply {
        textSize = 12f
        setTextColor(MUTED)
    }

    private fun spaced(top: Int) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT,
    ).apply { topMargin = dp(top) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = dp(16)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            setPadding(pad, pad, pad, pad)
            // Newer Android draws apps edge to edge, so keep content clear of the system bars.
            setOnApplyWindowInsetsListener { v, insets ->
                val (top, bottom) = barInsets(insets)
                v.setPadding(pad, pad + top, pad, pad + bottom)
                insets
            }
        }

        val title = TextView(this).apply {
            text = "Watch 6R"
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(TEXT)
        }
        statusView = TextView(this).apply {
            textSize = 15f
            background = rounded(CARD, 20)
            setPadding(dp(14), dp(6), dp(14), dp(6))
        }

        urlEdit = field(
            "Endpoint URL", Config.url(this),
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
        )
        secretEdit = field(
            "Secret (same value as bridge/public_secret.txt)", Config.secret(this),
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
        )

        hrValue = bigNumber()
        hrAge = smallMuted()
        stepsValue = bigNumber()
        stepsAge = smallMuted()

        logView = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextColor(MUTED)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        val logScroll = ScrollView(this).apply {
            background = rounded(CARD, 12)
            addView(logView)
        }

        root.addView(title)
        root.addView(statusView, spaced(8))
        root.addView(urlEdit, spaced(16))
        root.addView(secretEdit, spaced(8))
        root.addView(
            row(
                pill("Save & start", GREEN, Color_ON_GREEN) { startPressed() },
                pill("Stop", DANGER) { stopService(Intent(this, WatchService::class.java)) },
            ),
            spaced(12),
        )
        root.addView(
            row(
                statCard("HEART RATE", hrValue, hrAge),
                statCard("STEPS", stepsValue, stepsAge),
            ),
            spaced(16),
        )
        root.addView(
            row(
                pill("Publish now", BUTTON) {
                    CoroutineScope(Dispatchers.Main).launch {
                        val p = WatchService.activePublisher
                        if (p == null) Status.log("publish now: start the service first (and set the secret)")
                        else p.pushNow()
                    }
                },
                pill("Copy output", BUTTON) { copyOutput() },
            ),
            spaced(16),
        )
        root.addView(
            pill("Battery settings (set to Unrestricted)", BUTTON, MUTED) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            },
            spaced(8),
        )
        root.addView(
            logScroll,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(16) },
        )
        setContentView(root)
    }

    private fun barInsets(insets: WindowInsets): Pair<Int, Int> =
        if (Build.VERSION.SDK_INT >= 30) {
            val i = insets.getInsets(WindowInsets.Type.systemBars())
            i.top to i.bottom
        } else {
            legacyInsets(insets)
        }

    @Suppress("DEPRECATION")
    private fun legacyInsets(insets: WindowInsets): Pair<Int, Int> =
        insets.systemWindowInsetTop to insets.systemWindowInsetBottom

    override fun onStart() {
        super.onStart()
        uiJob = CoroutineScope(Dispatchers.Main).launch {
            launch { Status.line.collect { showStatus(it) } }
            launch { Status.lines.collect { logView.text = it.joinToString("\n") } }
            launch {
                while (true) { // refresh once a second so the "s ago" values tick
                    renderReadings()
                    delay(1_000)
                }
            }
        }
    }

    override fun onStop() {
        uiJob?.cancel()
        super.onStop()
    }

    private fun showStatus(text: String) {
        val color = when {
            text.startsWith("connected") -> GREEN
            text.startsWith("error") || text.startsWith("no watch") -> DANGER_TEXT
            text == "stopped" -> MUTED
            else -> AMBER // scanning, connecting, reconnecting
        }
        statusView.text = "\u25CF  $text"
        statusView.setTextColor(color)
    }

    private fun renderReadings() {
        val hr = Live.heartRateReading()
        if (hr == null) {
            hrValue.text = "--"
            hrValue.setTextColor(MUTED)
            hrAge.text = "waiting for a reading"
        } else {
            hrValue.text = hr.first.toString()
            // Grey once it has gone quiet, so a stale number never looks live.
            hrValue.setTextColor(if (hr.second > 20) MUTED else HEART)
            hrAge.text = "bpm \u00B7 ${hr.second} s ago"
        }
        val steps = Live.stepsReading()
        if (steps == null) {
            stepsValue.text = "--"
            stepsValue.setTextColor(MUTED)
            stepsAge.text = "waiting for the watch"
        } else {
            stepsValue.text = String.format("%,d", steps.first)
            stepsValue.setTextColor(TEXT)
            stepsAge.text = "steps \u00B7 ${steps.second} s ago"
        }
    }

    private fun copyOutput() {
        val text = buildString {
            appendLine(Status.line.value)
            appendLine(Live.describe())
            appendLine()
            append(Status.lines.value.joinToString("\n"))
        }
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("watch6r output", text))
        Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
    }

    private fun startPressed() {
        Config.save(this, urlEdit.text.toString(), secretEdit.text.toString())
        val missing = buildList<String> {
            if (Build.VERSION.SDK_INT >= 31) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

        if (missing.isEmpty()) launchService() else requestPermissions(missing.toTypedArray(), REQUEST_PERMS)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_PERMS) return
        // Denying the notification permission is fine; denying Bluetooth is not.
        val btDenied = permissions.indices.any {
            permissions[it] != Manifest.permission.POST_NOTIFICATIONS &&
                grantResults[it] != PackageManager.PERMISSION_GRANTED
        }
        if (btDenied) Status.log("Bluetooth permission denied; cannot start") else launchService()
    }

    private fun launchService() {
        startForegroundService(Intent(this, WatchService::class.java))
    }

    private companion object {
        const val REQUEST_PERMS = 1

        const val BG = 0xFF0E1013.toInt()
        const val CARD = 0xFF181B20.toInt()
        const val FIELD = 0xFF1F232A.toInt()
        const val BUTTON = 0xFF262B33.toInt()
        const val TEXT = 0xFFECEFF4.toInt()
        const val MUTED = 0xFF8B93A1.toInt()
        const val GREEN = 0xFF2ECC71.toInt()
        const val Color_ON_GREEN = 0xFF07210F.toInt()
        const val AMBER = 0xFFF5B83D.toInt()
        const val HEART = 0xFFFF4D6D.toInt()
        const val DANGER = 0xFF5A2530.toInt()
        const val DANGER_TEXT = 0xFFFF6B6B.toInt()
    }
}
