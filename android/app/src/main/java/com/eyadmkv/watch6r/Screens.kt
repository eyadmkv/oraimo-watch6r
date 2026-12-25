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

class TodayScreen(a: Activity, u: Ui, db: HistoryDb, private val openHistory: (String) -> Unit) : Screen(a, u, db) {
    override val title = Loc.t("Today")
    private lateinit var ring: Ring; private lateinit var live: TextView; private lateinit var extra: TextView
    private lateinit var sync: TextView
    private lateinit var hr: TextView; private lateinit var range: TextView; private lateinit var spark: Sparkline
    private lateinit var sleepCard: View; private lateinit var sleepTotal: TextView; private lateinit var sleepStages: TextView
    private lateinit var spo2Card: View; private lateinit var spo2Value: TextView; private lateinit var spo2Sub: TextView
    private lateinit var stressCard: View; private lateinit var stressValue: TextView; private lateinit var stressSub: TextView
    private lateinit var workoutCard: View; private lateinit var workoutValue: TextView; private lateinit var workoutSub: TextView
    private var lastRead = Long.MIN_VALUE / 2

    private fun label(s: String, color: Int) = ui.text("$s  \u203A", 15f, color, true)

    override fun build(): View = column().apply {
        // Weighted in both directions: the title takes what is left after the pill and its own
        // margin, so Arabic (title leading, pill trailing) cannot put the pill over the title.
        val head = LinearLayout(act).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
        val headTitle = ui.text(Loc.t("Today"), 34f, bold = true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        head.addView(headTitle, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = ui.dp(12) })

        add(head, 0)
        add(ui.text(LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("EEEE d MMMM", Fmt.dateLocale())), 14f, Colors.MUTED), 0)
        sync = ui.text("", 13f, Colors.MUTED); add(sync, 2)

        ring = Ring(act); ring.accent = Colors.GREEN
        extra = ui.text("", 17f, bold = true); live = ui.text("", 13f, Colors.MUTED)
        val steps = ui.card(label(Loc.t("Steps"), Colors.GREEN), ring, extra, live)
        ring.layoutParams.height = ui.dp(180)
        steps.setOnClickListener { openHistory("steps") }
        add(steps, 16)

        hr = ui.text("--", 44f, bold = true); spark = Sparkline(act); range = ui.text("", 13f, Colors.MUTED)
        val heart = ui.card(label(Loc.t("Heart rate"), Colors.HEART), hr, spark, range)
        spark.layoutParams.height = ui.dp(80)
        heart.setOnClickListener { openHistory("heart") }
        add(heart)

        sleepTotal = ui.text("", 34f, bold = true); sleepStages = ui.text("", 14f, Colors.MUTED)
        sleepCard = ui.card(label(Loc.t("Sleep"), Colors.SLEEP), sleepTotal, sleepStages)
        sleepCard.setOnClickListener { openHistory("sleep") }
        sleepCard.visibility = View.GONE
        add(sleepCard)

        // Step 7 cards. Each is built once and hidden; render() shows it only when the band has sent
        // a real value, so a watch that answers none of these leaves Today exactly as it was.
        spo2Value = ui.text("", 34f, bold = true).apply { textDirection = View.TEXT_DIRECTION_LOCALE }
        spo2Sub = ui.text("", 14f, Colors.MUTED)
        spo2Card = ui.card(ui.text(Loc.t("Blood oxygen"), 13f, Colors.OXYGEN, true), spo2Value, spo2Sub)
        spo2Card.visibility = View.GONE
        add(spo2Card)

        stressValue = ui.text("", 34f, bold = true).apply { textDirection = View.TEXT_DIRECTION_LOCALE }
        stressSub = ui.text("", 14f, Colors.MUTED)
        stressCard = ui.card(ui.text(Loc.t("Stress"), 13f, Colors.STRESS, true), stressValue, stressSub)
        stressCard.visibility = View.GONE
        add(stressCard)

        workoutValue = ui.text("", 34f, bold = true).apply { textDirection = View.TEXT_DIRECTION_LOCALE }
        workoutSub = ui.text("", 14f, Colors.MUTED)
        workoutCard = ui.card(ui.text(Loc.t("Workouts"), 13f, Colors.GREEN, true), workoutValue, workoutSub)
        workoutCard.visibility = View.GONE
        add(workoutCard)
    }

    private fun hm(min: Int) = Loc.t("%d h %d m", min / 60, min % 60)

    override fun render(d: WatchData) {
        val goal = d.goal
        ring.centre = Fmt.steps(d.steps)
        ring.caption = if (goal != null) Loc.t("of %s steps", Fmt.steps(goal)) else Loc.t("steps")
        ring.progress = if (d.steps != null && goal != null && goal > 0) d.steps / goal.toFloat() else 0f
        ring.invalidate()
        extra.text = Loc.t("%s   \u00B7   %s", Fmt.km(d.distanceM), d.calories?.let { Loc.t("%d kcal", it) } ?: Loc.t("-- kcal"))
        sync.text = if (d.lastSyncAtMs == 0L) Loc.t("Not synced yet") else Loc.t("Synced %s", Fmt.since(d.lastSyncAtMs))
        val shared = if (Config.publishEnabled(act) && Config.secret(act).isNotBlank()) "\n" + Loc.t("Shared to %s", Fmt.host(Config.url(act))) else ""
        live.text = (if (d.connected) Loc.t("\u25CF Live") else Loc.t("Not connected. Open the Watch tab to connect.")) + shared
        live.setTextColor(if (d.connected) Colors.GREEN else Colors.AMBER)
        // One state at a time: with no reading there is no number to show, and the card says so once.
        hr.visibility = if (d.hr == null) View.GONE else View.VISIBLE
        hr.text = d.hr?.let { Loc.t("%d bpm", it) } ?: ""
        hr.setTextColor(if (AppState.now() - d.hrAtMs > 20_000) Colors.MUTED else Colors.TEXT)

        if (AppState.now() - lastRead < 15_000) return
        lastRead = AppState.now()
        val pts = db.heartRateSince(System.currentTimeMillis() / 1000 - 3600)
        spark.values = pts.map { it.bpm.toFloat() }
        // No points means no chart: an empty plot with its own "no data yet" under the number said
        // the same thing three times, and one of the three contradicted the others.
        spark.visibility = if (pts.isEmpty()) View.GONE else View.VISIBLE
        // A baseline, not an hour of noise: the resting rate once there is a day behind it.
        val day = db.heartRateSince(System.currentTimeMillis() / 1000 - 86_400)
        val rest = ChartMath.restingHr(day.map { it.ts to it.bpm })
        range.text = when {
            d.hr == null && day.isEmpty() -> Loc.t("No reading yet \u00b7 collecting")
            rest != null -> Loc.t("Resting %d \u00b7 last 24 h", rest)
            day.isEmpty() -> Loc.t("Collecting readings")
            else -> Loc.t("Collecting readings \u00b7 %d so far", day.size)
        }
        spark.fixedMin = 40f; spark.fixedMax = 160f

        val st = db.sleep(LocalDate.now())
        val spans = st.zipWithNext { a, b -> a.name to ((b.hour * 60 + b.minute) - (a.hour * 60 + a.minute) + 1440) % 1440 }
        sleepCard.visibility = if (spans.isEmpty()) View.GONE else View.VISIBLE
        sleepTotal.text = hm(spans.filter { it.first != "sober" }.sumOf { it.second })
        sleepStages.text = spans.groupBy { it.first }.entries.joinToString("\n") { (name, v) ->
            Loc.sleepStage(name) + ": " + hm(v.sumOf { it.second })
        }

        // Step 7: only what the band actually sent. No card, no placeholder, no "no data" row.
        val midnight = LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()

        val oxygen = db.spo2Since(midnight)
        spo2Card.visibility = if (oxygen.isEmpty()) View.GONE else View.VISIBLE
        if (oxygen.isNotEmpty()) {
            val last = oxygen.last()
            spo2Value.text = Loc.t("%d%%", last.percent)
            spo2Sub.text = Loc.t("Lowest %d%% today", oxygen.minOf { it.percent }) + " \u00B7 " +
                Loc.t("measured %s", Fmt.since(last.atMs))
        }

        val strain = db.stressSince(midnight)
        stressCard.visibility = if (strain.isEmpty()) View.GONE else View.VISIBLE
        if (strain.isNotEmpty()) {
            val last = strain.last()
            stressValue.text = last.score.toString()
            stressSub.text = stressWord(last.score) + " \u00B7 " + Loc.t("measured %s", Fmt.since(last.atMs))
        }

        val workouts = db.workouts(20)
        val todays = workouts.filter { Decoders.watchLocal(it.startEpoch).toLocalDate() == LocalDate.now() }
        val pick = todays.firstOrNull() ?: workouts.firstOrNull()
        workoutCard.visibility = if (pick == null) View.GONE else View.VISIBLE
        if (pick != null) {
            workoutValue.text = when {
                todays.size == 1 -> Loc.t("1 workout")
                todays.isNotEmpty() -> Loc.t("%d workouts", todays.size)
                else -> Loc.workout(pick.name)
            }
            val at = Decoders.watchLocal(pick.startEpoch)
            val bits = ArrayList<String>()
            if (todays.isNotEmpty()) bits += Loc.workout(pick.name)
            val seconds = (pick.endEpoch - pick.startEpoch).takeIf { it > 0 } ?: pick.validSeconds.toLong()
            if (seconds > 0) bits += Loc.t("%d min", (seconds / 60).toInt())
            if (pick.distanceM > 0) bits += Fmt.km(pick.distanceM.toInt())
            bits += Fmt.hm(at.hour, at.minute) + if (at.toLocalDate() == LocalDate.now()) ""
                else " " + at.format(java.time.format.DateTimeFormatter.ofPattern("d MMM", Fmt.dateLocale()))
            workoutSub.text = bits.joinToString(" \u00B7 ")
        }
    }
}

class HistoryScreen(a: Activity, u: Ui, db: HistoryDb) : Screen(a, u, db) {
    override val title = Loc.t("History")
    private lateinit var body: LinearLayout
    private var last = Long.MIN_VALUE / 2
    override fun build(): View = column().apply { add(ui.text(Loc.t("History"), 34f, bold = true), 0); body = column(); add(body, 12) }

    override fun render(d: WatchData) {
        val now = AppState.now()
        if (now - last < 10_000) return
        last = now
        body.removeAllViews()
        fun card(vararg v: View) = body.addView(ui.card(*v), ui.lp(12))

        val week = db.days(7).associateBy { it.day }
        val dates = (6 downTo 0).map { LocalDate.now().minusDays(it.toLong()) }
        val wb = Bars(act).apply {
            values = dates.map { (if (it == LocalDate.now()) d.steps ?: week[it]?.steps else week[it]?.steps)?.toFloat() ?: 0f }
            labels = dates.map { it.dayOfWeek.getDisplayName(TextStyle.SHORT, Fmt.dateLocale()) }
        }
        card(ui.caps("Steps \u00B7 last 7 days"), wb)
        body.getChildAt(body.childCount - 1).tag = "steps"
        wb.layoutParams.height = ui.dp(130)

        val since = System.currentTimeMillis() / 1000 - 86_400
        val hr = db.heartRateSince(since)
        val sp = Sparkline(act).apply { values = hr.map { it.bpm.toFloat() } }
        val stat = if (hr.isEmpty()) "" else "min ${hr.minOf { it.bpm }} \u00B7 avg ${hr.map { it.bpm }.average().toInt()} \u00B7 max ${hr.maxOf { it.bpm }}"
        card(ui.caps("Heart rate \u00B7 last 24 h"), sp, ui.text(stat, 12f, Colors.MUTED))
        body.getChildAt(body.childCount - 1).tag = "heart"
        (sp.layoutParams as LinearLayout.LayoutParams).height = ui.dp(110)

        val days = db.days(14).reversed()
        val dayViews = days.map { ui.kv(it.day.dayOfWeek.getDisplayName(TextStyle.SHORT, Fmt.dateLocale()) + " " + it.day.dayOfMonth, Loc.t("%s steps \u00B7 %s \u00B7 %d kcal", Fmt.steps(it.steps), Fmt.km(it.distanceM), it.calories)) }
        card(ui.caps(Loc.t("Daily activity")), *(if (dayViews.isEmpty()) arrayOf<View>(ui.text("Nothing stored yet. Days fill in as the app runs.", 13f, Colors.MUTED)) else dayViews.toTypedArray()))

        d.hourlyToday?.let { h ->
            val b = Bars(act).apply { values = h.buckets.map { it.toFloat() }; labels = h.buckets.indices.map { if (it % 4 == 0) it.toString() else "" } }
            card(ui.caps("Steps by bucket today (provisional)"), b)
            (b.layoutParams as LinearLayout.LayoutParams).height = ui.dp(110)
        }

        fun sleepViews(day: LocalDate, label: String): List<View> {
            val st = db.sleep(day)
            return if (st.isEmpty()) listOf(ui.kv(label, Loc.t("no data from the watch"))) else listOf(ui.kv(label, "${st.size} stages")) + st.map { ui.kv("   " + Loc.sleepStage(it.name), Fmt.hm(it.hour, it.minute)) }
        }
        card(ui.caps(Loc.t("Sleep")), *(sleepViews(LocalDate.now(), Loc.t("Last night")) + sleepViews(LocalDate.now().minusDays(1), Loc.t("Night before"))).toTypedArray())
        body.getChildAt(body.childCount - 1).tag = "sleep"

        val w = db.workouts(10)
        card(ui.caps("Workouts (provisional times)"), *(if (w.isEmpty()) listOf<View>(ui.text(Loc.t("No workouts from the watch yet."), 13f, Colors.MUTED)) else w.map {
            ui.kv(Loc.workout(it.name), Loc.t("%s \u00B7 %d steps \u00B7 %d kcal", Decoders.workoutLocal(it.startEpoch).toLocalDate().toString(), it.steps, it.calories))
        }).toTypedArray())
    }
}

class WatchScreen(a: Activity, u: Ui, db: HistoryDb, private val onStartStop: () -> Unit, private val openButtons: () -> Unit) : Screen(a, u, db) {
    override val title = Loc.t("Watch")
    private lateinit var body: LinearLayout
    private var lastKey = ""
    override fun build(): View = column().apply { add(ui.text(Loc.t("Watch"), 34f, bold = true), 0); body = column(); add(body, 12) }

    private fun row(label: String, value: String, onClick: () -> Unit) = ui.kv(label, value).apply {
        minimumHeight = ui.dp(48); gravity = android.view.Gravity.CENTER_VERTICAL; setOnClickListener { onClick() }
    }

    override fun render(d: WatchData) {
        val running = d.connected || Status.line.value != "stopped"
        val key = listOf(
            d.connected, running, d.battery, d.watchName, d.firmware, d.goal, d.syncing, d.findingPhone,
            d.measuring, d.measureFailed, d.measureValues, d.measureValueAtMs,
            (AppState.wallNow() - d.measureStartedAtMs) / 5_000,
        ).toString()
        if (key == lastKey) return
        lastKey = key
        body.removeAllViews()
        fun card(vararg v: View) = body.addView(ui.card(*v), ui.lp(12))

        val batt = db.batterySince(System.currentTimeMillis() / 1000 - 14 * 86_400)
        val left = ChartMath.daysLeft(batt.map { it.ts to it.bpm })?.let { " \u00B7 about ${"%.0f".format(it)} days left" } ?: ""
        card(ui.text(d.watchName ?: Loc.t("Watch"), 22f, bold = true),
            ui.text(if (d.connected) Loc.t("Connected") else if (running) Loc.t("Looking for your watch") else Loc.t("Not connected"), 15f, if (d.connected) Colors.GREEN else Colors.AMBER),
            ui.text((d.battery?.let { Loc.t("%d%% battery", it) } ?: Loc.t("Battery unknown")) + left, 15f, Colors.MUTED),
            ui.row(ui.pill(if (running) Loc.t("Disconnect") else Loc.t("Connect"), Colors.GREEN, Colors.ON_GREEN) { onStartStop() },
                ui.pill(if (d.syncing) Loc.t("Syncing...") else Loc.t("Sync now")) { Commands.send(Cmd.SyncNow) }))

        card(row(Loc.t("Buttons"), "\u203A") { openButtons() }.apply { tag = "open-buttons" },
            row(Loc.t("Find my watch"), "\u203A") { Commands.send(Cmd.PingWatch) },
            row(if (d.findingPhone) Loc.t("Stop ringing") else Loc.t("Ring this phone"), "\u203A") { Commands.send(if (d.findingPhone) Cmd.StopFindPhone else Cmd.RingPhone) },
            row(Loc.t("Send a message"), "\u203A") { sendMessage() })

        // The only place a sensor is started, and only by a tap on this row, in this moment.
        card(ui.text(Loc.t("Readings"), 15f, bold = true),
            readingRow(VitalRead.SPO2, d),
            readingRow(VitalRead.STRESS, d),
            ui.text(Loc.t("A reading runs the watch's sensor for about a minute. Nothing starts it unless you tap here."), 12f, Colors.MUTED))

        card(ui.toggle(Loc.t("Goal reached alert"), Config.alertGoal(act)) { Config.setAlertGoal(act, it) },
            ui.toggle(Loc.t("Battery below 15%"), Config.alertBattery(act)) { Config.setAlertBattery(act, it) },
            ui.toggle(Loc.t("Disconnected over 10 min"), Config.alertDisconnect(act)) { Config.setAlertDisconnect(act, it) })

        card(ui.kv(Loc.t("Step goal (set on the watch)"), Fmt.steps(d.goal)), ui.kv(Loc.t("Firmware"), d.firmware ?: "--"))
    }

    /** One manual reading: a control, then the state while it runs, then the value it returned. */
    private fun readingRow(vital: VitalRead, d: WatchData): View {
        // Always tappable while the watch is connected: a reading that has a value can be taken
        // again, so the row keeps its affordance instead of going dead once it has one.
        val canTap = d.connected && !d.syncing
        val value = when {
            d.measuring == vital -> {
                val s = ((AppState.wallNow() - d.measureStartedAtMs) / 1000).coerceAtLeast(0)
                Loc.t("Measuring… %d s", s)
            }
            d.measureFailed == vital -> Loc.t("No answer from the watch") + " \u203A"
            !d.connected -> Loc.t("Connect first")
            d.measureValues[vital] != null -> {
                val v = d.measureValues.getValue(vital)
                (if (vital == VitalRead.SPO2) Loc.t("%d%%", v) else v.toString()) + " \u00B7 " +
                    Fmt.since(d.measureValueAtMs[vital] ?: 0) + " \u203A"
            }
            else -> Loc.t("Measure \u203A")
        }
        return ui.kv(vital.label(), value, if (d.measuring == vital) Colors.AMBER else Colors.TEXT2).apply {
            minimumHeight = ui.dp(48)
            gravity = android.view.Gravity.CENTER_VERTICAL
            isEnabled = canTap
            if (canTap) setOnClickListener { Commands.send(Cmd.Measure(vital)) }
        }
    }

    private fun sendMessage() {
        val field = ui.field(Loc.t("Plain English letters, max 120"), "")
        android.app.AlertDialog.Builder(act).setTitle(Loc.t("Send to watch")).setView(field)
            .setPositiveButton(Loc.t("Send")) { _, _ -> Commands.send(Cmd.SendText(field.text.toString())) }
            .setNegativeButton(Loc.t("Cancel"), null).show()
    }
}

class ButtonsScreen(a: Activity, u: Ui, db: HistoryDb, private val back: () -> Unit) : Screen(a, u, db) {
    override val title = Loc.t("Buttons")
    override fun build(): View = column().apply {
        add(ui.text(Loc.t("\u2039 Watch"), 15f, Colors.TEXT2).apply {
            tag = "back"; isClickable = true; isFocusable = true
            minimumHeight = ui.dp(48); gravity = android.view.Gravity.CENTER_VERTICAL
            setOnClickListener { back() }
        }, 0)
        add(ui.text(Loc.t("Buttons"), 34f, bold = true))
        add(buttonsCard(act, ui))
    }
    override fun render(d: WatchData) {}
}

class SettingsScreen(a: Activity, u: Ui, db: HistoryDb, private val onSaveRestart: () -> Unit) : Screen(a, u, db) {
    override val title = Loc.t("Settings")
    private lateinit var logView: TextView
    private lateinit var diagView: TextView
    private val intervals = intArrayOf(1, 3, 5, 10, 30)
    override fun build(): View = column().apply {
        // Settings is one of the four screens now, so it has no back row: the bar is how you leave.
        add(ui.text(Loc.t("Settings"), 34f, bold = true))

        // Appearance, accent, language and units: the settings work rebuilt on his screen shape.
        val appearance = ui.segmented(listOf(Loc.t("Light"), Loc.t("Dark"), Loc.t("System")),
            Appearance.all.indexOf(Config.appearance(act)).coerceAtLeast(0)) { i ->
            Config.setAppearance(act, Appearance.all[i]); onSaveRestart()
        }
        add(ui.card(ui.caps(Loc.t("Appearance")), appearance), 14)
        val grid = ui.swatchGrid(Config.accent(act)) { a -> Config.setAccent(act, a.key); onSaveRestart() }
        add(ui.card(ui.caps(Loc.t("Accent")), grid), 12)
        val language = ui.segmented(listOf("English", "\u0627\u0644\u0639\u0631\u0628\u064a\u0629"), if (Loc.rtl) 1 else 0) { i ->
            Config.setLanguage(act, if (i == 1) Loc.AR else Loc.EN); onSaveRestart()
        }
        add(ui.card(ui.caps(Loc.t("Language")), language), 12)
        val units = ui.segmented(listOf(Loc.t("Metric"), Loc.t("Imperial")), if (Config.imperial(act)) 1 else 0) { i ->
            Config.setUnits(act, if (i == 1) UnitSystem.IMPERIAL else UnitSystem.METRIC); onSaveRestart()
        }
        add(ui.card(ui.caps(Loc.t("Units")), units), 12)

        val url = ui.field(Loc.t("Endpoint URL"), Config.url(act), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val hasSecret = Config.secret(act).isNotBlank()
        val secret = ui.field(Loc.t("Secret (the same one the bridge uses)"), "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD).apply { visibility = if (hasSecret) View.GONE else View.VISIBLE }
        val secretRow = ui.kv(Loc.t("Secret"), if (hasSecret) Loc.t("saved, encrypted") else Loc.t("not set"), Colors.MUTED)
        val replace = ui.pill(if (hasSecret) "Replace secret" else "Save settings") { if (secret.visibility == View.GONE) secret.visibility = View.VISIBLE else commit(url, secret) }
        add(ui.card(ui.caps(Loc.t("Publishing")), ui.toggle(Loc.t("Publish to website"), Config.publishEnabled(act)) { Config.setPublishEnabled(act, it); onSaveRestart() },
            ui.text(Loc.t("Endpoint"), 12f, Colors.MUTED), url, secretRow, secret, replace,
            ui.text("The secret is stored encrypted with the Android Keystore and is never shown again.", 11f, Colors.MUTED)))

        val stepBtn = ui.pill("Step refresh: every ${Config.stepIntervalS(act)} s") {}
        stepBtn.setOnClickListener {
            val cur = Config.stepIntervalS(act)
            val next = intervals.firstOrNull { it > cur } ?: intervals.first()
            Config.setStepIntervalS(act, next); stepBtn.text = "Step refresh: every $next s"
        }
        add(ui.card(ui.caps(Loc.t("Live")),
            ui.toggle(Loc.t("Keep heart-rate sensor running"), Config.keepHeartRate(act)) { Config.setKeepHeartRate(act, it) },
            ui.toggle(Loc.t("Pause heart rate when battery < 20%"), Config.hrBatteryGuard(act)) { Config.setHrBatteryGuard(act, it) },
            stepBtn,
            ui.toggle(Loc.t("Start when phone boots"), Config.startOnBoot(act)) { Config.setStartOnBoot(act, it) }))
        add(ui.pill(Loc.t("Publish now")) { Commands.send(Cmd.PublishNow) })

        // Phone notifications on the watch. The band gets one 0x41 message per notification; the
        // user decides whether that happens at all and which apps are worth it.
        val allowed = Config.forwardedApps(act)
        val appsRow = ui.kv(Loc.t("Which apps"), if (allowed.isEmpty()) Loc.t("All apps") else Loc.t("%d apps", allowed.size))
        appsRow.minimumHeight = ui.dp(48); appsRow.gravity = android.view.Gravity.CENTER_VERTICAL
        appsRow.setOnClickListener {
            chooseNotifyApps(act) { picked ->
                Config.setForwardedApps(act, picked)
                (appsRow.getChildAt(1) as TextView).text =
                    if (picked.isEmpty()) Loc.t("All apps") else Loc.t("%d apps", picked.size)
            }
        }
        val access = NotificationForwarder.enabled(act)
        add(ui.card(ui.caps(Loc.t("Phone notifications")),
            ui.toggle(Loc.t("Send phone notifications to the watch"), Config.forwardNotifications(act)) { on ->
                Config.setForwardNotifications(act, on)
                if (on && !NotificationForwarder.enabled(act)) act.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            },
            ui.kv(Loc.t("Notification access"), if (access) Loc.t("Allowed") else Loc.t("Not allowed"),
                if (access) Colors.GREEN else Colors.AMBER),
            ui.pill(Loc.t("Allow notification access")) { act.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
            appsRow,
            ui.text(Loc.t("One line per notification: the app name and the title, up to 120 Latin letters. Ongoing notifications and this app's own alerts are never sent."), 11f, Colors.MUTED)))

        val ignoring = (act.getSystemService(android.content.Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(act.packageName)
        add(ui.card(ui.caps(Loc.t("Watch")), ui.kv(Loc.t("Battery optimisation"), if (ignoring) Loc.t("Unrestricted \u2713") else Loc.t("Restricted"), if (ignoring) Colors.GREEN else Colors.AMBER),
            ui.pill(Loc.t("Battery settings")) { act.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }))

        logView = ui.text("", 11f, Colors.MUTED).apply { typeface = android.graphics.Typeface.MONOSPACE }
        add(ui.card(ui.caps(Loc.t("Data")), ui.text("History stays on this phone only. Only live heart rate and steps are published.", 12f, Colors.MUTED),
            ui.row(ui.pill(Loc.t("Copy output")) { copyOutput() }, ui.pill(Loc.t("Clear history"), Colors.DANGER, Colors.DANGER_TEXT) { db.clearAll(); Status.log("history cleared") })))
        diagView = ui.text("", 13f, Colors.TEXT2)
        add(ui.card(ui.caps(Loc.t("Diagnostics")), diagView, logView))
        val version = runCatching { act.packageManager.getPackageInfo(act.packageName, 0).versionName }.getOrNull() ?: ""
        add(ui.text(Loc.t("Watch %s", version), 12f, Colors.MUTED).apply {
            setPadding(0, ui.dp(16), 0, ui.dp(8))
        }, 0)
    }

    /** Multi-choice over the apps on this phone; "All apps" clears the list back to no filter. */
    private fun chooseNotifyApps(act: Activity, done: (Set<String>) -> Unit) {
        val pm = act.packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
            .distinctBy { it.second }.filter { it.second != act.packageName }.sortedBy { it.first.lowercase() }
        if (apps.isEmpty()) { done(emptySet()); return }
        val picked = Config.forwardedApps(act).toMutableSet()
        val checked = BooleanArray(apps.size) { apps[it].second in picked }
        android.app.AlertDialog.Builder(act)
            .setTitle(Loc.t("Which apps are forwarded?"))
            .setMultiChoiceItems(apps.map { it.first }.toTypedArray(), checked) { _, i, on ->
                if (on) picked += apps[i].second else picked -= apps[i].second
            }
            .setPositiveButton(Loc.t("Save")) { _, _ -> done(picked) }
            .setNeutralButton(Loc.t("All apps")) { _, _ -> done(emptySet()) }
            .setNegativeButton(Loc.t("Cancel"), null).show()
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
        android.widget.Toast.makeText(act, Loc.t("Copied"), android.widget.Toast.LENGTH_SHORT).show()
    }

    override fun render(d: WatchData) {
        diagView.text = vitalsReport()
        logView.text = Status.lines.value.takeLast(25).joinToString("\n")
    }

    /**
     * One line per step-7 read, where a person can find it: has the band ever answered this, and how
     * many times has it been asked. This is the line that turns "the app is missing features" into
     * "your watch does not send this".
     */
    private fun vitalsReport(): String = VitalRead.values().joinToString("\n") { v ->
        val s = Config.ask(act, v)
        if (s.everAnswered) Loc.t("%s: answered %s \u00B7 last reading %s", v.label(), Loc.times(s.answers), Fmt.since(s.lastAnswerMs))
        else Loc.t("%s: never answered \u00B7 asked %s", v.label(), Loc.times(s.askedCount))
    }
}
