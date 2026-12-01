package com.eyadmkv.watch6r

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Port of bridge/public_publisher.py. Posts the latest heart rate and steps, each with its age,
 * on a fixed timer, so the site can refuse to show a heart rate that is no longer live.
 */
class Publisher(private val url: String, private val secret: String) {
    private class Snap(val hr: Int?, val hrAgeMs: Long, val steps: Int?, val stepsAgeMs: Long)

    private val lock = Any()
    private var connected = false
    private var heartRate: Int? = null
    private var heartRateAt = 0L
    private var steps: Int? = null
    private var stepsAt = 0L
    private var lastOk: Boolean? = null

    fun setConnected(value: Boolean) {
        synchronized(lock) {
            connected = value
            if (!value) heartRate = null // a sensor reading is only live while the watch is connected
        }
    }

    fun updateHeartRate(bpm: Int) {
        synchronized(lock) { heartRate = bpm; heartRateAt = SystemClock.elapsedRealtime() }
    }

    fun updateSteps(value: Int) {
        synchronized(lock) { steps = value; stepsAt = SystemClock.elapsedRealtime() }
    }

    /** What to send now, or null when there is nothing live to say. */
    fun buildPayload(): JSONObject? {
        val now = SystemClock.elapsedRealtime()
        val s = synchronized(lock) {
            if (connected && steps != null) stepsAt = now // connected means the count is current
            Snap(heartRate, now - heartRateAt, steps, now - stepsAt)
        }
        val hr = if (s.hr == null || s.hrAgeMs > HEART_RATE_MAX_AGE_MS) null else s.hr
        val st = if (s.steps == null || s.stepsAgeMs > STEPS_MAX_AGE_MS) null else s.steps
        if (hr == null && st == null) return null
        return JSONObject().apply {
            put("heart_rate", hr ?: JSONObject.NULL)
            put("heart_rate_age_s", if (hr == null) JSONObject.NULL else seconds(s.hrAgeMs))
            put("steps", st ?: JSONObject.NULL)
            put("steps_age_s", if (st == null) JSONObject.NULL else seconds(s.stepsAgeMs))
        }
    }

    private fun seconds(ms: Long): Double = Math.round(ms / 100.0) / 10.0

    fun start(scope: CoroutineScope): Job = scope.launch(Dispatchers.IO) {
        while (isActive) {
            buildPayload()?.let { push(it) }
            delay(PUSH_INTERVAL_MS)
        }
    }

    /** Push right now, on demand. Unlike the timer, this always reports what happened. */
    suspend fun pushNow() = withContext(Dispatchers.IO) {
        val payload = buildPayload()
        if (payload == null) {
            Status.log("publish now: nothing live to send yet")
            return@withContext
        }
        try {
            post(payload)
            Status.log("publish now: sent $payload")
        } catch (e: Exception) {
            Status.log("publish now failed (${e.message ?: e.javaClass.simpleName})")
        }
    }

    private fun push(payload: JSONObject) {
        try {
            post(payload)
            report(true, "")
        } catch (e: Exception) { // a failed push must never disturb the watch connection
            report(false, e.message ?: e.javaClass.simpleName)
        }
    }

    private fun report(ok: Boolean, detail: String) {
        if (ok == lastOk) return
        lastOk = ok
        if (ok) Status.log("publishing to $url") else Status.log("push failed ($detail); will keep retrying")
    }

    private fun post(payload: JSONObject) {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("X-Secret", secret)
            conn.setRequestProperty("User-Agent", "watch6r-android/1.0")
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            conn.inputStream.close()
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        const val PUSH_INTERVAL_MS = 30_000L
        const val HEART_RATE_MAX_AGE_MS = 300_000L
        const val STEPS_MAX_AGE_MS = 900_000L
    }
}
