package com.eyadmkv.watch6r

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaughtTest {
    private val side = "fe ea 00 06 67 08"
    private val other = "fe ea 00 06 67 09"

    @Test fun survivesStorage() {
        val list = listOf(Taught("fe ea 20 06 67 03", "Side", Mapping(PhoneAction.TORCH)))
        assertEquals(list, Taught.decode(Taught.encode(list)))
    }

    @Test fun learnsOnlyANewFrameSeenTwice() {
        val l = Learner(0)
        // Real frame shapes: the learner only weighs frames a control could send, so the placeholders
        // this test used to carry are replaced with 6-byte frames rather than the words "noise"/"press".
        assertNull(l.feed("fe ea 00 06 62 11", 1_000))
        assertNull(l.feed("fe ea 00 06 62 11", 6_000))
        assertNull(l.feed("fe ea 00 06 62 11", 7_000))
        assertNull(l.feed(side, 8_000))
        assertEquals(side, l.feed(side, 9_000))
    }

    /** A name with a tab or a newline must not turn one row into two, or lose the rest of the list. */
    @Test fun aNameWithATabOrANewlineDoesNotCorruptTheList() {
        val list = listOf(
            Taught(side, "Side\tbutton", Mapping(PhoneAction.TORCH)),
            Taught(other, "Line\nbreak", Mapping(PhoneAction.RING)),
            Taught("fe ea 00 05 66", "Camera", Mapping(PhoneAction.CAMERA_NOTICE)),
        )
        val back = Taught.decode(Taught.encode(list))
        assertEquals(3, back.size)
        assertEquals(list.map { it.hex }, back.map { it.hex })
        assertEquals(list.map { it.mapping }, back.map { it.mapping })
        for (t in back) assertFalse(t.name, t.name.contains('\t') || t.name.contains('\n') || t.name.contains('\r'))
    }

    /** The mapping is stored as ACTION|argument, so a name carrying the same separator must survive it. */
    @Test fun aNameWithTheMappingSeparatorKeepsItsAction() {
        val t = Taught(side, "app|torch", Mapping(PhoneAction.WEB_LINK, "https://example.test/a|b"))
        assertEquals(listOf(t), Taught.decode(Taught.encode(listOf(t))))
    }

    @Test fun aCorruptLineIsDroppedRatherThanLosingEverything() {
        assertEquals(emptyList<Taught>(), Taught.decode("nonsense"))
        val one = Taught.decode("garbage\nfe ea 00 06 67 08\tSide\tTORCH|")
        assertEquals(1, one.size)
        assertEquals(Mapping(PhoneAction.TORCH), one[0].mapping)
    }

    @Test fun oneFrameIsNeverEnough() {
        val l = Learner(0)
        assertNull(l.feed(side, 6_000))
    }

    /** Chatter from the quiet window stays out, even when it comes back after the window. */
    @Test fun backgroundChatterIsNeverLearned() {
        val l = Learner(0)
        assertNull(l.feed(other, 1_000))
        assertNull(l.feed(other, 6_000))
        assertNull(l.feed(other, 7_000))
        assertNull(l.feed(side, 8_000))
        assertEquals(side, l.feed(side, 9_000))
    }

    /**
     * 0x33 is the battery query: its reply is six bytes with the charge level in the last one, so the
     * bytes change and a taught frame like that would fire once and never again.
     */
    @Test fun aDataReplyIsNotLearnable() {
        assertFalse(Taught.canLearn("fe ea 00 06 33 57"))
        assertFalse(Taught.canLearn("fe ea 00 0b 73 01 02 03 04 05 06"))
        assertFalse(Taught.canLearn(""))
        assertFalse(Taught.canLearn("zz zz"))
        assertTrue(Taught.canLearn(side))
        assertTrue(Taught.canLearn("fe ea 00 05 66"))
        val l = Learner(0)
        assertNull(l.feed("fe ea 00 06 33 57", 6_000))
        assertNull(l.feed("fe ea 00 06 33 57", 7_000))
    }

    @Test fun eachTaughtFrameKeepsItsOwnAction() {
        val torch = Taught(side, "Side", Mapping(PhoneAction.TORCH))
        val ring = Taught(other, "Other", Mapping(PhoneAction.RING))
        val list = listOf(torch, ring)
        assertEquals(torch, Taught.match(list, side))
        assertEquals(ring, Taught.match(list, other))
        assertNull(Taught.match(list, "fe ea 00 06 67 0a"))
        assertNull(Taught.match(list, "fe ea 00 06 67"))
        assertNull(Taught.match(emptyList(), side))
    }

    @Test fun aRemovedFrameStopsFiring() {
        val t = Taught(side, "Side", Mapping(PhoneAction.TORCH))
        val after = listOf(t).filter { it.hex != t.hex }
        assertNull(Taught.match(after, side))
    }

    @Test fun teachDisarmsOnceItHasTheFrame() {
        Teach.stop()
        var got: String? = null
        Teach.start(0, onFound = { got = it })
        assertTrue(Teach.isArmed())
        assertTrue(Teach.feed(side, 6_000))
        assertTrue(Teach.feed(side, 6_200))
        assertEquals(side, got)
        assertFalse(Teach.isArmed())
        // Disarmed: the same frame is a control again, not something to learn.
        assertFalse(Teach.feed(side, 7_000))
        Teach.stop()
    }

    @Test fun aDroppedLinkDisarmsTeach() {
        Teach.stop()
        var cancelled = 0
        Teach.start(0, onFound = {}, onCancelled = { cancelled++ })
        assertTrue(Teach.isArmed())
        Teach.abort()
        assertFalse(Teach.isArmed())
        assertEquals(1, cancelled)
        assertFalse(Teach.feed(side, 6_000))
        Teach.stop()
    }

    @Test fun everyQueryCommandIsKnownToBeData() {
        for (c in WatchSync.SETTING_COMMANDS) assertTrue("setting $c", c in Protocol.DATA_COMMANDS)
        for (c in listOf(38, 50, 51, 53, 55, 89)) assertTrue("query $c", c in Protocol.DATA_COMMANDS)
    }
}
