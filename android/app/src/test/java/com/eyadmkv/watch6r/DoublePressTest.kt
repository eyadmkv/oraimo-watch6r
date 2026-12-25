package com.eyadmkv.watch6r

import com.eyadmkv.watch6r.Protocol.WatchEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DoublePressTest {
    private val next = WatchEvent.NEXT_TRACK
    private val up = WatchEvent.VOLUME_UP

    @Test fun aFirstFrameIsNeverADouble() {
        assertFalse(DoublePressDetector().isDouble(next, 1_000))
    }

    @Test fun twoFramesOfTheSameOperationInsideTheWindowAreADouble() {
        val d = DoublePressDetector(windowMs = 400)
        assertFalse(d.isDouble(next, 1_000))
        assertTrue(d.isDouble(next, 1_250))
    }

    @Test fun theEdgeOfTheWindowStillCounts() {
        val d = DoublePressDetector(windowMs = 400)
        assertFalse(d.isDouble(next, 1_000))
        assertTrue(d.isDouble(next, 1_400))
    }

    @Test fun aSlowerSecondPressIsNotADouble() {
        val d = DoublePressDetector(windowMs = 400)
        assertFalse(d.isDouble(next, 1_000))
        assertFalse(d.isDouble(next, 1_401))
    }

    @Test fun twoDifferentOperationsAreNotADouble() {
        val d = DoublePressDetector(windowMs = 400)
        assertFalse(d.isDouble(next, 1_000))
        assertFalse(d.isDouble(up, 1_100))
    }

    @Test fun aThirdFrameInsideTheWindowIsAnotherDouble() {
        val d = DoublePressDetector(windowMs = 400)
        assertFalse(d.isDouble(next, 1_000))
        assertTrue(d.isDouble(next, 1_200))
        assertTrue(d.isDouble(next, 1_400))
    }

    @Test fun resetForgetsThePreviousFrame() {
        val d = DoublePressDetector(windowMs = 400)
        assertFalse(d.isDouble(next, 1_000))
        d.reset()
        assertFalse(d.isDouble(next, 1_100))
    }

    @Test fun theDefaultWindowIsTheDocumentedConstant() {
        assertEquals(400L, DoublePress.WINDOW_MS)
        val d = DoublePressDetector()
        assertFalse(d.isDouble(next, 0))
        assertTrue(d.isDouble(next, DoublePress.WINDOW_MS))
    }
}
