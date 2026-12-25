package com.eyadmkv.watch6r

import android.app.Activity
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalDate
import java.time.format.DateTimeFormatter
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

class TodayScreen(a: Activity, u: Ui, db: HistoryDb, private val onStart: () -> Unit, private val onSettings: () -> Unit) : Screen(a, u, db) {
    override val title get() = Loc.t("Today")
    private lateinit var status: TextView; private lateinit var sub: TextView
    private lateinit var hrValue: TextView; private lateinit var hrAge: TextView; private lateinit var hrRange: TextView
    private lateinit var spark: Sparkline; private lateinit var ring: Ring
    private lateinit var dist: TextView; private lateinit var cal: TextView; private lateinit var bars: Bars
    private lateinit var startStop: android.widget.Button
    private var lastChart = Long.MIN_VALUE / 2

    override fun build(): View = column().apply {
        val head = LinearLayout(act).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(ui.text(title, 26f, Colors.TEXT, true), LinearLayout.LayoutParams(0, -2, 1f))
        status = ui.text("", 13f, Colors.TEXT2, true).apply { background = ui.rounded(Colors.FIELD, 20); setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(6)) }
        head.addView(status)
        head.addView(ui.gear { onSettings() })
        add(head, 0)
        val today = LocalDate.now()
        sub = ui.text(today.format(DateTimeFormatter.ofPattern(if (Loc.rtl) "EEEE d MMMM" else "EEEE d MMMM", Locale.getDefault())), 13f, Colors.MUTED)
        add(sub, 2)
        syncLine = ui.text("", 12f, Colors.MUTED); add(syncLine, 1)
        publishLine = ui.text("", 12f, Colors.MUTED); add(publishLine, 2)

        hrValue = ui.text("--", 44f, Colors.MUTED, true); hrAge = ui.text("", 13f, Colors.MUTED); hrRange = ui.text("", 12f, Colors.MUTED)
        spark = Sparkline(act)
        val hrRow = LinearLayout(act).apply { gravity = Gravity.BOTTOM; addView(hrValue); addView(hrAge.apply { setPadding(ui.dp(8), 0, 0, ui.dp(8)) }) }
        add(ui.card(ui.caps(Loc.t("Heart rate")), hrRow, spark.also { it.minimumHeight = ui.dp(70) }, hrRange), 14)
        (spark.parent as LinearLayout).let { (spark.layoutParams as LinearLayout.LayoutParams).height = ui.dp(70) }

        ring = Ring(act)
        dist = ui.text("--", 20f, Colors.TEXT, true); cal = ui.text("--", 20f, Colors.TEXT, true)
        val stepsCard = ui.card(ui.caps(Loc.t("Steps")), ring)
        (ring.layoutParams as LinearLayout.LayoutParams).height = ui.dp(140)
        val side = column().apply {
            addView(ui.card(ui.caps(Loc.t("Distance")), dist), ui.lp(0, weight = 0f))
            addView(ui.card(ui.caps(Loc.t("Calories")), cal), ui.lp(8))
        }
        add(ui.row(stepsCard, side), 12)

        bars = Bars(act)
        add(ui.card(ui.caps(Loc.t("Last 7 days · steps")), bars), 12)
        (bars.layoutParams as LinearLayout.LayoutParams).height = ui.dp(130)

        startStop = ui.pill(Loc.t("Start"), Colors.ACCENT, Colors.ON_ACCENT) { onStart() }
        add(ui.row(ui.ghost(Loc.t("Publish now")) { Commands.send(Cmd.PublishNow) }, startStop), 12)
    }

    private lateinit var publishLine: TextView
    private lateinit var syncLine: TextView

    override fun render(d: WatchData) {
        val running = d.connected || Status.line.value != "stopped"
        startStop.text = Loc.t(if (running) "Stop" else "Start")
        startStop.background = ui.rounded(if (running) Colors.DANGER else Colors.ACCENT, 14)
        startStop.setTextColor(if (running) Colors.DANGER_TEXT else Colors.ON_ACCENT)

        val line = Status.line.value
        val state = when {
            d.connected -> Loc.t("Connected")
            line == "stopped" -> Loc.t("stopped")
            line.startsWith("no watch") -> Loc.t("no watch")
            else -> line
        }
        status.text = "● " + state + (d.battery?.let { " · " + Loc.t("battery %d%%", it) } ?: "")
        status.setTextColor(when {
            d.connected -> Colors.ACCENT
            line.startsWith("error") || line.startsWith("no watch") -> Colors.DANGER_TEXT
            line == "stopped" -> Colors.MUTED
            else -> Colors.AMBER
        })
        // Numbers on this screen can be a night old, so say when the watch last answered.
        syncLine.text = if (d.lastSyncAtMs == 0L) Loc.t("Not synced yet")
        else Loc.t("Synced %s", Fmt.since(d.lastSyncAtMs))
        val push = if (d.lastPushAtMs == 0L) Loc.t("no push yet")
        else Loc.t(if (d.lastPushOk == true) "last push %s" else "push failed %s", Fmt.since(d.lastPushAtMs))
        publishLine.text = when {
            !Config.publishEnabled(act) -> Loc.t("Not publishing")
            Config.secret(act).isBlank() -> Loc.t("Add a secret to publish")
            else -> Loc.t("Publishing to %s · %s", Fmt.host(Config.url(act)), push)
        }

        if (d.hr == null) {
            hrValue.text = "--"; hrValue.setTextColor(Colors.MUTED)
            hrAge.text = if (d.connected) Loc.t("waiting for a reading") else ""
        } else {
            val age = (AppState.wallNow() - d.hrAtMs) / 1000
            hrValue.text = d.hr.toString()
            hrValue.setTextColor(if (age > 20) Colors.MUTED else Colors.HEART)
            hrAge.text = Loc.t("bpm") + " · " + Fmt.since(d.hrAtMs)
        }
        val nowMs = AppState.now()
        if (nowMs - lastChart > 15_000) {
            lastChart = nowMs
            val since = System.currentTimeMillis() / 1000 - 3600
            val pts = db.heartRateSince(since)
            spark.values = pts.map { it.bpm.toFloat() }
            spark.fixedMin = 40f; spark.fixedMax = 160f
            val day = db.heartRateSince(System.currentTimeMillis() / 1000 - 86_400)
            val rest = ChartMath.restingHr(day.map { it.ts to it.bpm })
            hrRange.text = when {
                rest != null -> Loc.t("Resting %d · last 24 h", rest)
                day.isEmpty() -> Loc.t("Collecting readings")
                else -> Loc.t("Collecting readings · %d so far", day.size)
            }
            val days = db.days(6).associateBy { it.day }
            val today = LocalDate.now()
            val list = (6 downTo 0).map { today.minusDays(it.toLong()) }
            bars.values = list.map { (if (it == today) d.steps ?: days[it]?.steps else days[it]?.steps)?.toFloat() ?: 0f }
            bars.labels = list.map { if (it == today) Loc.t("Today") else it.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault()) }
        }
        val goal = d.goal
        ring.centre = Fmt.steps(d.steps)
        ring.caption = if (goal != null) Loc.t("of %s", Fmt.steps(goal)) else Loc.t("steps")
        ring.progress = if (d.steps != null && goal != null && goal > 0) d.steps / goal.toFloat() else 0f
        dist.text = Fmt.distance(d.distanceM, Config.imperial(act))
        cal.text = d.calories?.let { "$it kcal" } ?: "--"
    }
}

class HistoryScreen(a: Activity, u: Ui, db: HistoryDb) : Screen(a, u, db) {
    override val title get() = Loc.t("History")
    private lateinit var body: LinearLayout
    private var last = Long.MIN_VALUE / 2
    override fun build(): View = column().apply {
        add(ui.text(title, 26f, Colors.TEXT, true), 0)
        add(ui.text(Loc.t("Everything the watch has sent, kept on this phone"), 13f, Colors.MUTED), 2)
        body = column(); add(body, 12)
    }

    override fun render(d: WatchData) {
        val now = AppState.now()
        if (now - last < 10_000) return
        last = now
        body.removeAllViews()
        fun card(vararg v: View) = body.addView(ui.card(*v), ui.lp(12))
        val imperial = Config.imperial(act)

        val since = System.currentTimeMillis() / 1000 - 86_400
        val hr = db.heartRateSince(since)
        val sp = Sparkline(act).apply { values = hr.map { it.bpm.toFloat() } }
        val stat = if (hr.isEmpty()) "" else Loc.t("min %d · avg %d · max %d", hr.minOf { it.bpm }, hr.map { it.bpm }.average().toInt(), hr.maxOf { it.bpm })
        card(ui.caps(Loc.t("Heart rate · last 24 h")), sp, ui.text(stat, 12f, Colors.MUTED))
        (sp.layoutParams as LinearLayout.LayoutParams).height = ui.dp(110)

        val days = db.days(14).reversed()
        val dayViews = days.map {
            ui.kv(it.day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault()) + " " + it.day.dayOfMonth,
                Loc.t("%s steps · %s · %d kcal", Fmt.steps(it.steps), Fmt.distance(it.distanceM, imperial), it.calories))
        }
        card(ui.caps(Loc.t("Daily activity")), *(if (dayViews.isEmpty()) arrayOf<View>(ui.text(Loc.t("Nothing stored yet. Days fill in as the app runs."), 13f, Colors.MUTED)) else dayViews.toTypedArray()))

        d.hourlyToday?.let { h ->
            val b = Bars(act).apply { values = h.buckets.map { it.toFloat() }; labels = h.buckets.indices.map { if (it % 4 == 0) it.toString() else "" } }
            card(ui.caps(Loc.t("Steps by bucket today")), b)
            (b.layoutParams as LinearLayout.LayoutParams).height = ui.dp(110)
        }

        fun nightViews(day: LocalDate, label: String): List<View> {
            val st = db.sleep(day)
            if (st.isEmpty()) return listOf(ui.kv(Loc.t(label), Loc.t("No sleep recorded")))
            val segs = st.mapIndexed { i, s ->
                val next = st.getOrNull(i + 1)
                val mins = if (next == null) 30f else {
                    val m = ((next.hour * 60 + next.minute) - (s.hour * 60 + s.minute) + 1440) % 1440
                    m.toFloat().coerceIn(1f, 240f)
                }
                s.code to mins
            }
            val bar = StageBar(act).apply { segments = segs; minimumHeight = ui.dp(14) }
            return listOf<View>(
                ui.kv(Loc.t(label), Loc.t("%d stages", st.size)),
                bar.apply { layoutParams = ui.lp(6, h = ui.dp(14)) },
            ) + st.map { ui.kv("   " + it.name, Fmt.hm(it.hour, it.minute)) }
        }
        // The band has never returned sleep stages, so the card only exists when there is a night
        // to draw. An empty Sleep card is a diagnostic, not information.
        val lastNight = LocalDate.now(); val nightBefore = lastNight.minusDays(1)
        if (db.sleep(lastNight).isNotEmpty() || db.sleep(nightBefore).isNotEmpty()) {
            card(ui.caps(Loc.t("Sleep")), *(nightViews(lastNight, "Last night") + nightViews(nightBefore, "Night before")).toTypedArray())
        }

        val w = db.workouts(10)
        card(ui.caps(Loc.t("Workouts")), *(if (w.isEmpty()) listOf<View>(ui.text(Loc.t("No workouts from the watch yet."), 13f, Colors.MUTED)) else w.map {
            ui.kv(it.name, "${Decoders.workoutLocal(it.startEpoch).toLocalDate()} · ${it.steps} · ${it.calories} kcal")
        }).toTypedArray())
    }
}

class WatchScreen(a: Activity, u: Ui, db: HistoryDb) : Screen(a, u, db) {
    override val title get() = Loc.t("Watch")
    private lateinit var body: LinearLayout
    private var last = Long.MIN_VALUE / 2
    private var lastKey = ""
    override fun build(): View = column().apply { add(ui.text(title, 26f, Colors.TEXT, true), 0); body = column(); add(body, 12) }

    override fun render(d: WatchData) {
        val key = d.hashCode().toString() + Config.alertGoal(act) + Config.alertBattery(act) + Config.alertDisconnect(act) + Loc.lang
        val now = AppState.now()
        if (key == lastKey && now - last < 30_000) return
        lastKey = key; last = now
        body.removeAllViews()
        fun card(vararg v: View) = body.addView(ui.card(*v), ui.lp(12))

        val batt = db.batterySince(System.currentTimeMillis() / 1000 - 14 * 86_400)
        val sp = Sparkline(act).apply { values = batt.map { it.bpm.toFloat() }; color = Colors.ACCENT; fixedMin = 0f; fixedMax = 100f }
        val left = ChartMath.daysLeft(batt.map { it.ts to it.bpm })
        val big = ui.text(d.battery?.let { "$it%" } ?: "--", 40f, Colors.ACCENT, true).apply { gravity = Gravity.CENTER }
        card(ui.caps(Loc.t("Battery")), big, sp,
            ui.text(left?.let { Loc.t("~%s left at this rate", Loc.days(it.toInt())) } ?: Loc.t("estimate needs a few readings"), 12f, Colors.MUTED).apply { gravity = Gravity.CENTER })
        (sp.layoutParams as LinearLayout.LayoutParams).height = ui.dp(60)

        val s = d.settings
        fun v(x: String?) = x ?: "--"
        fun yn(x: Boolean?) = when (x) { true -> Loc.t("on"); false -> Loc.t("off"); null -> "--" }
        card(ui.caps(Loc.t("Device")),
            ui.kv(Loc.t("Name"), v(d.watchName)), ui.kv(Loc.t("Manufacturer"), v(d.manufacturer)),
            ui.kv(Loc.t("Firmware"), v(d.firmware)), ui.kv(Loc.t("Software"), v(d.software)),
            ui.kv(Loc.t("Step goal"), Fmt.steps(d.goal)), ui.kv(Loc.t("Units"), Loc.t(v(s.units))), ui.kv(Loc.t("Time format"), Loc.t(v(s.timeFormat))),
            ui.kv(Loc.t("Language"), Loc.t(v(s.language?.current))), ui.kv(Loc.t("Dominant hand"), Loc.t(v(s.dominantHand))), ui.kv(Loc.t("Version"), v(s.deviceVersion)))
        card(ui.caps(Loc.t("Watch settings")),
            ui.kv(Loc.t("Quick view"), yn(s.quickView)), ui.kv(Loc.t("Sedentary reminder"), yn(s.sedentaryReminder)), ui.kv(Loc.t("Breathing light"), yn(s.breathingLight)),
            ui.kv(Loc.t("Do not disturb"), s.dnd?.let { Fmt.hm(it.startHour, it.startMinute) + "-" + Fmt.hm(it.endHour, it.endMinute) } ?: "--"),
            ui.kv(Loc.t("Move reminder"), s.moveReminder?.let { Loc.t("every %d min, %d steps, %s-%s", it.periodMin, it.steps, Fmt.hm(it.startHour, it.startMinute), Fmt.hm(it.endHour, it.endMinute)) } ?: "--"),
            ui.kv(Loc.t("Alarms"), s.alarms?.let { a -> if (a.isEmpty()) Loc.t("none") else a.joinToString { x -> Fmt.hm(x.hour, x.minute) + if (x.enabled) "" else " (" + Loc.t("off") + ")" } } ?: Loc.t("no answer")))
        card(ui.caps(Loc.t("Alerts")),
            ui.toggle(Loc.t("Goal reached"), Config.alertGoal(act)) { Config.setAlertGoal(act, it) },
            ui.toggle(Loc.t("Battery below 15%"), Config.alertBattery(act)) { Config.setAlertBattery(act, it) },
            ui.toggle(Loc.t("Watch disconnected > 10 min"), Config.alertDisconnect(act)) { Config.setAlertDisconnect(act, it) })

        val msg = ui.field(Loc.t("Text to show on the watch (ASCII, max 120)"), "")
        card(ui.caps(Loc.t("Tools")), msg,
            ui.row(ui.ghost(Loc.t("Send text to watch")) { Commands.send(Cmd.SendText(msg.text.toString())); msg.setText("") }, ui.ghost(Loc.t("Find my watch")) { Commands.send(Cmd.PingWatch) }),
            ui.row(ui.ghost(if (d.syncing) Loc.t("Syncing...") else Loc.t("Sync now")) { Commands.send(Cmd.SyncNow) },
                ui.ghost(if (d.findingPhone) Loc.t("Stop ringing") else Loc.t("Ring this phone")) { Commands.send(if (d.findingPhone) Cmd.StopFindPhone else Cmd.RingPhone) }),
            ui.text(Loc.t("The watch does not confirm it showed the text."), 11f, Colors.MUTED))
    }
}
