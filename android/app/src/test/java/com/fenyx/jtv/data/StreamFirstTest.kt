package com.fenyx.jtv.data

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class StreamFirstTest {
    private var now = 1_000L
    private val real = StreamFirst.clock
    @Before fun fakeClock() { StreamFirst.clock = { now }; StreamFirst.end() }
    @After fun restore() { StreamFirst.end(); StreamFirst.clock = real }

    @Test fun `others wait from the tune to the first frame`() {
        assertFalse(StreamFirst.starting())
        StreamFirst.begin()
        assertTrue(StreamFirst.starting())
        StreamFirst.end()
        assertFalse(StreamFirst.starting())
    }

    @Test fun `a channel that never starts lets them go after the limit`() {
        StreamFirst.begin()
        now += StreamFirst.MAX_MS - 1
        assertTrue(StreamFirst.starting())
        now += 1
        assertFalse(StreamFirst.starting())
    }

    @Test(timeout = 2_000) fun `a cancelled picture doesn't wait`() {
        StreamFirst.begin()
        StreamFirst.block { true }
        assertTrue(StreamFirst.starting())
    }
}
