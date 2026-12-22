package com.fenyx.jtv.ui.main

import com.fenyx.jtv.data.CategoryPrefs
import com.fenyx.jtv.data.Channel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** #45: an "HD" category with the HD channels of every category. */
class HdCategoryTest {
    @Test fun hdNamesEndInAQualityWord() {
        listOf("Star Sports 1 HD", "Sony Max FHD", "Nat Geo UHD", "Travel 4K", "Colors (HD)", "zee tv hd").forEach { assertTrue(it, isHdName(it)) }
        listOf("Star Sports 1 HD Hindi", "ZEE5HD", "HDFC News", "Colors", "Shard").forEach { assertFalse(it, isHdName(it)) }
    }

    private fun ch(id: String, name: String, group: String) = Channel(id = id, name = name, logoUrl = "", group = group, streamUrl = "")

    @Test fun theHdCategoryIsAddedOnlyWhenThereAreHdChannels() {
        val groups = listOf("Movies", "Sports")
        assertEquals(groups + MainViewModel.GROUP_HD, withHdGroup(groups, listOf(ch("1", "Sony Max HD", "Movies"))))
        assertEquals(groups, withHdGroup(groups, listOf(ch("1", "Sony Max", "Movies"))))
    }

    @Test fun pickingJioTvNeverOpensTheSharedHdCategory() {
        val groups = listOf(MainViewModel.GROUP_HD, "Movies")
        assertEquals("Movies", firstCategoryOf("", groups, CategoryPrefs(order = groups)))
    }
}
