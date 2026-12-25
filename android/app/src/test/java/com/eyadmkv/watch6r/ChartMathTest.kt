package com.eyadmkv.watch6r

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The resting rate: a baseline only when there is enough data behind it. */
class ChartMathTest {
    private fun samples(n: Int, spanSeconds: Long, bpm: (Int) -> Int): List<Pair<Long, Int>> =
        (0 until n).map { i -> (1_000_000L + spanSeconds * i / maxOf(1, n - 1)) to bpm(i) }

    @Test fun anHourOfReadingsIsNotABaseline() {
        val hour = samples(12, 3600, { 90 })
        assertNull(ChartMath.restingHr(hour))
    }

    @Test fun aDayOfReadingsGivesTheLowEndNotTheAverage() {
        // 24 readings over 8 h: 20 around 90, four quiet ones around 58.
        val day = samples(24, 8 * 3600) { i -> if (i % 6 == 0) 58 else 90 }
        assertEquals(58, ChartMath.restingHr(day))
    }

    @Test fun enoughReadingsButTooShortASpanStillWaits() {
        val burst = samples(40, 1800, { 70 })
        assertNull(ChartMath.restingHr(burst))
    }

    @Test fun zeroReadingsAreIgnored() {
        val day = samples(40, 12 * 3600) { i -> if (i < 10) 0 else 64 }
        assertEquals(64, ChartMath.restingHr(day))
    }
}
