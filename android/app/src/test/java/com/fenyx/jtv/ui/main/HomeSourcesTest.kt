package com.fenyx.jtv.ui.main

import com.fenyx.jtv.data.Channel
import com.fenyx.jtv.data.Playlist
import org.junit.Assert.assertEquals
import org.junit.Test

/** #40 / #37: picking a playlist on Home must show that playlist, loaded or not. */
class HomeSourcesTest {
    private val a = Playlist(id = "aaaa", name = "Sports IPTV", block = 0)
    private val b = Playlist(id = "bbbb", name = "Family", block = 1)
    private val off = Playlist(id = "cccc", name = "Off", block = 2, enabled = false)
    private val groups = listOf("Entertainment", "News", "pl:aaaa:Cricket", "pl:aaaa:Football")

    @Test fun everyEnabledPlaylistIsASourceEvenBeforeItLoads() {
        assertEquals(listOf("", "aaaa", "bbbb"), homeSources(groups, listOf(a, b, off)))
        // JioTV off or not there (yet): no JioTV entry to pick into nothing, made-up categories or not.
        assertEquals(listOf("aaaa"), homeSources(listOf("pl:aaaa:Cricket", MainViewModel.GROUP_HD), listOf(a)))
    }

    @Test fun aSourceShowsOnlyItsOwnChannelsAndCategories() {
        fun ch(id: String, source: String) = Channel(id = id, name = id, group = "g", logoUrl = "", streamUrl = "", source = source)
        val all = listOf(ch("1", ""), ch("20001", ""), ch("1000000", "aaaa"), ch("1050000", "bbbb"))
        assertEquals(listOf("1", "20001"), all.ofSource("").map { it.id }) // JiotvPlus is part of JioTV
        assertEquals(listOf("1000000"), all.ofSource("aaaa").map { it.id })
        assertEquals(all, all.ofSource(null))
        assertEquals(listOf("pl:aaaa:Cricket", "pl:aaaa:Football", MainViewModel.GROUP_HD), groupsOf("aaaa", groups + MainViewModel.GROUP_HD))
        assertEquals(listOf("Entertainment", "News"), groupsOf("", groups))
        assertEquals(groups, groupsOf(null, groups))
    }

    @Test fun simpleModeHasOneListOfFavouritesForEverySource() {
        assertEquals(null, sourceIn(MainViewModel.GROUP_FAVORITES, "aaaa", simple = true))
        assertEquals("aaaa", sourceIn(MainViewModel.GROUP_ALL, "aaaa", simple = true))
        assertEquals("aaaa", sourceIn(MainViewModel.GROUP_FAVORITES, "aaaa", simple = false))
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
