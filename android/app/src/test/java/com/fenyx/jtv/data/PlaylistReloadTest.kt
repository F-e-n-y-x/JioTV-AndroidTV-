package com.fenyx.jtv.data

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaylistReloadTest {
    @Test fun unsetOrUnknownIsTwelveHours() {
        assertEquals(720, SettingsManager.playlistReloadMin(null))
        assertEquals(720, SettingsManager.playlistReloadMin(7))
    }

    @Test fun choicesAreKept() {
        SettingsManager.PLAYLIST_RELOAD_CHOICES_MIN.forEach { assertEquals(it, SettingsManager.playlistReloadMin(it)) }
    }
}
