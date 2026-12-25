package com.eyadmkv.watch6r

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * The one line the band can show for a phone notification. The band's message payload is printable
 * ASCII of at most [Protocol.MAX_MESSAGE_BYTES] bytes, so everything else is dropped here instead of
 * being sent and refused: a title with no Latin letters left in it sends the app name alone.
 */
object NotifyText {
    fun format(app: String, title: String, limit: Int = Protocol.MAX_MESSAGE_BYTES): String {
        val name = ascii(app).ifBlank { "Phone" }
        if (name.length >= limit) return name.take(limit)
        val rest = ascii(title)
        if (rest.isBlank()) return name
        val room = limit - name.length - 2 // ": " between the name and the title
        if (room <= 4) return name
        val body = if (rest.length <= room) rest else rest.take(room - 3).trimEnd() + "..."
        return "$name: $body"
    }

    /** Printable ASCII only, runs of whitespace collapsed to one space. */
    fun ascii(s: String): String =
        s.map { if (it.code in 0x20..0x7E) it else ' ' }.joinToString("").replace(Regex("\\s+"), " ").trim()
}

/** Which phone notifications are worth sending to the band. */
object NotifyRules {
    /** One message per app per this many ms: a chatty app must not saturate the Bluetooth link. */
    const val THROTTLE_MS = 4_000L

    /**
     * Refuses the app's own alerts (they would come straight back as new notifications), ongoing ones
     * (music, downloads, this app's foreground service) and anything outside the user's list. An empty
     * list means every app.
     */
    fun shouldForward(pkg: String, ownPackage: String, ongoing: Boolean, allowed: Set<String>): Boolean =
        pkg != ownPackage && !ongoing && (allowed.isEmpty() || pkg in allowed)

    /** Lets one notification per app through each [windowMs]. */
    class Throttle(private val windowMs: Long = THROTTLE_MS) {
        private val last = HashMap<String, Long>()

        fun allow(pkg: String, nowMs: Long): Boolean {
            val prev = last[pkg]
            if (prev != null && nowMs - prev in 0 until windowMs) return false
            last[pkg] = nowMs
            return true
        }
    }
}

/**
 * Forwards the phone's own notifications to the band with 0x41, the message command the app already
 * uses and the band already accepts. Nothing here writes any other command to the watch.
 */
class NotificationForwarder : NotificationListenerService() {
    private val throttle = NotifyRules.Throttle()

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val posted = sbn ?: return
        val ctx = applicationContext
        if (!Config.forwardNotifications(ctx)) return
        val n = posted.notification ?: return
        val ongoing = (n.flags and Notification.FLAG_ONGOING_EVENT) != 0 ||
            (n.flags and Notification.FLAG_GROUP_SUMMARY) != 0
        if (!NotifyRules.shouldForward(posted.packageName, packageName, ongoing, Config.forwardedApps(ctx))) return
        if (!throttle.allow(posted.packageName, System.currentTimeMillis())) return
        val title = n.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val line = NotifyText.format(appLabel(ctx, posted.packageName), title)
        if (!AppState.data.value.connected) {
            Status.log("notification kept on the phone, the watch is not connected: $line")
            return
        }
        Commands.send(Cmd.SendText(line, ICON))
        Status.log("notification to watch: $line")
    }

    private fun appLabel(ctx: Context, pkg: String): String = runCatching {
        ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    companion object {
        /** 1 is the plain message icon the app already uses for its own texts. */
        const val ICON = 1

        /** Whether the user has allowed this app to read notifications at all. */
        fun enabled(ctx: Context): Boolean = runCatching {
            if (Build.VERSION.SDK_INT >= 27) {
                ctx.getSystemService(android.app.NotificationManager::class.java)
                    .isNotificationListenerAccessGranted(ComponentName(ctx, NotificationForwarder::class.java))
            } else {
                val flat = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners").orEmpty()
                flat.contains(ctx.packageName)
            }
        }.getOrDefault(false)
    }
}
