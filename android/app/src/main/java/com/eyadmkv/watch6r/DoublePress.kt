package com.eyadmkv.watch6r

import com.eyadmkv.watch6r.Protocol.WatchEvent

/**
 * A double-press is two frames of the same watch operation inside a short window; the second frame
 * runs its own mapping instead of the single-press one.
 *
 * [WINDOW_MS] is a starting point, not a measurement. WatchService logs every 0x67 transport frame as
 * "0x67 arg 0x.. N ms since the previous one", so one real double-tap on the band gives the number to
 * set here. Keep it well under a second: a longer window swallows two deliberate single presses.
 */
object DoublePress {
    const val WINDOW_MS = 400L
}

/** Remembers the last operation so the next frame can be judged against it. */
class DoublePressDetector(private val windowMs: Long = DoublePress.WINDOW_MS) {
    private var previous: WatchEvent? = null
    private var previousAtMs = 0L

    /**
     * True when [event] repeats the operation seen within [windowMs]. Every frame is remembered,
     * including the second of a double-press, so a third frame inside the same window is another
     * double rather than the start of a new sequence.
     */
    fun isDouble(event: WatchEvent, nowMs: Long): Boolean {
        val prev = previous
        val repeat = prev != null && prev == event && nowMs - previousAtMs in 0..windowMs
        previous = event
        previousAtMs = nowMs
        return repeat
    }

    /** Forgets the previous frame: a new connection must not inherit a gap from the old one. */
    fun reset() {
        previous = null
        previousAtMs = 0L
    }
}
