package com.fenyx.jtv.ui.main

import com.fenyx.jtv.data.CategoryPrefs
import com.fenyx.jtv.data.Playlist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** #40 / #37: picking a playlist on Home must show that playlist, loaded or not. */
class HomeSourcesTest {
    private val a = Playlist(id = "aaaa", name = "Sports IPTV", block = 0)
    private val b = Playlist(id = "bbbb", name = "Family", block = 1)
    private val off = Playlist(id = "cccc", name = "Off", block = 2, enabled = false)
    private val groups = listOf("Entertainment", "News", "pl:aaaa:Cricket", "pl:aaaa:Football")

    @Test fun everyEnabledPlaylistIsASourceEvenBeforeItLoads() {
        assertEquals(listOf("", "aaaa", "bbbb"), homeSources(jioOn = true, groups, listOf(a, b, off)))
        assertEquals(listOf("aaaa", "bbbb"), homeSources(jioOn = false, groups, listOf(a, b)))
        // JioTV on but its list not there (yet): no JioTV entry to pick into nothing.
        assertEquals(listOf("aaaa"), homeSources(jioOn = true, listOf("pl:aaaa:Cricket"), listOf(a)))
    }

    @Test fun pickingASourceOpensItsFirstShownCategory() {
        assertEquals("pl:aaaa:Cricket", firstCategoryOf("aaaa", groups, CategoryPrefs()))
        assertEquals("pl:aaaa:Football", firstCategoryOf("aaaa", groups, CategoryPrefs(hidden = setOf("pl:aaaa:Cricket"))))
        assertEquals("News", firstCategoryOf("", groups, CategoryPrefs(order = listOf("News", "Entertainment"))))
        assertNull(firstCategoryOf("bbbb", groups, CategoryPrefs())) // not loaded yet
    }

    @Test fun theHighlightedSourceIsAlwaysOneThatIsListed() {
        val sources = listOf("", "aaaa", "bbbb")
        assertEquals("bbbb", shownSource("bbbb", "pl:aaaa:Cricket", sources))
        assertEquals("aaaa", shownSource(null, "pl:aaaa:Cricket", sources))
        assertEquals("aaaa", shownSource("gone", "pl:aaaa:Cricket", sources))
        // A category of a removed playlist must not highlight an id that isn't in the list.
        assertEquals("", shownSource(null, "pl:zzzz:Old", sources))
        assertEquals("", shownSource(null, MainViewModel.GROUP_ALL, emptyList()))
    }
}
