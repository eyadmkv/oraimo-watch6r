package com.eyadmkv.watch6r

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import java.net.HttpURLConnection
import java.net.URL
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

    private val camera = ctx.getSystemService(CameraManager::class.java)
    private val torchId: String? = runCatching {
        camera.cameraIdList.firstOrNull { camera.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
    }.getOrNull()
    @Volatile private var torchOn = false
    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) { if (cameraId == torchId) torchOn = enabled }
    }

    init { runCatching { camera.registerTorchCallback(torchCallback, Handler(Looper.getMainLooper())) } }

    fun release() {
        stopRinging()
        runCatching { camera.unregisterTorchCallback(torchCallback) }
    }

    fun handle(event: Protocol.WatchEvent, double: Boolean = false) {
        // A double-press with no mapping of its own falls back to the single-press one.
        val m = if (double) Config.doubleMapping(ctx, event) ?: Config.mapping(ctx, event) else Config.mapping(ctx, event)
        Status.log("watch: ${ButtonMap.label(event)}${if (double) " (double)" else ""} -> ${m.action.label}")
        runCatching { perform(m) }.onFailure { Status.log("action failed: ${it.message}") }
    }

    fun handle(t: Taught) {
        Status.log("watch: ${t.name} -> ${t.mapping.action.label}")
        runCatching { perform(t.mapping) }.onFailure { Status.log("action failed: ${it.message}") }
    }

    private fun perform(m: Mapping) {
        when (m.action) {
            PhoneAction.PLAY_PAUSE -> mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            PhoneAction.NEXT -> mediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
            PhoneAction.PREVIOUS -> mediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            PhoneAction.VOLUME_UP -> volume(AudioManager.ADJUST_RAISE)
            PhoneAction.VOLUME_DOWN -> volume(AudioManager.ADJUST_LOWER)
            PhoneAction.TORCH -> torchId?.let { camera.setTorchMode(it, !torchOn) } ?: Status.log("this phone has no flashlight")
            PhoneAction.RING -> startRinging()
            PhoneAction.STOP_RING -> stopRinging()
            PhoneAction.SILENT -> toggleDnd()
            PhoneAction.CAMERA_NOTICE -> Alerts.post(ctx, Alerts.ID_CAMERA, "Watch camera button", "The watch asked for the camera shutter.")
            PhoneAction.OPEN_APP -> openApp(m.arg)
            PhoneAction.WEB_LINK -> callLink(m.arg)
            PhoneAction.NOTHING -> Unit
        }
    }

    private fun mediaKey(code: Int) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private fun volume(direction: Int) =
        (ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager)
            .adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)

    private fun toggleDnd() {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (!nm.isNotificationPolicyAccessGranted) { Status.log("Do Not Disturb access is not allowed"); return }
        val off = nm.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL
        nm.setInterruptionFilter(if (off) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL)
    }

    /** Android blocks opening apps from the background without "display over other apps"; then offer a notification. */
    private fun openApp(pkg: String) {
        val intent = ctx.packageManager.getLaunchIntentForPackage(pkg)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?: run { Status.log("app not found: $pkg"); return }
        if (android.provider.Settings.canDrawOverlays(ctx)) ctx.startActivity(intent)
        else Alerts.post(ctx, Alerts.ID_OPEN, "Tap to open the app", "Asked from your watch.",
            tap = PendingIntent.getActivity(ctx, 2, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
    }

    private fun callLink(url: String) {
        if (!ButtonMap.isValidLink(url)) { Status.log("web link must start with https://"); return }
        scope.launch(Dispatchers.IO) {
            runCatching {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 10_000; c.readTimeout = 10_000
                try { c.responseCode } finally { c.disconnect() }
            }.onSuccess { Status.log("web link answered $it") }.onFailure { Status.log("web link failed: ${it.message}") }
        }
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
    const val ID_OPEN = 15

    fun ensureChannel(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Watch alerts", NotificationManager.IMPORTANCE_DEFAULT))
    }

    fun post(ctx: Context, id: Int, title: String, text: String, ongoing: Boolean = false, tap: PendingIntent? = null) {
        ensureChannel(ctx)
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(title).setContentText(text)
            .setOngoing(ongoing).setAutoCancel(!ongoing)
            .setContentIntent(tap)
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
