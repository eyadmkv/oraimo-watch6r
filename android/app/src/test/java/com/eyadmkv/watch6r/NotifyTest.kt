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

    @Test fun anArabicTitleArrivesAsReadableLatin() =
        assertEquals("WhatsApp: rsala mn ahmd", NotifyText.format("WhatsApp", "رسالة من أحمد"))

    @Test fun arabicDigitsAndPunctuationSurvive() =
        assertEquals("Bank: 123, 50%", NotifyText.format("Bank", "١٢٣، ٥٠٪"))

    @Test fun theShortVowelsAreDroppedRatherThanWrittenOut() =
        assertEquals("WhatsApp: mhmd", NotifyText.format("WhatsApp", "مُحَمَّد"))

    @Test fun aCharacterTheMappingCannotCoverStillProducesText() {
        // Nothing is dropped to empty: a title the mapping cannot read still reaches the band.
        assertEquals("Mail: ?????", NotifyText.format("Mail", "こんにちは"))
        assertTrue(NotifyText.format("Mail", "🎉").isNotBlank())
    }

    @Test fun oneEmojiIsOnePlaceholderNotTwo() {
        // An emoji is a surrogate pair in the string but one character on screen, so it must not
        // cost two question marks.
        assertEquals("WhatsApp: rsala mn ahmd ?", NotifyText.format("WhatsApp", "رسالة من أحمد 🎉"))
        assertEquals("WhatsApp: tm ?? bnjah", NotifyText.format("WhatsApp", "تم 🎉🎉 بنجاح"))
        assertEquals("WhatsApp: sara: wslt ?", NotifyText.format("WhatsApp", "سارة: وصلت 👍"))
    }

    @Test fun aMixedTitleKeepsItsLatinWordsAsTheyAre() {
        assertEquals("WhatsApp: rsala mn Ahmed", NotifyText.format("WhatsApp", "رسالة من Ahmed"))
        assertEquals("WhatsApp: Ahmed: rsala", NotifyText.format("WhatsApp", "Ahmed: رسالة"))
        assertEquals("WhatsApp: order 4521 wslt", NotifyText.format("WhatsApp", "order 4521 وصلت"))
    }

    @Test fun accentedLatinKeepsItsLetter() =
        assertEquals("Mail: Cafe ? 50%", NotifyText.format("Mail", "Café ☕ 50%"))

    @Test fun aLongArabicTitleIsCutBetweenWordsNotInsideOne() {
        // Long enough that the Latin form passes the room the frame leaves after the app name.
        val title = "رسالة طويلة جدا من شخص ما عن شيء ما حدث اليوم في الصباح ".repeat(3).trim()
        val line = NotifyText.format("WhatsApp", title)
        assertTrue(line.length <= Protocol.MAX_MESSAGE_BYTES)
        assertTrue(line.endsWith("..."))
        val body = line.removePrefix("WhatsApp: ").removeSuffix("...")
        val full = NotifyText.latin(title)
        assertTrue(full.startsWith(body))
        // The cut landed on a space, so the next character of the whole title starts a new word.
        assertEquals(' ', full[body.length])
        Protocol.messagePacket(line)
    }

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
