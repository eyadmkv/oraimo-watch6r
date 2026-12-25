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
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.time.LocalDate
import java.time.LocalTime

/** Requests the screens can make of the running service. */
sealed class Cmd {
    object SyncNow : Cmd()
    object PublishNow : Cmd()
    object StopFindPhone : Cmd()
    object RingPhone : Cmd()
    class SendText(val text: String, val icon: Int = 1) : Cmd()
    object PingWatch : Cmd()
    /** A reading the user asked for by tapping; nothing else may start a sensor. */
    class Measure(val vital: VitalRead) : Cmd()
}

/**
 * Android counterpart of bridge/watch_manager.py + live.py: owns the one BLE connection, keeps steps and
 * heart rate fresh, reads everything else the bridge reads, stores history, raises alerts, and hands the
 * live values to the Publisher.
 */
class WatchService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private lateinit var db: HistoryDb
    private lateinit var phone: PhoneActions
    @Volatile private var session: WatchSession? = null
    @Volatile private var lastConnectedAt = SystemClock.elapsedRealtime()
    @Volatile private var disconnectAlerted = false
    @Volatile private var batteryArmed = true

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        db = HistoryDb(this)
        phone = PhoneActions(this, scope)
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Watch link", NotificationManager.IMPORTANCE_LOW))
        Alerts.ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Config.setWantRunning(this, false)
            stopSelf()
            return START_NOT_STICKY
        }
        Config.setWantRunning(this, true)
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
            AppState.reset()
            job = scope.launch { runForever() }
            scope.launch {
                Status.line.collect { getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(it)) }
            }
            scope.launch { commandLoop() }
            scope.launch { disconnectWatchdog() }
            scope.launch { widgetLoop() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        phone.release()
        scope.cancel()
        HomeWidget.publish(this, AppState.data.value.copy(connected = false))
        wakeLock?.let { if (it.isHeld) it.release() }
        db.close()
        Status.set("stopped")
        AppState.reset()
        super.onDestroy()
    }

    /** Redraws the widget when the connection changes, and every 30 s otherwise. */
    private suspend fun widgetLoop() {
        var last: Boolean? = null
        var waited = 0
        while (true) {
            val d = AppState.data.value
            if (d.connected != last || waited >= 30) { HomeWidget.publish(this, d); last = d.connected; waited = 0 }
            delay(2_000); waited += 2
        }
    }

    @Suppress("DEPRECATION")
    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(
            this, 1, Intent(this, WatchService::class.java).apply { action = ACTION_STOP }, PendingIntent.FLAG_IMMUTABLE,
        )
        val d = AppState.data.value
        val extra = buildList {
            d.battery?.let { add("battery $it%") }
            d.hr?.let { add("$it bpm") }
        }.joinToString(" \u00B7 ")
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Watch")
            .setContentText(if (extra.isEmpty()) text else "$text \u00B7 $extra")
            .setContentIntent(open)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stop)
            .setOngoing(true)
            .build()
    }

    // -- connection loop (mirrors WatchManager._run) ---------------------------------------------

    private suspend fun runForever() {
        val secret = Config.secret(this)
        val publisher = when {
            !Config.publishEnabled(this) -> { Status.log("publishing is off: watching only"); null }
            secret.isBlank() -> { Status.log("no secret set: watching only, not publishing"); null }
            else -> Publisher(Config.url(this), secret, onResult = { ok, detail ->
                AppState.update { it.copy(lastPushAtMs = SystemClock.elapsedRealtime(), lastPushOk = ok, lastPushDetail = detail) }
            })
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
                    lastConnectedAt = SystemClock.elapsedRealtime()
                    disconnectAlerted = false
                    val name = runCatching { device.name }.getOrNull()
                    AppState.update { it.copy(connected = true, watchName = name) }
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
                    session = null
                    AppState.update { it.copy(connected = false, hr = null) }
                    withContext(NonCancellable) { link.close() }
                }
            }
        } finally {
            pubJob?.cancel()
            activePublisher = null
        }
    }

    /** Subscribes, runs the polling loops, and returns once the link drops. */
    /** Wall-clock ms of the previous 0x67 transport frame, for the measured double-tap gap. */
    private var lastTransportMs = 0L

    /** Two frames of the same operation inside DoublePress.WINDOW_MS are one double-press. */
    private val doublePress = DoublePressDetector()

    /** Hex of every unhandled packet already logged, so a repeat is silent. */
    private val seenUnknown = java.util.Collections.synchronizedSet(HashSet<String>())

    private suspend fun session(link: GattLink, pub: Publisher?) = coroutineScope {
        // A gap measured on the old connection must not decide the first press on the new one.
        doublePress.reset()
        lastTransportMs = 0L
        val ws = WatchSession(link) { packet ->
            // A blood-oxygen or stress reading the band took on its own arrives here, not as a reply
            // to anything this app sent: 0x6B carries the percent, 0xB9 11 00 the stress score.
            val vital = when (packet.command) {
                Protocol.SPO2_MEASURE_COMMAND -> {
                    val pct = Decoders.spo2Live(packet.payload)
                    if (pct == null) {
                        Status.log("blood oxygen: the band reported no reading")
                    } else {
                        val now = System.currentTimeMillis()
                        db.putSpo2(listOf(Spo2Reading(pct, now)))
                        Config.noteReading(this@WatchService, VitalRead.SPO2)
                        AppState.update {
                            it.copy(
                                measuring = null, measureFailed = null,
                                measureValues = it.measureValues + (VitalRead.SPO2 to pct),
                                measureValueAtMs = it.measureValueAtMs + (VitalRead.SPO2 to now),
                            )
                        }
                        Status.log("blood oxygen: $pct%")
                    }
                    true
                }
                Protocol.STRESS_COMMAND -> {
                    val score = Decoders.stressMeasure(packet.payload)
                    if (score == null) false else {
                        val now = System.currentTimeMillis()
                        db.putStress(listOf(StressReading(score, now)))
                        Config.noteReading(this@WatchService, VitalRead.STRESS)
                        AppState.update {
                            it.copy(
                                measuring = null, measureFailed = null,
                                measureValues = it.measureValues + (VitalRead.STRESS to score),
                                measureValueAtMs = it.measureValueAtMs + (VitalRead.STRESS to now),
                            )
                        }
                        Status.log("stress: $score")
                        true
                    }
                }
                else -> false
            }
            val event = if (vital) null else Protocol.decodeWatchEvent(packet.raw)
            if (event != null) {
                val now = System.currentTimeMillis()
                val double = doublePress.isDouble(event, now)
                // Timestamp every 0x67 transport frame and log the gap since the previous one:
                // the double-press window has to come from a measured tap gap, not a guess.
                if (packet.raw.size == 6 && packet.raw[4] == 0x67.toByte()) {
                    val gap = if (lastTransportMs == 0L) -1 else now - lastTransportMs
                    lastTransportMs = now
                    Status.log("0x67 arg 0x%02x  %s%s".format(
                        packet.raw[5].toInt() and 0xFF,
                        if (gap < 0) "first frame" else "$gap ms since the previous one",
                        if (double) "  double-press" else ""))
                }
                phone.handle(event, double)
            }
            // A chatty link sends the same unhandled packet over and over; log each distinct
            // one once, so the log stays readable and the first sight of a new one still shows.
            else {
                val hex = packet.raw.joinToString(" ") { "%02x".format(it) }
                if (seenUnknown.add(hex)) Status.log("watch: unknown packet $hex")
                if (!Teach.feed(hex, SystemClock.elapsedRealtime())) {
                    Taught.match(Config.taught(this@WatchService), hex)?.let { phone.handle(it) }
                }
            }
        }
        session = ws
        val hr = HeartRateDriver(ws, link)
        link.onNotify = { uuid, data ->
            when (uuid) {
                Protocol.FEE1 -> Protocol.liveActivity(data)?.let { onActivity(it, pub) }
                Protocol.FEA1 -> Protocol.compactSteps(data)?.let { onSteps(it, pub) }
                Protocol.FEE3 -> ws.onFee3(data)
                Protocol.HEART_RATE -> Protocol.heartRate(data)?.let {
                    if (hr.note(it)) {
                        AppState.onHeartRate(it); pub?.updateHeartRate(it)
                        db.addHeartRateThrottled(System.currentTimeMillis() / 1000, it)
                    }
                }
            }
        }
        for (uuid in listOf(Protocol.FEE3, Protocol.FEE1, Protocol.FEA1, Protocol.HEART_RATE)) {
            try {
                link.subscribe(uuid)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Status.log("subscribe $uuid failed: ${e.message}")
            }
        }
        // The band loses its clock while it is off, and every record it keeps is stamped with that clock, so the
        // vendor app re-stamps it on each connection. Bare write: 0x31 has no reply, and a band that refuses it
        // must still sync its data, so a failure here is logged and nothing else.
        try {
            ws.write(Protocol.syncTimePacket())
            Status.log("clock sent: ${LocalTime.now().withNano(0)}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Status.log("clock sync failed: ${e.message}")
        }
        val sync = WatchSync(link, ws, db, applicationContext)
        syncer = sync
        val jobs = listOf(
            launch { activityLoop(link, pub) },
            launch { hr.loop() },
            launch { delay(2_500); runSync(sync); periodicLoop(link, sync) },
        )
        try {
            link.disconnected.await()
        } finally {
            jobs.forEach { it.cancel() }
            syncer = null
            // A teach dialog must never outlive the link: disarm it and let the screen close itself.
            if (Teach.isArmed()) {
                Teach.abort()
                Status.log("watch: link dropped while teaching")
            }
            withContext(NonCancellable) { hr.stopQuietly() } // stop the watch's sensor if we started it
        }
    }

    @Volatile private var syncer: WatchSync? = null

    private suspend fun runSync(sync: WatchSync) {
        try {
            sync.run()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Status.log("sync failed: ${e.message}")
        }
    }

    /** Battery every 5 minutes, a full re-sync every 6 hours, and old rows trimmed once a day. */
    private suspend fun periodicLoop(link: GattLink, sync: WatchSync) {
        var sinceFull = 0
        while (link.isConnected) {
            delay(BATTERY_POLL_MS)
            sync.readBattery()?.let { checkBattery(it) }
            sinceFull++
            if (sinceFull >= 72) { sinceFull = 0; runSync(sync); db.prune(now = System.currentTimeMillis() / 1000) }
        }
    }

    private fun onActivity(a: LiveActivity, pub: Publisher?) {
        AppState.onActivity(a); pub?.updateSteps(a.steps)
        afterSteps(a)
    }

    private fun onSteps(n: Int, pub: Publisher?) {
        AppState.onSteps(n); pub?.updateSteps(n)
    }

    @Volatile private var lastDayWrite = 0L

    private fun afterSteps(a: LiveActivity) {
        val nowMs = SystemClock.elapsedRealtime()
        if (nowMs - lastDayWrite > 30_000) {
            lastDayWrite = nowMs
            runCatching { db.putDay(LocalDate.now(), a.steps, a.distanceM, a.calories, System.currentTimeMillis() / 1000) }
        }
        val goal = AppState.data.value.goal ?: return
        val today = LocalDate.now()
        if (a.steps >= goal && Config.alertGoal(this) && Config.lastGoalAlertDay(this) != today.toString()) {
            Config.setLastGoalAlertDay(this, today)
            Alerts.post(this, Alerts.ID_GOAL, "Step goal reached", "%,d steps today (goal %,d).".format(a.steps, goal))
        }
    }

    private fun checkBattery(pct: Int) {
        val (fire, armed) = Alerts.batteryAlertDecision(pct, batteryArmed)
        batteryArmed = armed
        if (fire && Config.alertBattery(this)) {
            Alerts.post(this, Alerts.ID_BATTERY, "Watch battery low", "The watch is at $pct%.")
        }
    }

    /** Fires one alert when the watch has been gone more than 10 minutes. */
    private suspend fun disconnectWatchdog() {
        while (currentCoroutineContext().isActive) {
            delay(30_000)
            if (AppState.data.value.connected) { lastConnectedAt = SystemClock.elapsedRealtime(); continue }
            if (!disconnectAlerted && Config.alertDisconnect(this) &&
                SystemClock.elapsedRealtime() - lastConnectedAt > DISCONNECT_ALERT_MS
            ) {
                disconnectAlerted = true
                Alerts.post(this, Alerts.ID_DISCONNECT, "Watch disconnected", "No link to the watch for over 10 minutes.")
            }
        }
    }

    private suspend fun commandLoop() {
        Commands.flow.collect { cmd ->
            scope.launch {
                try {
                    when (cmd) {
                        Cmd.StopFindPhone -> phone.stopRinging()
                        Cmd.RingPhone -> phone.startRinging()
                        Cmd.PublishNow -> {
                            val p = activePublisher
                            if (p == null) Status.log("publish now: publishing is off or no secret is set") else p.pushNow()
                        }
                        Cmd.SyncNow -> {
                            val s = syncer
                            if (s == null) Status.log("sync: the watch is not connected") else runSync(s)
                        }
                        is Cmd.SendText -> sendText(cmd.text, cmd.icon)
                        Cmd.PingWatch -> sendText("Find my watch: it is here?", 1)
                        is Cmd.Measure -> startMeasure(cmd.vital)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Status.log("command failed: ${e.message}")
                }
            }
        }
    }

    /**
     * Start one sensor, because the user tapped for that reading in this moment. There is no automatic
     * caller: a sync never comes through here. The band reports once when it is done; if nothing comes
     * back inside the read's window the UI says so instead of spinning.
     */
    private fun startMeasure(vital: VitalRead) {
        val ws = session
        if (ws == null) { Status.log("${vital.label()}: the watch is not connected"); return }
        if (AppState.data.value.measuring != null) { Status.log("a reading is already running"); return }
        val packet = when (vital) {
            VitalRead.SPO2 -> Protocol.buildPacket(Protocol.SPO2_MEASURE_COMMAND, Protocol.spo2MeasureRequest())
            VitalRead.STRESS -> Protocol.buildPacket(Protocol.STRESS_COMMAND, Protocol.stressMeasureRequest())
            else -> return
        }
        AppState.update {
            it.copy(measuring = vital, measureStartedAtMs = System.currentTimeMillis(), measureFailed = null)
        }
        measureJob?.cancel()
        measureJob = scope.launch {
            try {
                ws.write(packet)
                Status.log("${vital.label()}: asked the watch for a reading")
                delay(vital.timeoutMs)
                if (AppState.data.value.measuring == vital) {
                    AppState.update { it.copy(measuring = null, measureFailed = vital) }
                    Status.log("${vital.label()}: the watch did not answer within ${vital.timeoutMs / 1000} s")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppState.update { it.copy(measuring = null, measureFailed = vital) }
                Status.log("${vital.label()}: the reading did not start (${e.message ?: e.javaClass.simpleName})")
            }
        }
    }

    @Volatile private var measureJob: Job? = null

    private suspend fun sendText(text: String, icon: Int) {
        val ws = session
        if (ws == null) { Status.log("send text: the watch is not connected"); return }
        val packet = try { Protocol.messagePacket(text, icon) } catch (e: IllegalArgumentException) {
            Status.log("send text: ${e.message}"); return
        }
        ws.write(packet)
        Status.log("sent text to watch (display is not confirmed by the watch)")
    }

    /** Read FEE1 on a timer so steps stay fresh even when the watch pushes nothing (live.py). */
    private suspend fun activityLoop(link: GattLink, pub: Publisher?) {
        delay(1_000)
        var failures = 0
        while (link.isConnected) {
            try {
                Protocol.liveActivity(link.read(Protocol.FEE1))?.let { onActivity(it, pub) }
                failures = 0
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures++
                if (failures == 1 || failures % 100 == 0) Status.log("activity poll failed: ${e.message} (x$failures)")
            }
            delay(Config.stepIntervalS(this) * 1000L)
        }
    }

    /** Port of LiveMonitor's heart-rate logic: re-trigger the sensor when readings go quiet. */
    private inner class HeartRateDriver(private val ws: WatchSession, private val link: GattLink) {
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

        private fun allowed(): Boolean {
            if (!Config.keepHeartRate(this@WatchService)) return false
            val b = AppState.data.value.battery
            return !(Config.hrBatteryGuard(this@WatchService) && b != null && b < HR_MIN_BATTERY)
        }

        private suspend fun trigger() {
            lastTriggerAt = now()
            triggersWithoutSample++
            ws.write(Protocol.buildPacket(Protocol.HR_TRIGGER_COMMAND, byteArrayOf(1)))
            measuring = true
        }

        private suspend fun maybeTrigger() {
            if (!allowed()) { if (measuring) stopQuietly(); return }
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
                withTimeout(5_000) { ws.write(Protocol.buildPacket(Protocol.HR_TRIGGER_COMMAND, byteArrayOf(0))) }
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
        private const val HR_STALE_AFTER_MS = 20_000L
        private const val HR_RETRIGGER_MIN_MS = 15_000L
        private const val HR_RETRIGGER_MAX_MS = 120_000L
        private const val HR_MIN_BATTERY = 20
        private const val BATTERY_POLL_MS = 300_000L
        private const val DISCONNECT_ALERT_MS = 600_000L
        private val BACKOFF_MS = longArrayOf(2_000, 5_000, 10_000, 15_000, 30_000, 60_000)
    }
}

object Commands {
    val flow = MutableSharedFlow<Cmd>(extraBufferCapacity = 16)
    fun send(cmd: Cmd) { flow.tryEmit(cmd) }
}
