package com.eyadmkv.watch6r

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Payload parity with bridge/public_publisher.py (PublicPublisher). The expected JSON strings were produced
 * by running the Python class with a fake clock through the same sequence of calls. The constants (30 s cadence,
 * 300 s heart-rate and 900 s step limits), the header name and the URL are checked against the Python module too.
 */
class PublisherParityTest {
    private var now = 0L
    private val sent = ArrayList<JSONObject>()
    private fun publisher() = Publisher("https://eyadmkv.vercel.app/api/watch", "s", clockMs = { now }, send = { sent += it }).also { now = 0L }
    private fun same(expected: String?, actual: JSONObject?) {
        if (expected == null) { assertNull(actual); return }
        val e = JSONObject(expected)
        assertEquals("key count in $actual", e.length(), actual!!.length())
        for (k in e.keys()) {
            assertTrue("missing $k in $actual", actual.has(k))
            assertEquals("$k in $actual", e.isNull(k), actual.isNull(k))
            if (!e.isNull(k)) assertEquals("$k in $actual", e.get(k).toString(), actual.get(k).toString())
        }
    }

    @Test fun constantsMatchPython() {
        assertEquals(30_000L, Publisher.PUSH_INTERVAL_MS)
        assertEquals(300_000L, Publisher.HEART_RATE_MAX_AGE_MS)
        assertEquals(900_000L, Publisher.STEPS_MAX_AGE_MS)
        assertEquals("https://eyadmkv.vercel.app/api/watch", Config.DEFAULT_URL)
    }

    @Test fun empty() { same(null, publisher().buildPayload()) }

    @Test fun connectedBoth() {
        val p = publisher(); p.setConnected(true); now = 1000; p.updateSteps(1625); now = 10_000; p.updateHeartRate(72); now = 12_300
        same("""{"heart_rate":72,"heart_rate_age_s":2.3,"steps":1625,"steps_age_s":0.0}""", p.buildPayload())
    }

    @Test fun afterDropHeartRateGoneStepsAgeing() {
        val p = publisher(); p.setConnected(true); now = 1000; p.updateSteps(1625); now = 2000; p.updateHeartRate(72); p.setConnected(false)
        now = 100_000
        same("""{"heart_rate":null,"heart_rate_age_s":null,"steps":1625,"steps_age_s":99.0}""", p.buildPayload())
        now = 901_500
        same(null, p.buildPayload())
    }

    @Test fun heartRateStaleAfter300s() {
        val p = publisher(); p.setConnected(true); p.updateHeartRate(65); now = 299_000
        same("""{"heart_rate":65,"heart_rate_age_s":299.0,"steps":null,"steps_age_s":null}""", p.buildPayload())
        now = 300_500
        same(null, p.buildPayload())
    }

    @Test fun rounding() {
        val p = publisher(); p.setConnected(true); p.updateSteps(10); now = 5000; p.updateHeartRate(80); now = 7260
        same("""{"heart_rate":80,"heart_rate_age_s":2.3,"steps":10,"steps_age_s":0.0}""", p.buildPayload())
    }

    @Test fun tickSendsOnlyWhenLive() {
        val p = publisher()
        assertNull(p.tick()); assertEquals(0, sent.size)
        p.setConnected(true); p.updateSteps(5)
        assertEquals(5, p.tick()!!.getInt("steps")); assertEquals(1, sent.size)
    }
}
