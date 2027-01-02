package com.fenyx.jtv.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** What people get who never opened these settings, and that a choice made earlier is kept. */
class ViewDefaultsTest {
    @Rule @JvmField val tmp = TemporaryFolder()
    private val store by lazy { PreferenceDataStoreFactory.create { File(tmp.root, "view.preferences_pb") } }

    @Test fun `left opens the side list unless the strip was picked`() = runBlocking {
        val style = stringPreferencesKey("player_browser_style")
        assertTrue(SettingsManager.browserPanelFlow(store).first())
        store.edit { it[style] = "strip" }
        assertFalse(SettingsManager.browserPanelFlow(store).first())
        store.edit { it[style] = "panel" }
        assertTrue(SettingsManager.browserPanelFlow(store).first())
    }

    @Test fun `channel view counts as picked for list and for grid`() = runBlocking {
        val grid = booleanPreferencesKey("channel_grid_view")
        assertFalse(SettingsManager.gridPickedFlow(store).first())
        store.edit { it[grid] = false }
        assertTrue(SettingsManager.gridPickedFlow(store).first())
        store.edit { it[grid] = true }
        assertTrue(SettingsManager.gridPickedFlow(store).first())
    }
}
