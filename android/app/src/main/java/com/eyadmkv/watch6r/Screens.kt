package com.eyadmkv.watch6r

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/** One tab. build() creates the views once, render() refreshes them from the latest data (called ~1 Hz). */
abstract class Screen(val act: Activity, val ui: Ui, val db: HistoryDb) {
    abstract val title: String
    abstract fun build(): View
    abstract fun render(d: WatchData)
    protected fun column() = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    protected fun LinearLayout.add(v: View, top: Int = 12) = addView(v, ui.lp(top))
}

class TodayScreen(a: Activity, u: Ui, db: HistoryDb, private val onStart: () -> Unit) : Screen(a, u, db) {
    override val title = "Today"
    private lateinit var status: TextView; private lateinit var sub: TextView
    private lateinit var hrValue: TextView; private lateinit var hrAge: TextView; private lateinit var hrRange: TextView
    private lateinit var spark: Sparkline; private lateinit var ring: Ring
    private lateinit var dist: TextView; private lateinit var cal: TextView; private lateinit var bars: Bars
    private lateinit var startStop: android.widget.Button
    private var lastChart = Long.MIN_VALUE / 2

    override fun build(): View = column().apply {
        val head = LinearLayout(act).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
        head.addView(ui.text("Watch 6R", 26f, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
        status = ui.text("", 13f).apply { background = ui.rounded(Colors.CARD, 20); setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(6)) }
        head.addView(status)
        add(head, 0)
        sub = ui.text("", 12f, Colors.MUTED); add(sub, 4)

        hrValue = ui.text("--", 44f, Colors.MUTED, true); hrAge = ui.text("", 13f, Colors.MUTED); hrRange = ui.text("", 12f, Colors.MUTED)
        spark = Sparkline(act)
        val hrRow = LinearLayout(act).apply { gravity = android.view.Gravity.BOTTOM; addView(hrValue); addView(hrAge.apply { setPadding(ui.dp(8), 0, 0, ui.dp(8)) }) }
        add(ui.card(ui.caps("Heart rate"), hrRow, spark.also { it.minimumHeight = ui.dp(70) }, hrRange), 14)
        (spark.parent as LinearLayout).let { (spark.layoutParams as LinearLayout.LayoutParams).height = ui.dp(70) }

        ring = Ring(act)
        dist = ui.text("--", 20f, bold = true); cal = ui.text("--", 20f, bold = true)
        val stepsCard = ui.card(ui.caps("Steps"), ring)
        (ring.layoutParams as LinearLayout.LayoutParams).height = ui.dp(140)
        val side = column().apply {
            addView(ui.card(ui.caps("Distance"), dist), ui.lp(0, weight = 0f))
            addView(ui.card(ui.caps("Calories"), cal), ui.lp(8))
        }
        add(ui.row(stepsCard, side), 12)

        bars = Bars(act)
        add(ui.card(ui.caps("Last 7 days \u00B7 steps"), bars), 12)
        (bars.layoutParams as LinearLayout.LayoutParams).height = ui.dp(130)

        startStop = ui.pill("Start", Colors.GREEN, Colors.ON_GREEN) { onStart() }
        add(ui.row(ui.pill("Publish now") { Commands.send(Cmd.PublishNow) }, startStop), 12)
    }

    override fun render(d: WatchData) {
        val running = d.connected || Status.line.value != "stopped"
        startStop.text = if (running) "Stop" else "Start"
        startStop.background = ui.rounded(if (running) Colors.DANGER else Colors.GREEN, 14)
        startStop.setTextColor(if (running) Colors.DANGER_TEXT else Colors.ON_GREEN)

        val line = Status.line.value
        status.text = "\u25CF " + if (d.connected) "Connected" + (d.battery?.let { " \u00B7 battery $it%" } ?: "") else line
        status.setTextColor(when { d.connected -> Colors.GREEN; line.startsWith("error") || line.startsWith("no watch") -> Colors.DANGER_TEXT; line == "stopped" -> Colors.MUTED; else -> Colors.AMBER })
        val push = if (d.lastPushAtMs == 0L) "no push yet" else (if (d.lastPushOk == true) "last push " else "push failed ") + Fmt.age((AppState.now() - d.lastPushAtMs) / 1000)
        sub.text = if (Config.publishEnabled(act) && Config.secret(act).isNotBlank()) "Publishing to ${Fmt.host(Config.url(act))} \u00B7 $push" else "Not publishing (off or no secret set)"

        if (d.hr == null) { hrValue.text = "--"; hrValue.setTextColor(Colors.MUTED); hrAge.text = if (d.connected) "waiting for a reading" else "" }
        else {
            val age = (AppState.now() - d.hrAtMs) / 1000
            hrValue.text = d.hr.toString(); hrValue.setTextColor(if (age > 20) Colors.MUTED else Colors.HEART); hrAge.text = "bpm \u00B7 ${Fmt.age(age)}"
        }
        val nowMs = AppState.now()
        if (nowMs - lastChart > 15_000) {
            lastChart = nowMs
            val since = System.currentTimeMillis() / 1000 - 3600
            val pts = db.heartRateSince(since)
            spark.values = pts.map { it.bpm.toFloat() }
            hrRange.text = if (pts.isEmpty()) "Last hour" else "Last hour   min ${pts.minOf { it.bpm }} \u00B7 avg ${pts.map { it.bpm }.average().toInt()} \u00B7 max ${pts.maxOf { it.bpm }}"
            val days = db.days(6).associateBy { it.day }
            val today = LocalDate.now()
            val list = (6 downTo 0).map { today.minusDays(it.toLong()) }
            bars.values = list.map { (if (it == today) d.steps ?: days[it]?.steps else days[it]?.steps)?.toFloat() ?: 0f }
            bars.labels = list.map { if (it == today) "Today" else it.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault()) }
        }
        val goal = d.goal
        ring.centre = Fmt.steps(d.steps)
        ring.caption = if (goal != null) "of ${Fmt.steps(goal)}" else "steps"
        ring.progress = if (d.steps != null && goal != null && goal > 0) d.steps / goal.toFloat() else 0f
        dist.text = Fmt.km(d.distanceM)
        cal.text = d.calories?.let { "$it kcal" } ?: "--"
    }
}

class HistoryScreen(a: Activity, u: Ui, db: HistoryDb) : Screen(a, u, db) {
    override val title = "History"
    private lateinit var body: LinearLayout
    private var last = Long.MIN_VALUE / 2
    override fun build(): View = column().apply { add(ui.text("History", 26f, bold = true), 0); body = column(); add(body, 12) }

    override fun render(d: WatchData) {
        val now = AppState.now()
        if (now - last < 10_000) return
        last = now
        body.removeAllViews()
        fun card(vararg v: View) = body.addView(ui.card(*v), ui.lp(12))

        val since = System.currentTimeMillis() / 1000 - 86_400
        val hr = db.heartRateSince(since)
        val sp = Sparkline(act).apply { values = hr.map { it.bpm.toFloat() } }
        val stat = if (hr.isEmpty()) "" else "min ${hr.minOf { it.bpm }} \u00B7 avg ${hr.map { it.bpm }.average().toInt()} \u00B7 max ${hr.maxOf { it.bpm }}"
        card(ui.caps("Heart rate \u00B7 last 24 h"), sp, ui.text(stat, 12f, Colors.MUTED))
        (sp.layoutParams as LinearLayout.LayoutParams).height = ui.dp(110)

        val days = db.days(14).reversed()
        val dayViews = days.map { ui.kv(it.day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault()) + " " + it.day.dayOfMonth, "${Fmt.steps(it.steps)} steps \u00B7 ${Fmt.km(it.distanceM)} \u00B7 ${it.calories} kcal") }
        card(ui.caps("Daily activity"), *(if (dayViews.isEmpty()) arrayOf<View>(ui.text("Nothing stored yet. Days fill in as the app runs.", 13f, Colors.MUTED)) else dayViews.toTypedArray()))

        d.hourlyToday?.let { h ->
            val b = Bars(act).apply { values = h.buckets.map { it.toFloat() }; labels = h.buckets.indices.map { if (it % 4 == 0) it.toString() else "" } }
            card(ui.caps("Steps by bucket today (provisional)"), b)
            (b.layoutParams as LinearLayout.LayoutParams).height = ui.dp(110)
        }

        fun sleepViews(day: LocalDate, label: String): List<View> {
            val st = db.sleep(day)
            return if (st.isEmpty()) listOf(ui.kv(label, "no data from the watch")) else listOf(ui.kv(label, "${st.size} stages")) + st.map { ui.kv("   ${it.name}", Fmt.hm(it.hour, it.minute)) }
        }
        card(ui.caps("Sleep"), *(sleepViews(LocalDate.now(), "Last night") + sleepViews(LocalDate.now().minusDays(1), "Night before")).toTypedArray())

        val w = db.workouts(10)
        card(ui.caps("Workouts (provisional times)"), *(if (w.isEmpty()) listOf<View>(ui.text("No workouts from the watch yet.", 13f, Colors.MUTED)) else w.map {
            ui.kv(it.name, "${Decoders.workoutLocal(it.startEpoch).toLocalDate()} \u00B7 ${it.steps} steps \u00B7 ${it.calories} kcal")
        }).toTypedArray())
    }
}

class WatchScreen(a: Activity, u: Ui, db: HistoryDb) : Screen(a, u, db) {
    override val title = "Watch"
    private lateinit var body: LinearLayout
    private var last = Long.MIN_VALUE / 2
    private var lastKey = ""
    override fun build(): View = column().apply { add(ui.text("Watch", 26f, bold = true), 0); body = column(); add(body, 12) }

    override fun render(d: WatchData) {
        val key = d.hashCode().toString() + Config.alertGoal(act) + Config.alertBattery(act) + Config.alertDisconnect(act)
        val now = AppState.now()
        if (key == lastKey && now - last < 30_000) return
        lastKey = key; last = now
        body.removeAllViews()
        fun card(vararg v: View) = body.addView(ui.card(*v), ui.lp(12))

        val batt = db.batterySince(System.currentTimeMillis() / 1000 - 14 * 86_400)
        val sp = Sparkline(act).apply { values = batt.map { it.bpm.toFloat() }; color = Colors.GREEN; fixedMin = 0f; fixedMax = 100f }
        val left = ChartMath.daysLeft(batt.map { it.ts to it.bpm })
        val big = ui.text(d.battery?.let { "$it%" } ?: "--", 40f, Colors.GREEN, true).apply { gravity = android.view.Gravity.CENTER }
        card(ui.caps("Battery"), big, sp, ui.text(left?.let { "~${"%.0f".format(it)} days left at this rate" } ?: "estimate needs a few readings", 12f, Colors.MUTED).apply { gravity = android.view.Gravity.CENTER })
        (sp.layoutParams as LinearLayout.LayoutParams).height = ui.dp(60)

        val s = d.settings
        fun v(x: String?) = x ?: "--"
        fun yn(x: Boolean?) = when (x) { true -> "on"; false -> "off"; null -> "--" }
        card(ui.caps("Device"),
            ui.kv("Name", v(d.watchName)), ui.kv("Manufacturer", v(d.manufacturer)),
            ui.kv("Firmware", v(d.firmware)), ui.kv("Software", v(d.software)),
            ui.kv("Step goal", Fmt.steps(d.goal)), ui.kv("Units", v(s.units)), ui.kv("Time format", v(s.timeFormat)),
            ui.kv("Language", v(s.language?.current)), ui.kv("Dominant hand", v(s.dominantHand)), ui.kv("Version", v(s.deviceVersion)))
        card(ui.caps("Watch settings"),
            ui.kv("Quick view", yn(s.quickView)), ui.kv("Sedentary reminder", yn(s.sedentaryReminder)), ui.kv("Breathing light", yn(s.breathingLight)),
            ui.kv("Do not disturb", s.dnd?.let { Fmt.hm(it.startHour, it.startMinute) + "-" + Fmt.hm(it.endHour, it.endMinute) } ?: "--"),
            ui.kv("Move reminder (provisional)", s.moveReminder?.let { "every ${it.periodMin} min, ${it.steps} steps, ${Fmt.hm(it.startHour, it.startMinute)}-${Fmt.hm(it.endHour, it.endMinute)}" } ?: "--"),
            ui.kv("Alarms", s.alarms?.let { if (it.isEmpty()) "none" else it.joinToString { a -> Fmt.hm(a.hour, a.minute) + if (a.enabled) "" else " (off)" } } ?: "no answer"))
        card(ui.caps("Alerts"),
            ui.toggle("Goal reached", Config.alertGoal(act)) { Config.setAlertGoal(act, it) },
            ui.toggle("Battery below 15%", Config.alertBattery(act)) { Config.setAlertBattery(act, it) },
            ui.toggle("Watch disconnected > 10 min", Config.alertDisconnect(act)) { Config.setAlertDisconnect(act, it) })

        val msg = ui.field("Text to show on the watch (ASCII, max 120)", "")
        card(ui.caps("Tools"), msg,
            ui.row(ui.pill("Send text to watch") { Commands.send(Cmd.SendText(msg.text.toString())); msg.setText("") }, ui.pill("Find my watch") { Commands.send(Cmd.PingWatch) }).also { (it.layoutParams as? LinearLayout.LayoutParams) },
            ui.row(ui.pill(if (d.syncing) "Syncing..." else "Sync now") { Commands.send(Cmd.SyncNow) }, ui.pill(if (d.findingPhone) "Stop ringing" else "Ring this phone") { Commands.send(if (d.findingPhone) Cmd.StopFindPhone else Cmd.RingPhone) }),
            ui.text("Texts and Find my watch write a notification to the watch. The watch does not confirm that it displayed it.", 11f, Colors.MUTED))
    }
}

class SettingsScreen(a: Activity, u: Ui, db: HistoryDb, private val onSaveRestart: () -> Unit) : Screen(a, u, db) {
    override val title = "Settings"
    private lateinit var logView: TextView
    private val intervals = intArrayOf(1, 3, 5, 10, 30)
    override fun build(): View = column().apply {
        add(ui.text("Settings", 26f, bold = true), 0)
        val url = ui.field("Endpoint URL", Config.url(act), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val hasSecret = Config.secret(act).isNotBlank()
        val secret = ui.field("New secret (same as bridge/public_secret.txt)", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD).apply { visibility = if (hasSecret) View.GONE else View.VISIBLE }
        val secretRow = ui.kv("Secret", if (hasSecret) "saved, encrypted" else "not set", Colors.MUTED)
        val replace = ui.pill(if (hasSecret) "Replace secret" else "Save settings") { if (secret.visibility == View.GONE) secret.visibility = View.VISIBLE else commit(url, secret) }
        add(ui.card(ui.caps("Publishing"), ui.toggle("Publish to website", Config.publishEnabled(act)) { Config.setPublishEnabled(act, it); onSaveRestart() },
            ui.text("Endpoint", 12f, Colors.MUTED), url, secretRow, secret, replace,
            ui.text("The secret is stored encrypted with the Android Keystore and is never shown again.", 11f, Colors.MUTED)))

        val stepBtn = ui.pill("Step refresh: every ${Config.stepIntervalS(act)} s") {}
        stepBtn.setOnClickListener {
            val cur = Config.stepIntervalS(act)
            val next = intervals.firstOrNull { it > cur } ?: intervals.first()
            Config.setStepIntervalS(act, next); stepBtn.text = "Step refresh: every $next s"
        }
        add(ui.card(ui.caps("Live"),
            ui.toggle("Keep heart-rate sensor running", Config.keepHeartRate(act)) { Config.setKeepHeartRate(act, it) },
            ui.toggle("Pause heart rate when battery < 20%", Config.hrBatteryGuard(act)) { Config.setHrBatteryGuard(act, it) },
            stepBtn,
            ui.toggle("Start when phone boots", Config.startOnBoot(act)) { Config.setStartOnBoot(act, it) },
            ui.toggle("Watch buttons control phone media", Config.mediaKeys(act)) { Config.setMediaKeys(act, it) }))

        val ignoring = (act.getSystemService(android.content.Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(act.packageName)
        add(ui.card(ui.caps("Watch"), ui.kv("Battery optimisation", if (ignoring) "Unrestricted \u2713" else "Restricted", if (ignoring) Colors.GREEN else Colors.AMBER),
            ui.pill("Battery settings") { act.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }))

        logView = ui.text("", 11f, Colors.MUTED).apply { typeface = android.graphics.Typeface.MONOSPACE }
        add(ui.card(ui.caps("Data"), ui.text("History stays on this phone only. Only live heart rate and steps are published.", 12f, Colors.MUTED),
            ui.row(ui.pill("Copy output") { copyOutput() }, ui.pill("Clear history", Colors.DANGER, Colors.DANGER_TEXT) { db.clearAll(); Status.log("history cleared") })))
        add(ui.card(ui.caps("Diagnostics"), logView))
    }

    private fun commit(url: android.widget.EditText, secret: android.widget.EditText) {
        Config.setUrl(act, url.text.toString())
        if (secret.text.isNotBlank()) Config.setSecret(act, secret.text.toString())
        secret.setText(""); secret.visibility = View.GONE
        Status.log("settings saved"); onSaveRestart()
    }

    private fun copyOutput() {
        val text = Status.line.value + "\n" + Status.lines.value.joinToString("\n")
        (act.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("watch6r output", text))
        android.widget.Toast.makeText(act, "Copied", android.widget.Toast.LENGTH_SHORT).show()
    }

    override fun render(d: WatchData) { logView.text = Status.lines.value.takeLast(25).joinToString("\n") }
}
