package com.fenyx.jtv.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.fenyx.jtv.Main
import com.fenyx.jtv.Ott
import com.fenyx.jtv.OttPlayer
import com.fenyx.jtv.Settings
import com.fenyx.jtv.isOttVisible
import com.fenyx.jtv.sanitizeOttBackStackIfKnown
import com.fenyx.jtv.ui.main.buildHomeSources
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class OttOptInTest {

    @Rule
    @JvmField
    val tmp = TemporaryFolder()

    private class InMemoryPreferencesDataStore : DataStore<Preferences> {
        private val mutex = Mutex()
        private val state = MutableStateFlow(emptyPreferences())
        override val data: Flow<Preferences> = state

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            mutex.withLock {
                val updated = transform(state.value)
                state.value = updated
                updated
            }
    }

    private fun newStoreFile(name: String): File = File(tmp.root, name)

    private suspend fun withFileStore(file: File, block: suspend (DataStore<Preferences>, SettingsManager) -> Unit) {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        val ds = PreferenceDataStoreFactory.create(scope = scope) { file }
        try {
            block(ds, SettingsManager(ds))
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun freshInstall_ottDisabledByDefault() = runBlocking {
        val file = newStoreFile("fresh.preferences_pb")
        withFileStore(file) { _, sm ->
            assertFalse(sm.ottEnabledFlow.first())
            assertTrue(sm.jioEnabledFlow.first())
        }
    }

    @Test
    fun existingInstallUpgradePath_withoutOttKey_defaultsToDisabled() = runBlocking {
        val file = newStoreFile("upgrade.preferences_pb")
        withFileStore(file) { ds, sm ->
            ds.edit { prefs ->
                prefs[booleanPreferencesKey("jio_enabled")] = true
                prefs[stringPreferencesKey("auth_sso_token")] = "existing-sso"
                prefs[stringPreferencesKey("playlists")] = """[{"id":"p1","name":"Home M3U","kind":"m3u","url":"https://example.com/list.m3u","enabled":true,"block":0}]"""
                prefs[booleanPreferencesKey("epg_mode")] = true
            }
            assertFalse(sm.ottEnabledFlow.first())
            assertTrue(sm.jioEnabledFlow.first())
            assertEquals("existing-sso", sm.authDataFlow.first()?.ssoToken)
        }
    }

    @Test
    fun ottEnabled_persistsAcrossInstances_andIsInBackupAllowList() = runBlocking {
        // Persist true across distinct SettingsManager instances backed by the same file
        val fileTrue = newStoreFile("persist_true.preferences_pb")
        withFileStore(fileTrue) { _, sm ->
            sm.setOttEnabled(true)
            assertTrue(sm.ottEnabledFlow.first())
        }
        withFileStore(fileTrue) { _, sm2 ->
            assertTrue(sm2.ottEnabledFlow.first())
        }

        // Persist false across distinct SettingsManager instances backed by a file
        val fileFalse = newStoreFile("persist_false.preferences_pb")
        withFileStore(fileFalse) { _, sm ->
            sm.setOttEnabled(false)
            assertFalse(sm.ottEnabledFlow.first())
        }
        withFileStore(fileFalse) { _, sm2 ->
            assertFalse(sm2.ottEnabledFlow.first())
        }

        // Sequential toggles on the same SettingsManager instance
        val memSm = SettingsManager(InMemoryPreferencesDataStore())
        assertFalse(memSm.ottEnabledFlow.first())
        memSm.setOttEnabled(true)
        assertTrue(memSm.ottEnabledFlow.first())
        memSm.setOttEnabled(false)
        assertFalse(memSm.ottEnabledFlow.first())

        // Verify ott_enabled is in SettingsManager's backupBooleans allow-list and export/import don't throw
        val backupField = SettingsManager::class.java.getDeclaredField("backupBooleans")
        backupField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val backupKeys = backupField.get(memSm) as List<Preferences.Key<Boolean>>
        assertTrue(backupKeys.any { it.name == "ott_enabled" })

        val exported = memSm.exportSettings()
        assertEquals(0, memSm.importSettings(exported))
        assertEquals(0, memSm.importSettings(JSONObject()))
    }

    @Test
    fun isOttVisible_coversAllCombinationsIncludingTrueWhileJioDisabled() = runBlocking {
        assertTrue(isOttVisible(true, true))
        assertFalse(isOttVisible(true, false))
        assertFalse(isOttVisible(false, true))
        assertFalse(isOttVisible(false, false))
        assertFalse(isOttVisible(null, true))
        assertFalse(isOttVisible(true, null))
        assertFalse(isOttVisible(null, null))

        // Saving/restoring ott_enabled = true while jio_enabled = false keeps OTT hidden
        val sm = SettingsManager(InMemoryPreferencesDataStore())
        sm.setJioEnabled(false)
        sm.setOttEnabled(true)
        assertTrue(sm.ottEnabledFlow.first())
        assertFalse(sm.jioEnabledFlow.first())
        assertFalse(isOttVisible(sm.jioEnabledFlow.first(), sm.ottEnabledFlow.first()))
    }

    @Test
    fun sanitizeOttBackStackIfKnown_preservesWhenLoading_andStripsWhenDisabled() {
        val ottItem = OttPlayer(
            id = "m1",
            title = "Movie",
            streamType = "vod",
            providerId = "200",
            contentId = "c1",
            subCategoryId = "s1",
        )
        val stackWithOtt = listOf(Main, Ott, ottItem)

        assertNull(sanitizeOttBackStackIfKnown(stackWithOtt, jioEnabled = null, ottEnabled = true))
        assertNull(sanitizeOttBackStackIfKnown(stackWithOtt, jioEnabled = true, ottEnabled = null))
        assertNull(sanitizeOttBackStackIfKnown(stackWithOtt, jioEnabled = null, ottEnabled = null))

        assertNull(sanitizeOttBackStackIfKnown(stackWithOtt, jioEnabled = true, ottEnabled = true))

        val mixed = listOf(Main, Ott, Settings, ottItem)
        for ((jio, ott) in listOf(false to true, true to false, false to false)) {
            assertEquals(listOf(Main, Settings), sanitizeOttBackStackIfKnown(mixed, jio, ott))
            assertEquals(listOf(Main), sanitizeOttBackStackIfKnown(listOf(Ott, ottItem), jio, ott))
        }
    }

    @Test
    fun buildHomeSources_coexistsWithCustomPlaylistsAndRespectsOptInFlags() {
        val custom1 = Playlist(id = "p1", name = "My M3U", url = "https://example.com/1.m3u", enabled = true, block = 0)
        val custom2 = Playlist(id = "p2", name = "Disabled M3U", url = "https://example.com/2.m3u", enabled = false, block = 1)
        val custom3 = Playlist(id = "p3", name = "Other M3U", url = "https://example.com/3.m3u", enabled = true, block = 2)
        val playlists = listOf(custom1, custom2, custom3)
        val activeGroups = setOf("p1", "p2")

        assertEquals(
            listOf("" to "JioTV", "p1" to "My M3U"),
            buildHomeSources(
                jioOn = true,
                ottVisible = true,
                jioLabel = "JioTV",
                hasJioGroups = false,
                playlists = playlists,
                activePlaylistGroups = activeGroups,
            ),
        )

        assertEquals(
            listOf("" to "JioTV", "p1" to "My M3U"),
            buildHomeSources(
                jioOn = true,
                ottVisible = false,
                jioLabel = "JioTV",
                hasJioGroups = true,
                playlists = playlists,
                activePlaylistGroups = activeGroups,
            ),
        )

        assertEquals(
            listOf("p1" to "My M3U"),
            buildHomeSources(
                jioOn = true,
                ottVisible = false,
                jioLabel = "JioTV",
                hasJioGroups = false,
                playlists = playlists,
                activePlaylistGroups = activeGroups,
            ),
        )

        assertEquals(
            listOf("p1" to "My M3U"),
            buildHomeSources(
                jioOn = false,
                ottVisible = false,
                jioLabel = "JioTV",
                hasJioGroups = true,
                playlists = playlists,
                activePlaylistGroups = activeGroups,
            ),
        )
    }
}
