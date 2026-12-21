package com.fenyx.jtv.ui.main

import com.fenyx.jtv.data.Channel
import org.junit.Assert.assertEquals
import org.junit.Test

/** #62: Search lists one History TV18 when "Group language versions" is on, as Home does. */
class GroupedGlobalTest {
    private fun ch(n: Int, name: String) = Channel(id = "$n", name = name, logoUrl = "", group = "Infotainment", streamUrl = "", channelNumber = n)
    private val all = listOf(
        ch(30, "History TV18 HD Telugu"), ch(10, "History TV18 HD"), ch(20, "History TV18 HD Hindi"),
        ch(25, "History TV18 HD Tamil"), ch(5, "Discovery"),
    )

    @Test fun languageCopiesBecomeOneEntryWhenGroupingIsOn() {
        val g = groupedGlobal(all, groupOn = true)
        assertEquals(listOf("5", "10"), g.channels.map { it.id }) // sorted by number
        assertEquals(4, g.variants["10"]!!.size)
        // A hit on a language copy (a saved favourite / recent) plays its family's entry.
        assertEquals("10", g.representativeOf("25"))
        assertEquals("10", g.representativeOf("10"))
        assertEquals("5", g.representativeOf("5"))
    }

    @Test fun everyCopyStaysWhenGroupingIsOff() {
        val g = groupedGlobal(all, groupOn = false)
        assertEquals(listOf("5", "10", "20", "25", "30"), g.channels.map { it.id })
        assertEquals("25", g.representativeOf("25"))
    }
}
