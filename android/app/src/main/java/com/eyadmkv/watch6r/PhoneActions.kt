package com.eyadmkv.watch6r

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.KeyEvent
import android.app.Notification
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Things the watch can ask the phone to do (the Android version of bridge/windows_media.py). */
class PhoneActions(private val ctx: Context, private val scope: CoroutineScope) {
    private var ringtone: Ringtone? = null
    private var stopJob: Job? = null

    fun handle(event: Protocol.WatchEvent) {
        when (event) {
            Protocol.WatchEvent.FIND_PHONE -> startRinging()
            Protocol.WatchEvent.STOP_FIND_PHONE -> stopRinging()
            Protocol.WatchEvent.REMOTE_CAMERA -> {
                Status.log("watch: remote camera button")
                Alerts.post(ctx, Alerts.ID_CAMERA, "Watch camera button", "The watch asked for the camera shutter.")
            }
            Protocol.WatchEvent.PREVIOUS_TRACK -> mediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            Protocol.WatchEvent.NEXT_TRACK -> mediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
            Protocol.WatchEvent.PLAY_PAUSE -> mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            Protocol.WatchEvent.VOLUME_UP -> volume(AudioManager.ADJUST_RAISE)
            Protocol.WatchEvent.VOLUME_DOWN -> volume(AudioManager.ADJUST_LOWER)
        }
    }

    private fun mediaKey(code: Int) {
        if (!Config.mediaKeys(ctx)) return
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        Status.log("watch: media key $code")
    }

    private fun volume(direction: Int) {
        if (!Config.mediaKeys(ctx)) return
        (ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager)
            .adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
    }

    /** Rings at alarm volume for up to 30 s (find_phone_alert's 15 s was a PC beep; a phone may be in a bag). */
    fun startRinging() {
        if (ringtone != null) return
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        ringtone = RingtoneManager.getRingtone(ctx, uri)?.apply {
            audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            if (Build.VERSION.SDK_INT >= 28) isLooping = true
            play()
        }
        (ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator)?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 600, 400), 0))
        AppState.update { it.copy(findingPhone = true) }
        Status.log("watch: find phone, ringing")
        Alerts.post(ctx, Alerts.ID_FIND, "Your watch is looking for this phone", "Open the app to stop the sound.", ongoing = true)
        stopJob?.cancel()
        stopJob = scope.launch(Dispatchers.Main) { delay(30_000); stopRinging() }
    }

    fun stopRinging() {
        stopJob?.cancel()
        ringtone?.stop(); ringtone = null
        (ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator)?.cancel()
        ctx.getSystemService(NotificationManager::class.java).cancel(Alerts.ID_FIND)
        if (AppState.data.value.findingPhone) Status.log("find phone stopped")
        AppState.update { it.copy(findingPhone = false) }
    }
}

/** Phone notifications: goal reached, battery low, watch disconnected, find-phone. */
object Alerts {
    const val CHANNEL = "watch6r_alerts"
    const val ID_GOAL = 10
    const val ID_BATTERY = 11
    const val ID_DISCONNECT = 12
    const val ID_FIND = 13
    const val ID_CAMERA = 14

    fun ensureChannel(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Watch alerts", NotificationManager.IMPORTANCE_DEFAULT))
    }

    fun post(ctx: Context, id: Int, title: String, text: String, ongoing: Boolean = false) {
        ensureChannel(ctx)
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(title).setContentText(text)
            .setOngoing(ongoing).setAutoCancel(!ongoing)
            .build()
        runCatching { ctx.getSystemService(NotificationManager::class.java).notify(id, n) }
    }

    /** Pure decision for the battery alert: fire once when it drops below 15, re-arm above 20. */
    fun batteryAlertDecision(pct: Int, armed: Boolean): Pair<Boolean, Boolean> =
        when {
            pct < 15 && armed -> true to false
            pct > 20 -> false to true
            else -> false to armed
        }
}
