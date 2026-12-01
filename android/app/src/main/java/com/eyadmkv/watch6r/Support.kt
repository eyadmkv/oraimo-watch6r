package com.eyadmkv.watch6r

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** URL and shared secret live in app-private storage; nothing secret is in the source. */
object Config {
    const val DEFAULT_URL = "https://eyadmkv.vercel.app/api/watch"

    private fun prefs(c: Context) = c.getSharedPreferences("watch6r", Context.MODE_PRIVATE)

    fun url(c: Context): String = prefs(c).getString("url", DEFAULT_URL)?.ifBlank { DEFAULT_URL } ?: DEFAULT_URL
    fun secret(c: Context): String = prefs(c).getString("secret", "") ?: ""

    fun save(c: Context, url: String, secret: String) {
        prefs(c).edit().putString("url", url.trim()).putString("secret", secret.trim()).apply()
    }
}

/** Latest values read from the watch, for the on-screen readout. Separate from what gets published. */
object Live {
    @Volatile private var hr: Int? = null
    @Volatile private var hrAt = 0L
    @Volatile private var steps: Int? = null
    @Volatile private var stepsAt = 0L

    fun onHeartRate(bpm: Int) { hr = bpm; hrAt = SystemClock.elapsedRealtime() }
    fun onSteps(n: Int) { steps = n; stepsAt = SystemClock.elapsedRealtime() }
    fun reset() { hr = null; steps = null }

    /** Latest heart rate and its age in whole seconds, or null if none has arrived yet. */
    fun heartRateReading(): Pair<Int, Long>? {
        val h = hr ?: return null
        return h to (SystemClock.elapsedRealtime() - hrAt) / 1000
    }

    /** Latest step count and its age in whole seconds, or null if none has arrived yet. */
    fun stepsReading(): Pair<Int, Long>? {
        val s = steps ?: return null
        return s to (SystemClock.elapsedRealtime() - stepsAt) / 1000
    }

    fun describe(): String {
        val now = SystemClock.elapsedRealtime()
        val h = hr
        val s = steps
        val hrText = if (h == null) "waiting for a reading" else "$h bpm (${(now - hrAt) / 1000} s ago)"
        val stText = if (s == null) "waiting for the watch" else "$s (${(now - stepsAt) / 1000} s ago)"
        return "Heart rate: $hrText\nSteps: $stText"
    }
}

/** Process-wide status the service writes and the activity displays. */
object Status {
    val line = MutableStateFlow("stopped")
    val lines = MutableStateFlow<List<String>>(emptyList())
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun log(msg: String) {
        val stamp = synchronized(fmt) { fmt.format(Date()) }
        lines.update { (it + "$stamp $msg").takeLast(60) }
    }

    fun set(state: String) {
        line.value = state
        log(state)
    }
}
