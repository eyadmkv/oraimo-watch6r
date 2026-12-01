package com.eyadmkv.watch6r

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException

/**
 * Android counterpart of bridge/watch_manager.py + live.py: owns the one BLE connection,
 * keeps steps and heart rate fresh, and hands them to the Publisher.
 */
class WatchService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Watch link", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val n = notification(Status.line.value)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIF_ID, n)
        }
        if (job == null) {
            wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "watch6r:link")
                .apply { acquire() }
            Live.reset()
            job = scope.launch { runForever() }
            scope.launch {
                Status.line.collect {
                    getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(it))
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        Status.set("stopped")
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, WatchService::class.java).apply { action = ACTION_STOP }, PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Watch 6R publisher")
            .setContentText(text)
            .setContentIntent(open)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stop)
            .setOngoing(true)
            .build()
    }

    // -- connection loop (mirrors WatchManager._run) ---------------------------------------------

    private suspend fun runForever() {
        val secret = Config.secret(this)
        val publisher = if (secret.isBlank()) {
            Status.log("no secret set: watching only, not publishing")
            null
        } else {
            Publisher(Config.url(this), secret)
        }
        val pubJob = publisher?.start(scope)
        activePublisher = publisher
        var backoffIndex = 0
        try {
            while (currentCoroutineContext().isActive) {
                val link = GattLink(this)
                try {
                    Status.set("scanning")
                    val device = findWatch(this, 12_000)
                    if (device == null) {
                        Status.set("no watch found (is it connected to another device?)")
                        delay(SCAN_RETRY_MS)
                        continue
                    }
                    Status.set("connecting")
                    link.connect(device)
                    val manufacturer = String(link.read(Protocol.MANUFACTURER), Charsets.UTF_8)
                        .trim { it == '\u0000' || it.isWhitespace() }
                    if (manufacturer != Protocol.MANUFACTURER_NAME) {
                        throw IOException("unexpected manufacturer '$manufacturer'")
                    }
                    backoffIndex = 0
                    publisher?.setConnected(true)
                    Status.set("connected")
                    session(link, publisher)
                    Status.set("reconnecting")
                    delay(BACKOFF_MS[0])
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Status.set("error: ${e.message}")
                    delay(BACKOFF_MS[minOf(backoffIndex, BACKOFF_MS.size - 1)])
                    backoffIndex++
                } finally {
                    publisher?.setConnected(false)
                    withContext(NonCancellable) { link.close() }
                }
            }
        } finally {
            pubJob?.cancel()
            activePublisher = null
        }
    }

    /** Subscribes, runs the polling loops, and returns once the link drops. */
    private suspend fun session(link: GattLink, pub: Publisher?) = coroutineScope {
        val hr = HeartRateDriver(link)
        link.onNotify = { uuid, data ->
            when (uuid) {
                Protocol.FEE1 -> Protocol.liveSteps(data)?.let { Live.onSteps(it); pub?.updateSteps(it) }
                Protocol.FEA1 -> Protocol.compactSteps(data)?.let { Live.onSteps(it); pub?.updateSteps(it) }
                Protocol.HEART_RATE -> Protocol.heartRate(data)?.let {
                    if (hr.note(it)) { Live.onHeartRate(it); pub?.updateHeartRate(it) }
                }
            }
        }
        for (uuid in listOf(Protocol.FEE1, Protocol.FEA1, Protocol.HEART_RATE)) {
            try {
                link.subscribe(uuid)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Status.log("subscribe $uuid failed: ${e.message}")
            }
        }
        val jobs = listOf(
            launch { activityLoop(link, pub) },
            launch { hr.loop() },
        )
        try {
            link.disconnected.await()
        } finally {
            jobs.forEach { it.cancel() }
            withContext(NonCancellable) { hr.stopQuietly() } // stop the watch's sensor if we started it
        }
    }

    /** Read FEE1 on a timer so steps stay fresh even when the watch pushes nothing (live.py). */
    private suspend fun activityLoop(link: GattLink, pub: Publisher?) {
        delay(1_000)
        var failures = 0
        while (link.isConnected) {
            try {
                Protocol.liveSteps(link.read(Protocol.FEE1))?.let { Live.onSteps(it); pub?.updateSteps(it) }
                failures = 0
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures++
                if (failures == 1 || failures % 100 == 0) Status.log("activity poll failed: ${e.message} (x$failures)")
            }
            delay(ACTIVITY_POLL_MS)
        }
    }

    /** Port of LiveMonitor's heart-rate logic: re-trigger the sensor when readings go quiet. */
    private class HeartRateDriver(private val link: GattLink) {
        @Volatile private var lastSampleAt: Long? = null
        @Volatile private var lastTriggerAt: Long? = null
        @Volatile private var triggersWithoutSample = 0
        @Volatile private var measuring = false
        private var triggerFailures = 0

        private fun now() = SystemClock.elapsedRealtime()

        /** Called for every heart-rate notification. False means not a real reading. */
        fun note(bpm: Int): Boolean {
            if (!Protocol.plausibleBpm(bpm)) return false
            lastSampleAt = now()
            triggersWithoutSample = 0
            return true
        }

        private suspend fun trigger() {
            lastTriggerAt = now()
            triggersWithoutSample++
            link.write(Protocol.FEE2, Protocol.buildPacket(Protocol.HR_TRIGGER_COMMAND, byteArrayOf(1)))
            measuring = true
        }

        private suspend fun maybeTrigger() {
            val t = now()
            val quiet = lastSampleAt?.let { t - it } ?: Long.MAX_VALUE
            if (quiet < HR_STALE_AFTER_MS) return // readings are flowing; leave the sensor alone
            lastTriggerAt?.let { last ->
                val exp = minOf(maxOf(0, triggersWithoutSample - 1), 3)
                val backoff = minOf(HR_RETRIGGER_MIN_MS shl exp, HR_RETRIGGER_MAX_MS)
                if (t - last < backoff) return
            }
            try {
                trigger()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                triggerFailures++
                if (triggerFailures == 1 || triggerFailures % 100 == 0) {
                    Status.log("heart-rate trigger failed: ${e.message} (x$triggerFailures)")
                }
            }
        }

        suspend fun loop() {
            delay(2_000)
            while (link.isConnected) {
                maybeTrigger()
                delay(1_000)
            }
        }

        suspend fun stopQuietly() {
            if (!measuring || !link.isConnected) return
            measuring = false
            try {
                withTimeout(5_000) {
                    link.write(Protocol.FEE2, Protocol.buildPacket(Protocol.HR_TRIGGER_COMMAND, byteArrayOf(0)))
                }
            } catch (e: Exception) {
                Status.log("heart-rate stop failed: ${e.message}")
            }
        }
    }

    companion object {
        /** The running publisher, so the screen's "Publish now" button can reach it. Null when stopped. */
        @Volatile var activePublisher: Publisher? = null
        const val ACTION_STOP = "com.eyadmkv.watch6r.STOP"
        private const val CHANNEL = "watch6r"
        private const val NOTIF_ID = 1
        private const val SCAN_RETRY_MS = 15_000L
        private const val ACTIVITY_POLL_MS = 3_000L
        private const val HR_STALE_AFTER_MS = 20_000L
        private const val HR_RETRIGGER_MIN_MS = 15_000L
        private const val HR_RETRIGGER_MAX_MS = 120_000L
        private val BACKOFF_MS = longArrayOf(2_000, 5_000, 10_000, 15_000, 30_000, 60_000)
    }
}
