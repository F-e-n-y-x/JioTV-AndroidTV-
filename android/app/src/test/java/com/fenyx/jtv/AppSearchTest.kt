package com.fenyx.jtv

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppSearchTest {

    @After fun clear() { AppSearch.pending.value = null; AppSearch.takeQuery() }

    @Test
    fun voiceRequestHasNoQuery() {
        AppSearch.ask(null)
        assertNull(AppSearch.pending.value!!.query)
    }

    @Test
    fun blankQueryMeansVoice() {
        AppSearch.ask("   ")
        assertNull(AppSearch.pending.value!!.query)
    }

    @Test
    fun queryIsTrimmed() {
        AppSearch.ask("  colors tv \n")
        assertEquals("colors tv", AppSearch.pending.value!!.query)
    }

    @Test
    fun sameWordsTwiceAreTwoRequests() {
        AppSearch.ask("news")
        val a = AppSearch.pending.value
        AppSearch.ask("news")
        assertNotEquals(a, AppSearch.pending.value)
    }

    @Test
    fun queryForTheScreenIsTakenOnce() {
        AppSearch.query.value = "sony"
        assertEquals("sony", AppSearch.takeQuery())
        assertNull(AppSearch.takeQuery())
    }

    @Test
    fun searchIntentQueryIsRead() {
        assertEquals("aaj tak", AppSearch.queryFrom(android.content.Intent.ACTION_SEARCH, "aaj tak"))
        assertNull(AppSearch.queryFrom(android.content.Intent.ACTION_VIEW, "aaj tak"))
        assertNull(AppSearch.queryFrom(null, null))
    }
}
