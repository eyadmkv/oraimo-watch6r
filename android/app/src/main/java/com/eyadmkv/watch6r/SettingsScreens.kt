package com.eyadmkv.watch6r

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/** A pushed screen: a back control and a title, then whatever the screen adds. */
abstract class PushedScreen(act: Activity, ui: Ui, db: HistoryDb, private val onBack: () -> Unit) : Screen(act, ui, db) {
    protected fun header(): LinearLayout = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val back = ui.text("‹", 26f, Colors.TEXT2).apply { // mirrored by bidi in Arabic
            tag = "back"
            isClickable = true
            setPadding(ui.dp(8), ui.dp(8), ui.dp(16), ui.dp(8))
            setOnClickListener { onBack() }
        }
        addView(back)
        addView(ui.text(title, 26f, Colors.TEXT, true))
    }
}

/**
 * Settings: appearance, accent, language and units, then the app-level rows. Everything here is a
 * preference, not a property of the watch - the alert toggles stay on the Watch screen.
 */
class SettingsScreen(
    a: Activity, u: Ui, db: HistoryDb,
    private val onBack: () -> Unit,
    private val onChanged: () -> Unit,
    private val onPublishing: () -> Unit,
    private val onDiagnostics: () -> Unit,
    private val onAbout: () -> Unit,
) : PushedScreen(a, u, db, onBack) {
    override val title get() = Loc.t("Settings")

    override fun build(): View = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        addView(header(), ui.lp(0))

        val appearance = ui.segmented(listOf(Loc.t("Light"), Loc.t("Dark"), Loc.t("System")), Appearance.all.indexOf(Config.appearance(act)).coerceAtLeast(0)) { i ->
            Config.setAppearance(act, Appearance.all[i]); onChanged()
        }
        addView(ui.card(ui.caps(Loc.t("Appearance")), appearance), ui.lp(14))

        val grid = ui.swatchGrid(Config.accent(act)) { accent ->
            Config.setAccent(act, accent.key); onChanged()
        }
        addView(ui.card(ui.caps(Loc.t("Accent")), grid,
            ui.text(Loc.t("One accent per screen. Red and amber are meaning, not decoration."), 12f, Colors.MUTED).apply { setPadding(0, ui.dp(10), 0, 0) }), ui.lp(12))

        val language = ui.segmented(listOf("English", "العربية"), if (Loc.rtl) 1 else 0) { i ->
            Config.setLanguage(act, if (i == 1) Loc.AR else Loc.EN); onChanged()
        }
        addView(ui.card(ui.caps(Loc.t("Language")), language), ui.lp(12))

        val units = ui.segmented(listOf(Loc.t("Metric"), Loc.t("Imperial")), if (Config.imperial(act)) 1 else 0) { i ->
            Config.setUnits(act, if (i == 1) UnitSystem.IMPERIAL else UnitSystem.METRIC); onChanged()
        }
        addView(ui.card(ui.caps(Loc.t("Units")), units), ui.lp(12))

        val publishing = if (Config.publishEnabled(act) && Config.secret(act).isNotBlank()) Loc.t("Live to %s", Fmt.host(Config.url(act))) else Loc.t("Off")
        val ignoring = (act.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(act.packageName)
        val lastSync = AppState.data.value.lastSyncAtMs.let { if (it == 0L) Loc.t("never") else Fmt.age((AppState.now() - it) / 1000) }
        val rows = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            addView(ui.navRow(Loc.t("Publishing"), publishing) { onPublishing() })
            addView(ui.hairline())
            addView(ui.navRow(Loc.t("Battery optimisation"), if (ignoring) Loc.t("Unrestricted") else Loc.t("Restricted")) {
                act.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            })
            addView(ui.hairline())
            addView(ui.navRow(Loc.t("Diagnostics"), Loc.t("Last sync %s", lastSync)) { onDiagnostics() })
            addView(ui.hairline())
            addView(ui.navRow(Loc.t("About"), "2.1.0") { onAbout() })
        }
        addView(ui.card(rows), ui.lp(12))
    }

    override fun render(d: WatchData) {}
}

/** Publishing: the endpoint, the secret, and what gets sent. */
class PublishingScreen(a: Activity, u: Ui, db: HistoryDb, onBack: () -> Unit, private val onSaveRestart: () -> Unit) : PushedScreen(a, u, db, onBack) {
    override val title get() = Loc.t("Publishing")
    private lateinit var url: android.widget.EditText
    private lateinit var secret: android.widget.EditText
    private lateinit var secretValue: TextView
    private val intervals = intArrayOf(1, 3, 5, 10, 30)

    override fun build(): View = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        addView(header(), ui.lp(0))

        url = ui.field(Loc.t("Endpoint"), Config.url(act), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val hasSecret = Config.secret(act).isNotBlank()
        secret = ui.field(Loc.t("New secret (same as bridge/public_secret.txt)"), "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD).apply {
            visibility = if (hasSecret) View.GONE else View.VISIBLE
        }
        secretValue = ui.text(if (hasSecret) Loc.t("saved, encrypted") else Loc.t("not set"), 14f, Colors.TEXT2, true).apply { gravity = Gravity.END }
        val secretRow = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, ui.dp(9), 0, ui.dp(9))
            addView(ui.text(Loc.t("Secret")), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(secretValue)
        }
        val save = ui.pill(if (hasSecret) Loc.t("Replace secret") else Loc.t("Save")) {
            if (secret.visibility == View.GONE) secret.visibility = View.VISIBLE else commit()
        }
        addView(ui.card(ui.caps(Loc.t("Publishing")),
            ui.toggle(Loc.t("Publish to website"), Config.publishEnabled(act)) { Config.setPublishEnabled(act, it); onSaveRestart() },
            ui.text(Loc.t("Endpoint"), 12f, Colors.MUTED), url, secretRow, secret, save,
            ui.text(Loc.t("The secret is stored encrypted with the Android Keystore and is never shown again."), 11f, Colors.MUTED)), ui.lp(14))

        val stepBtn = ui.ghost(Loc.t("Step refresh: every %d s", Config.stepIntervalS(act))) {}
        stepBtn.setOnClickListener {
            val cur = Config.stepIntervalS(act)
            val next = intervals.firstOrNull { it > cur } ?: intervals.first()
            Config.setStepIntervalS(act, next)
            stepBtn.text = Loc.t("Step refresh: every %d s", next)
        }
        addView(ui.card(ui.caps(Loc.t("Live")),
            ui.toggle(Loc.t("Keep heart-rate sensor running"), Config.keepHeartRate(act)) { Config.setKeepHeartRate(act, it) },
            ui.toggle(Loc.t("Pause heart rate when battery < 20%"), Config.hrBatteryGuard(act)) { Config.setHrBatteryGuard(act, it) },
            stepBtn,
            ui.toggle(Loc.t("Start when phone boots"), Config.startOnBoot(act)) { Config.setStartOnBoot(act, it) },
            ui.toggle(Loc.t("Watch buttons control phone media"), Config.mediaKeys(act)) { Config.setMediaKeys(act, it) }), ui.lp(12))
    }

    private fun commit() {
        Config.setUrl(act, url.text.toString())
        if (secret.text.isNotBlank()) Config.setSecret(act, secret.text.toString())
        secret.setText(""); secret.visibility = View.GONE
        secretValue.text = Loc.t("saved, encrypted")
        Status.log("settings saved"); onSaveRestart()
    }

    override fun render(d: WatchData) {}
}

/** Diagnostics: what the app is doing right now, the log, and the two data actions. */
class DiagnosticsScreen(a: Activity, u: Ui, db: HistoryDb, onBack: () -> Unit) : PushedScreen(a, u, db, onBack) {
    override val title get() = Loc.t("Diagnostics")
    private lateinit var logView: TextView

    override fun build(): View = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        addView(header(), ui.lp(0))
        logView = ui.text("", 11f, Colors.MUTED).apply { typeface = android.graphics.Typeface.MONOSPACE }
        addView(ui.card(ui.caps(Loc.t("Diagnostics")), logView), ui.lp(14))
        addView(ui.card(ui.caps(Loc.t("Data")),
            ui.text(Loc.t("History stays on this phone only. Only live heart rate and steps are published."), 12f, Colors.MUTED),
            ui.row(
                ui.ghost(Loc.t("Copy output")) { copyOutput() },
                ui.ghost(Loc.t("Clear history")) { db.clearAll(); Status.log("history cleared") },
            )), ui.lp(12))
    }

    private fun copyOutput() {
        val text = Status.line.value + "\n" + Status.lines.value.joinToString("\n")
        (act.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("watch6r output", text))
        android.widget.Toast.makeText(act, Loc.t("Copied"), android.widget.Toast.LENGTH_SHORT).show()
    }

    override fun render(d: WatchData) { logView.text = Status.lines.value.takeLast(25).joinToString("\n") }
}

/** About: version, licence, source. No badges, no thanks-for-using. */
class AboutScreen(a: Activity, u: Ui, db: HistoryDb, onBack: () -> Unit) : PushedScreen(a, u, db, onBack) {
    override val title get() = Loc.t("About")

    override fun build(): View = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        addView(header(), ui.lp(0))
        addView(ui.card(ui.caps(Loc.t("About")),
            ui.kv(Loc.t("Version"), "2.1.0"),
            ui.kv(Loc.t("Licence"), "MIT"),
            ui.text(Loc.t("MIT licence. The app talks to the watch over Bluetooth and publishes only what you turn on."), 12f, Colors.MUTED).apply { setPadding(0, ui.dp(8), 0, ui.dp(8)) },
            ui.ghost(Loc.t("Source")) {
                act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/eyadmkv/oraimo-watch6r")))
            }), ui.lp(14))
    }

    override fun render(d: WatchData) {}
}
