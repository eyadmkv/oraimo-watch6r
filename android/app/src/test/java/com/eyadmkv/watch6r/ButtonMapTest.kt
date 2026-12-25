package com.eyadmkv.watch6r

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ButtonMapTest {
    @Test fun mappingSurvivesStorage() {
        val m = Mapping(PhoneAction.WEB_LINK, "https://example.com/a?b=1|2")
        assertEquals(m, Mapping.decode(m.encode(), Mapping(PhoneAction.NOTHING)))
    }

    @Test fun unknownStoredValueFallsBack() {
        val fallback = Mapping(PhoneAction.RING)
        assertEquals(fallback, Mapping.decode(null, fallback))
        assertEquals(fallback, Mapping.decode("GONE|x", fallback))
    }

    @Test fun oldMediaSwitchOffStaysOff() {
        assertEquals(PhoneAction.NOTHING, ButtonMap.default(Protocol.WatchEvent.PLAY_PAUSE, false).action)
        assertEquals(PhoneAction.RING, ButtonMap.default(Protocol.WatchEvent.FIND_PHONE, false).action)
    }

    @Test fun onlyHttpsLinks() {
        assertTrue(ButtonMap.isValidLink("https://example.com/hook"))
        assertFalse(ButtonMap.isValidLink("http://example.com"))
        assertFalse(ButtonMap.isValidLink("example.com"))
    }
}
