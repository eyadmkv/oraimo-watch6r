package com.eyadmkv.watch6r

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotifyTest {
    @Test fun oneLineIsTheAppNameThenTheTitle() =
        assertEquals("WhatsApp: Sara", NotifyText.format("WhatsApp", "Sara"))

    @Test fun aBlankTitleSendsTheAppNameOnly() {
        assertEquals("WhatsApp", NotifyText.format("WhatsApp", ""))
        assertEquals("WhatsApp", NotifyText.format("WhatsApp", "   "))
    }

    @Test fun theLineNeverExceedsWhatTheBandAccepts() {
        val line = NotifyText.format("Messages", "x".repeat(500))
        assertTrue(line.length <= Protocol.MAX_MESSAGE_BYTES)
        assertEquals(Protocol.MAX_MESSAGE_BYTES, line.length)
        assertTrue(line.endsWith("..."))
        Protocol.messagePacket(line) // the builder the app already uses must accept it
    }

    @Test fun aTitleWithNoLatinLettersLeavesTheAppName() =
        assertEquals("WhatsApp", NotifyText.format("WhatsApp", "رسالة من أحمد"))

    @Test fun lineBreaksBecomeOneSpace() =
        assertEquals("Mail: a b", NotifyText.format("Mail", "a\n\nb"))

    @Test fun everythingSentIsPrintableAscii() {
        val line = NotifyText.format("تطبيق", "Café ☕ 50%")
        assertTrue(line.all { it.code in 0x20..0x7E })
        assertTrue(line.startsWith("Phone"))
    }

    @Test fun theAppsOwnAlertsAreNeverForwarded() =
        assertFalse(NotifyRules.shouldForward("com.eyadmkv.watch6r", "com.eyadmkv.watch6r", false, emptySet()))

    @Test fun ongoingNotificationsAreNeverForwarded() =
        assertFalse(NotifyRules.shouldForward("com.spotify.music", "com.eyadmkv.watch6r", true, emptySet()))

    @Test fun anEmptyListMeansEveryApp() =
        assertTrue(NotifyRules.shouldForward("com.whatsapp", "com.eyadmkv.watch6r", false, emptySet()))

    @Test fun aPickedListNarrowsIt() {
        val allowed = setOf("com.whatsapp")
        assertTrue(NotifyRules.shouldForward("com.whatsapp", "com.eyadmkv.watch6r", false, allowed))
        assertFalse(NotifyRules.shouldForward("com.instagram.android", "com.eyadmkv.watch6r", false, allowed))
    }

    @Test fun oneMessagePerAppPerWindow() {
        val t = NotifyRules.Throttle(windowMs = 4_000)
        assertTrue(t.allow("com.whatsapp", 1_000))
        assertFalse(t.allow("com.whatsapp", 2_000))
        assertFalse(t.allow("com.whatsapp", 4_999))
        assertTrue(t.allow("com.whatsapp", 5_000))
        assertTrue(t.allow("com.instagram.android", 2_000))
    }
}
