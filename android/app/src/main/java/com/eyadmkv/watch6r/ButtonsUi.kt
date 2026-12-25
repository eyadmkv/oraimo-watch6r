package com.eyadmkv.watch6r

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View

private fun tr(en: String, ar: String) = if (Loc.rtl) ar else en

/**
 * One row per watch control, plus the taught ones. Tapping a control opens a sheet with its single
 * press, its double press, and the way to take the double press away again; a control that has a
 * double press shows it as a second line under the row, so the two are never confused.
 */
fun buttonsCard(act: Activity, ui: Ui): View {
    val card = ui.card()
    fun rebuild() {
        card.removeAllViews()
        card.addView(ui.caps(tr("Watch buttons", "أزرار الساعة")), ui.lp())
        card.addView(ui.text(Loc.t("Tap a control to set what a single press does, or give it a different action for a double press."), 12f, Colors.MUTED), ui.lp())
        Protocol.WatchEvent.values().forEach { event -> card.addView(controlRow(act, ui, event) { rebuild() }, ui.lp()) }
        Config.taught(act).forEach { t ->
            card.addView(ui.kv(t.name, describe(act, t.mapping)).apply {
                minimumHeight = ui.dp(48); gravity = Gravity.CENTER_VERTICAL
                setOnClickListener {
                    AlertDialog.Builder(act).setTitle(t.name)
                        .setItems(arrayOf(tr("Change action", "غيّر الإجراء"), tr("Remove", "احذف"))) { _, i ->
                            if (i == 0) chooseAction(act, t.name) { m ->
                                Config.setTaught(act, Config.taught(act).map { if (it.hex == t.hex) it.copy(mapping = m) else it })
                                rebuild(); askPermission(act, m.action)
                            } else { Config.setTaught(act, Config.taught(act).filter { it.hex != t.hex }); rebuild() }
                        }.show()
                }
            }, ui.lp())
        }
        card.addView(ui.kv(tr("Teach a button", "علّم زرًا جديدًا"), "+").apply {
            minimumHeight = ui.dp(48); gravity = Gravity.CENTER_VERTICAL
            setOnClickListener { teach(act) { rebuild() } }
        }, ui.lp())
    }
    rebuild()
    return card
}

private fun controlRow(act: Activity, ui: Ui, event: Protocol.WatchEvent, done: () -> Unit): View {
    val single = ui.kv(Loc.t(ButtonMap.label(event)), describe(act, Config.mapping(act, event)))
    val second = ui.text("", 12f, Colors.MUTED).apply {
        setPadding(0, 0, 0, ui.dp(8))
        visibility = View.GONE
    }
    fun refresh() {
        (single.getChildAt(1) as android.widget.TextView).text = describe(act, Config.mapping(act, event))
        val d = Config.doubleMapping(act, event)
        second.text = d?.let { Loc.t("Double press: %s", describe(act, it)) } ?: ""
        second.visibility = if (d == null) View.GONE else View.VISIBLE
    }
    return android.widget.LinearLayout(act).apply {
        orientation = android.widget.LinearLayout.VERTICAL
        isClickable = true; isFocusable = true
        addView(single, android.widget.LinearLayout.LayoutParams(-1, -2))
        addView(second, android.widget.LinearLayout.LayoutParams(-1, -2))
        setOnClickListener { choosePress(act, event) { refresh(); done() } }
        refresh()
    }
}

/** Single press, double press, or take the double-press action away again. */
private fun choosePress(act: Activity, event: Protocol.WatchEvent, done: () -> Unit) {
    val hasDouble = Config.doubleMapping(act, event) != null
    val items = buildList {
        add(Loc.t("Single press"))
        add(Loc.t("Double press"))
        if (hasDouble) add(Loc.t("Remove the double-press action"))
    }
    AlertDialog.Builder(act).setTitle(ButtonMap.label(event))
        .setItems(items.toTypedArray()) { _, i ->
            when (i) {
                0 -> chooseAction(act, ButtonMap.label(event)) { m -> Config.setMapping(act, event, m); done(); askPermission(act, m.action) }
                1 -> chooseAction(act, ButtonMap.label(event)) { m -> Config.setDoubleMapping(act, event, m); done(); askPermission(act, m.action) }
                else -> { Config.clearDoubleMapping(act, event); done() }
            }
        }.show()
}

private fun teach(act: Activity, saved: () -> Unit) {
    if (!AppState.data.value.connected) {
        AlertDialog.Builder(act).setMessage(tr("Connect the watch first.", "وصّل الساعة أولًا.")).setPositiveButton("OK", null).show()
        return
    }
    val main = android.os.Handler(android.os.Looper.getMainLooper())
    val dialog = AlertDialog.Builder(act).setTitle(tr("Teach a button", "علّم زرًا جديدًا"))
        .setMessage(tr("Don't touch the watch for 5 seconds...", "لا تلمس الساعة لمدة 5 ثوانٍ..."))
        .setNegativeButton(tr("Cancel", "إلغاء"), null).create()
    val ready = Runnable {
        dialog.setMessage(tr("Now press the control twice. If nothing happens, the watch may not send it.",
            "الآن اضغط الزر مرتين. إن لم يحدث شيء فقد لا ترسله الساعة."))
    }
    // Nothing arrived: say so and disarm, rather than sit armed for the rest of the session.
    val giveUp = Runnable {
        if (Teach.isArmed()) {
            Teach.stop()
            if (dialog.isShowing) {
                dialog.dismiss()
                AlertDialog.Builder(act).setMessage(tr("Now press the control twice. If nothing happens, the watch may not send it.",
                    "الآن اضغط الزر مرتين. إن لم يحدث شيء فقد لا ترسله الساعة.")).setPositiveButton("OK", null).show()
            }
        }
    }
    dialog.setOnDismissListener {
        main.removeCallbacks(ready); main.removeCallbacks(giveUp); Teach.stop()
    }
    dialog.show()
    Teach.start(android.os.SystemClock.elapsedRealtime(), onFound = { hex ->
        main.post { if (dialog.isShowing) { dialog.dismiss(); nameIt(act, hex, saved) } }
    }, onCancelled = {
        // The service saw the link drop: close the dialog instead of leaving it waiting forever.
        main.post {
            main.removeCallbacks(giveUp)
            if (dialog.isShowing) {
                dialog.dismiss()
                AlertDialog.Builder(act).setMessage(tr("Connect the watch first.", "وصّل الساعة أولًا."))
                    .setPositiveButton("OK", null).show()
            }
        }
    })
    main.postDelayed(ready, 5_000)
    main.postDelayed(giveUp, 60_000)
}

private fun nameIt(act: Activity, hex: String, saved: () -> Unit) {
    val field = android.widget.EditText(act).apply { hint = tr("Name, e.g. Side button", "الاسم، مثل: الزر الجانبي") }
    AlertDialog.Builder(act).setTitle(tr("Got it. Name this button", "تم. سمِّ هذا الزر")).setView(field)
        .setPositiveButton(tr("Next", "التالي")) { _, _ ->
            val name = field.text.toString().trim().ifEmpty { tr("My button", "زري") }
            chooseAction(act, name) { m ->
                Config.setTaught(act, Config.taught(act).filter { it.hex != hex } + Taught(hex, name, m))
                saved(); askPermission(act, m.action)
            }
        }
        .setNegativeButton(tr("Cancel", "إلغاء"), null).show()
}

private fun describe(act: Activity, m: Mapping): String = when (m.action) {
    PhoneAction.OPEN_APP -> "Open " + runCatching {
        act.packageManager.getApplicationLabel(act.packageManager.getApplicationInfo(m.arg, 0)).toString()
    }.getOrDefault(m.arg)
    PhoneAction.WEB_LINK -> "Call " + Fmt.host(m.arg)
    else -> m.action.label
}

private fun chooseAction(act: Activity, title: String, done: (Mapping) -> Unit) {
    val actions = PhoneAction.values()
    AlertDialog.Builder(act).setTitle(title)
        .setItems(actions.map { it.label }.toTypedArray()) { _, i ->
            when (actions[i]) {
                PhoneAction.OPEN_APP -> chooseApp(act, done)
                PhoneAction.WEB_LINK -> typeLink(act, done)
                else -> done(Mapping(actions[i]))
            }
        }.show()
}

/**
 * The app list, as a sheet with each app's real launcher icon. The icons are read off the main
 * thread and a row never waits for one: a slow app shows its placeholder, and an app whose icon
 * cannot be read at all still appears and can still be chosen.
 */
private fun chooseApp(act: Activity, done: (Mapping) -> Unit) {
    val pm = act.packageManager
    val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
        .distinctBy { it.second }.sortedBy { it.first.lowercase() }
    val ui = Ui(act)
    val sheet = ui.sheet(Loc.t("Open which app?"))
    var filter = ""

    fun fill() {
        sheet.clear()
        if (apps.size > 12) {
            sheet.add(ui.searchField(Loc.t("Search apps")) { filter = it; fill() })
        }
        apps.filter { filter.isBlank() || it.first.contains(filter, ignoreCase = true) }.forEach { (label, pkg) ->
            sheet.row(label, ui.appIcon(pkg, label)) { sheet.dismiss(); done(Mapping(PhoneAction.OPEN_APP, pkg)) }
        }
    }
    fill()
    sheet.show()
}

private fun typeLink(act: Activity, done: (Mapping) -> Unit) {
    val field = android.widget.EditText(act).apply { hint = "https://"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI }
    AlertDialog.Builder(act).setTitle("Web link to call").setView(field)
        .setPositiveButton("Save") { _, _ ->
            val url = field.text.toString().trim()
            if (ButtonMap.isValidLink(url)) done(Mapping(PhoneAction.WEB_LINK, url))
            else android.widget.Toast.makeText(act, "Not saved. The link must start with https://", android.widget.Toast.LENGTH_LONG).show()
        }
        .setNegativeButton("Cancel", null).show()
}

private fun askPermission(act: Activity, action: PhoneAction) {
    val (message, intent) = when {
        action == PhoneAction.SILENT && !act.getSystemService(android.app.NotificationManager::class.java).isNotificationPolicyAccessGranted ->
            "Allow Do Not Disturb access so the watch can switch it." to Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
        action == PhoneAction.OPEN_APP && !Settings.canDrawOverlays(act) ->
            "Allow \"display over other apps\" to open apps directly. Without it you get a notification to tap." to
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${act.packageName}"))
        else -> return
    }
    AlertDialog.Builder(act).setMessage(message)
        .setPositiveButton("Open settings") { _, _ -> act.startActivity(intent) }
        .setNegativeButton("Not now", null).show()
}
