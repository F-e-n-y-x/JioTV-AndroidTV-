package com.fenyx.jtv.ui.main

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShowsGridTest {
    private fun touch(wide: Boolean, picked: Boolean?, simple: Boolean = false, simpleGrid: Boolean = true) =
        showsGrid(tv = false, wide = wide, homeList = false, simple = simple, simpleGrid = simpleGrid, picked = picked)

    @Test fun `channel view works on wide and narrow touch screens`() {
        for (wide in listOf(true, false)) {
            assertTrue(touch(wide, picked = true))
            assertFalse(touch(wide, picked = false))
        }
    }

    @Test fun `nobody chose - pictures on a wide screen, the list on a phone`() {
        assertTrue(touch(wide = true, picked = null))
        assertFalse(touch(wide = false, picked = null))
    }

    @Test fun `simple mode has its own value`() {
        assertTrue(touch(wide = true, picked = false, simple = true, simpleGrid = true))
        assertFalse(touch(wide = true, picked = true, simple = true, simpleGrid = false))
    }

    @Test fun `a tv goes by home style only`() {
        for (picked in listOf(true, false, null)) {
            assertTrue(showsGrid(true, true, homeList = false, simple = false, simpleGrid = false, picked = picked))
            assertFalse(showsGrid(true, true, homeList = true, simple = true, simpleGrid = true, picked = picked))
        }
    }
}
