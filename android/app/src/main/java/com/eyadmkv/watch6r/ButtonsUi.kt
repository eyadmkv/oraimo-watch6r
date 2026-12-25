package com.eyadmkv.watch6r

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.TextView

/** One row per watch control; tap to choose what it does on the phone. */
fun buttonsCard(act: Activity, ui: Ui): View {
    val rows = Protocol.WatchEvent.values().map { event ->
        val row = ui.kv(Loc.t(ButtonMap.label(event)), describe(act, Config.mapping(act, event)))
        row.minimumHeight = ui.dp(48); row.gravity = Gravity.CENTER_VERTICAL
        row.setOnClickListener {
            chooseAction(act, event) { m ->
                Config.setMapping(act, event, m)
                (row.getChildAt(1) as TextView).text = describe(act, m)
                askPermission(act, m.action)
            }
        }
        row
    }
    return ui.card(ui.caps(Loc.t("Watch buttons")), *rows.toTypedArray<View>())
}

private fun describe(act: Activity, m: Mapping): String = when (m.action) {
    PhoneAction.OPEN_APP -> "Open " + runCatching {
        act.packageManager.getApplicationLabel(act.packageManager.getApplicationInfo(m.arg, 0)).toString()
    }.getOrDefault(m.arg)
    PhoneAction.WEB_LINK -> "Call " + Fmt.host(m.arg)
    else -> Loc.t(m.action.label)
}

private fun chooseAction(act: Activity, event: Protocol.WatchEvent, done: (Mapping) -> Unit) {
    val actions = PhoneAction.values()
    AlertDialog.Builder(act).setTitle(ButtonMap.label(event))
        .setItems(actions.map { Loc.t(it.label) }.toTypedArray()) { _, i ->
            when (actions[i]) {
                PhoneAction.OPEN_APP -> chooseApp(act, done)
                PhoneAction.WEB_LINK -> typeLink(act, done)
                else -> done(Mapping(actions[i]))
            }
        }.show()
}

private fun chooseApp(act: Activity, done: (Mapping) -> Unit) {
    val pm = act.packageManager
    val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
        .distinctBy { it.second }.sortedBy { it.first.lowercase() }
    AlertDialog.Builder(act).setTitle(Loc.t("Open which app?"))
        .setItems(apps.map { it.first }.toTypedArray()) { _, i -> done(Mapping(PhoneAction.OPEN_APP, apps[i].second)) }
        .show()
}

private fun typeLink(act: Activity, done: (Mapping) -> Unit) {
    val field = android.widget.EditText(act).apply { hint = "https://"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI }
    AlertDialog.Builder(act).setTitle(Loc.t("Web link to call")).setView(field)
        .setPositiveButton(Loc.t("Save")) { _, _ ->
            val url = field.text.toString().trim()
            if (ButtonMap.isValidLink(url)) done(Mapping(PhoneAction.WEB_LINK, url))
            else android.widget.Toast.makeText(act, Loc.t("Not saved. The link must start with https://"), android.widget.Toast.LENGTH_LONG).show()
        }
        .setNegativeButton(Loc.t("Cancel"), null).show()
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
        .setPositiveButton(Loc.t("Open settings")) { _, _ -> act.startActivity(intent) }
        .setNegativeButton(Loc.t("Not now"), null).show()
}
