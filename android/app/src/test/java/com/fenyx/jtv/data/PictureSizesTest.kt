package com.fenyx.jtv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PictureSizesTest {

    @Test
    fun aPickedSizeStaysOnItsChannel() {
        val s = PictureSizes().pick("1", 3)
        assertEquals(3, s.sizeFor("1"))
        assertEquals(0, s.sizeFor("2"))
        assertTrue(s.hasOwn("1"))
        assertFalse(s.hasOwn("2"))
    }

    @Test
    fun pickingTheUsualSizeRemovesTheChannelsOwn() {
        assertEquals(PictureSizes(3), PictureSizes(3).pick("1", 4).pick("1", 3))
        // 1 is the old number for stretch (3).
        assertEquals(PictureSizes(1), PictureSizes(1).pick("1", 3))
    }

    @Test
    fun resetFollowsTheUsualSizeAgain() {
        val s = PictureSizes(4).pick("1", 3).pick("2", 5).reset("1")
        assertEquals(4, s.sizeFor("1"))
        assertEquals(5, s.sizeFor("2"))
        assertEquals(s, s.reset("unknown"))
    }

    @Test
    fun makeUsualAppliesToChannelsWithoutTheirOwn() {
        val s = PictureSizes().pick("1", 3).pick("2", 5).makeUsual("1")
        assertEquals(PictureSizes(3, mapOf("2" to 5)), s)
        assertEquals(3, s.sizeFor("1"))
        assertEquals(3, s.sizeFor("9"))
    }

    @Test
    fun withoutAChannelTheUsualSizeChanges() {
        val s = PictureSizes(0, mapOf("1" to 3))
        assertEquals(0, s.sizeFor(null))
        assertEquals(s.copy(usual = 4), s.pick(null, 4))
        assertEquals(s, s.reset(null))
    }

    @Test
    fun savedAndReadBack() {
        val s = PictureSizes(4).pick("143", 3).pick("1000001", 0)
        assertEquals("143:3,1000001:0", s.encodeOwn())
        assertEquals(s, PictureSizes.decode(4, s.encodeOwn()))
        assertEquals(PictureSizes(), PictureSizes.decode(null, null))
        assertEquals("", PictureSizes().encodeOwn())
    }

    @Test
    fun badDataIsSkipped() {
        val s = PictureSizes.decode(0, "1:3,,:4,5,6:x,7:99,8:-1,9:,10:99999999999, 11 : 5 ,\n")
        assertEquals(mapOf("1" to 3, "11" to 5), s.own)
        assertEquals(PictureSizes(), PictureSizes.decode(0, "{\"not\":\"ours\"}"))
    }

    @Test
    fun onlyTheNewestAreKept() {
        val max = PictureSizes.MAX_OWN
        val full = (1..max).fold(PictureSizes()) { s, i -> s.pick("$i", 3) }
        // Channel 1 is changed again, so 2 is now the oldest.
        val s = full.pick("1", 4).pick("new", 5)
        assertEquals(max, s.own.size)
        assertEquals(4, s.sizeFor("1"))
        assertFalse(s.hasOwn("2"))
        assertTrue(s.hasOwn("3") && s.hasOwn("new"))
        assertEquals(max, PictureSizes.decode(0, (1..5_000).joinToString(",") { "$it:3" }).own.size)
    }
}
