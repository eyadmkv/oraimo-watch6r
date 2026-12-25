package com.eyadmkv.watch6r

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Steps, heart rate and battery on the home screen. Reads a saved snapshot, so it works with the service stopped. */
class HomeWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = draw(context, manager, ids)

    companion object {
        private fun prefs(c: Context) = c.getSharedPreferences("watch6r_widget", Context.MODE_PRIVATE)

        /** Saves what is known (a missing value never erases a saved one) and redraws every widget. */
        fun publish(c: Context, d: WatchData) {
            fun at(ms: Long) = Instant.ofEpochMilli(System.currentTimeMillis() - (AppState.now() - ms)).atZone(ZoneId.systemDefault())
            val e = prefs(c).edit().putBoolean("connected", d.connected)
            d.steps?.let { e.putInt("steps", it).putString("steps_day", at(d.stepsAtMs).toLocalDate().toString()) }
            d.hr?.let {
                val t = at(d.hrAtMs)
                e.putInt("hr", it).putString("hr_day", t.toLocalDate().toString())
                    .putString("hr_time", t.format(DateTimeFormatter.ofPattern("H:mm", Locale.US)))
            }
            d.goal?.let { e.putInt("goal", it) }
            d.battery?.let { e.putInt("battery", it) }
            e.apply()
            val manager = AppWidgetManager.getInstance(c) ?: return
            draw(c, manager, manager.getAppWidgetIds(ComponentName(c, HomeWidget::class.java)))
        }

        private fun draw(c: Context, manager: AppWidgetManager, ids: IntArray) {
            if (ids.isEmpty()) return
            val p = prefs(c)
            fun int(k: String) = if (p.contains(k)) p.getInt(k, 0) else null
            val snapshot = WidgetSnapshot(
                int("steps"), p.getString("steps_day", "") ?: "", int("goal"),
                int("hr"), p.getString("hr_day", "") ?: "", p.getString("hr_time", "") ?: "",
                int("battery"), p.getBoolean("connected", false),
            )
            val t = WidgetText.lines(snapshot, LocalDate.now().toString(), Config.language(c) == Loc.AR)
            val views = RemoteViews(c.packageName, R.layout.home_widget)
            views.setTextViewText(R.id.widget_steps, t.steps)
            views.setTextViewText(R.id.widget_goal, t.goal)
            views.setTextViewText(R.id.widget_heart, t.heart)
            views.setTextViewText(R.id.widget_watch, t.watch)
            views.setOnClickPendingIntent(R.id.widget_root,
                PendingIntent.getActivity(c, 3, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            manager.updateAppWidget(ids, views)
        }
    }
}
