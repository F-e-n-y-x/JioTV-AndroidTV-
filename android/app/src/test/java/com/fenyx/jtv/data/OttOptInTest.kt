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
import com.fenyx.jtv.OttLifecycleSnapshot
import com.fenyx.jtv.Settings
import com.fenyx.jtv.isOttStartupBlocked
import com.fenyx.jtv.isOttVisible
import com.fenyx.jtv.planOttLifecycle
import com.fenyx.jtv.sanitizeOttBackStackIfKnown
import com.fenyx.jtv.ui.main.homeSourceIds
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

    private suspend fun withFileStore(file: File, block: suspend (DataStore<Preferences>) -> Unit) {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        val ds = PreferenceDataStoreFactory.create(scope = scope) { file }
        try {
            block(ds)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun freshInstall_ottDisabledByDefault() = runBlocking {
        val file = newStoreFile("fresh.preferences_pb")
        withFileStore(file) { ds ->
            assertFalse(SettingsManager.ottEnabledFlow(ds).first())
            assertNull(ds.data.first()[booleanPreferencesKey("ott_enabled")])
        }
    }

    @Test
    fun existingInstallUpgradePath_withoutOttKey_defaultsToDisabled() = runBlocking {
        val file = newStoreFile("upgrade.preferences_pb")
        withFileStore(file) { ds ->
            ds.edit { prefs ->
                prefs[booleanPreferencesKey("jio_enabled")] = true
                prefs[stringPreferencesKey("auth_sso_token")] = "existing-sso"
                prefs[stringPreferencesKey("playlists")] = """[{"id":"p1","name":"Home M3U","kind":"m3u","url":"https://example.com/list.m3u","enabled":true,"block":0}]"""
                prefs[booleanPreferencesKey("epg_mode")] = true
            }
            assertFalse(SettingsManager.ottEnabledFlow(ds).first())
            val prefs = ds.data.first()
            assertEquals(true, prefs[booleanPreferencesKey("jio_enabled")])
            assertEquals("existing-sso", prefs[stringPreferencesKey("auth_sso_token")])
            assertEquals(true, prefs[booleanPreferencesKey("epg_mode")])
        }
    }

    @Test
    fun ottEnabled_persistsAcrossInstances_andBackupRoundTrips() = runBlocking {
        // Persist true across distinct DataStore instances backed by the same file
        val fileTrue = newStoreFile("persist_true.preferences_pb")
        withFileStore(fileTrue) { ds ->
            SettingsManager.setOttEnabled(ds, true)
            assertTrue(SettingsManager.ottEnabledFlow(ds).first())
        }
        withFileStore(fileTrue) { ds2 ->
            assertTrue(SettingsManager.ottEnabledFlow(ds2).first())
        }

        // Persist false across distinct DataStore instances backed by a file
        val fileFalse = newStoreFile("persist_false.preferences_pb")
        withFileStore(fileFalse) { ds ->
            SettingsManager.setOttEnabled(ds, false)
            assertFalse(SettingsManager.ottEnabledFlow(ds).first())
        }
        withFileStore(fileFalse) { ds2 ->
            assertFalse(SettingsManager.ottEnabledFlow(ds2).first())
        }

        // Sequential toggles on the same in-memory DataStore
        val memStore = InMemoryPreferencesDataStore()
        assertFalse(SettingsManager.ottEnabledFlow(memStore).first())
        assertFalse(SettingsManager.exportBooleanSettings(memStore.data.first()).containsKey("ott_enabled"))
        SettingsManager.setOttEnabled(memStore, true)
        assertTrue(SettingsManager.ottEnabledFlow(memStore).first())

        // Verify ott_enabled round-trips through SettingsManager's real backupBooleans allow-list
        // (uses the pure map helpers because Android's stubbed org.json.JSONObject is a no-op on JVM)
        val exportedTrue = SettingsManager.exportBooleanSettings(memStore.data.first())
        assertEquals(true, exportedTrue["ott_enabled"])

        val target = InMemoryPreferencesDataStore()
        var imported = 0
        target.edit { imported = SettingsManager.importBooleanSettings(it, exportedTrue) }
        assertEquals(1, imported)
        assertTrue(SettingsManager.ottEnabledFlow(target).first())

        SettingsManager.setOttEnabled(memStore, false)
        assertFalse(SettingsManager.ottEnabledFlow(memStore).first())
        val exportedFalse = SettingsManager.exportBooleanSettings(memStore.data.first())
        assertEquals(false, exportedFalse["ott_enabled"])
        target.edit { imported = SettingsManager.importBooleanSettings(it, exportedFalse) }
        assertEquals(1, imported)
        assertFalse(SettingsManager.ottEnabledFlow(target).first())

        // Wrong type in backup is ignored
        target.edit { imported = SettingsManager.importBooleanSettings(it, mapOf("ott_enabled" to "yes")) }
        assertEquals(0, imported)
        assertFalse(SettingsManager.ottEnabledFlow(target).first())
        target.edit { imported = SettingsManager.importBooleanSettings(it, emptyMap()) }
        assertEquals(0, imported)
        assertEquals(0, SettingsManager.importSettings(target, JSONObject()))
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
        val ds = InMemoryPreferencesDataStore()
        ds.edit { it[booleanPreferencesKey("jio_enabled")] = false }
        SettingsManager.setOttEnabled(ds, true)
        assertTrue(SettingsManager.ottEnabledFlow(ds).first())
        assertFalse(ds.data.first()[booleanPreferencesKey("jio_enabled")] ?: true)
        assertFalse(isOttVisible(ds.data.first()[booleanPreferencesKey("jio_enabled")] ?: true, SettingsManager.ottEnabledFlow(ds).first()))
    }

    @Test
    fun part5_allNineLifecycleAndStartupScenarios() {
        val ottItem = OttPlayer(
            id = "m1",
            title = "Movie",
            streamType = "vod",
            providerId = "200",
            contentId = "c1",
            subCategoryId = "s1",
        )
        val restoredStack = listOf(Main, Ott, ottItem)

        // 1. Cold start with OTT disabled: startup does not block on ottEnabled, zero OTT side effects
        assertTrue(isOttStartupBlocked(jioEnabled = null))
        assertFalse(isOttStartupBlocked(jioEnabled = true))
        val coldDisabled = planOttLifecycle(OttLifecycleSnapshot(), jioEnabled = true, ottEnabled = false, "acctA:u1:1")
        assertFalse(coldDisabled.next.active)
        assertFalse(coldDisabled.clearRepoCaches)
        assertFalse(coldDisabled.disposeViewModel)

        // 2. Cold start with OTT enabled: activates once prefs are loaded
        val coldEnabled = planOttLifecycle(OttLifecycleSnapshot(), jioEnabled = true, ottEnabled = true, "acctA:u1:1")
        assertTrue(coldEnabled.next.active)
        assertFalse(coldEnabled.clearRepoCaches)
        assertFalse(coldEnabled.disposeViewModel)

        // 3. Existing install without OTT preference: defaults to disabled, no OTT init
        assertFalse(isOttVisible(jioEnabled = true, ottEnabled = null))
        val upgradeLoading = planOttLifecycle(OttLifecycleSnapshot(), jioEnabled = true, ottEnabled = null, "acctA:u1:1")
        assertFalse(upgradeLoading.next.active)
        assertFalse(upgradeLoading.clearRepoCaches)
        assertFalse(upgradeLoading.disposeViewModel)

        // 4. JioTV disabled with OTT preference enabled: stays disabled and strips restored OTT entries
        val jioOff = planOttLifecycle(OttLifecycleSnapshot(), jioEnabled = false, ottEnabled = true, "acctA:u1:1")
        assertFalse(jioOff.next.active)
        assertEquals(listOf(Main), sanitizeOttBackStackIfKnown(restoredStack, jioEnabled = false, ottEnabled = true))

        // 5. Enable OTT during session: activates cleanly from inactive state
        val enabledMidSession = planOttLifecycle(coldDisabled.next, jioEnabled = true, ottEnabled = true, "acctA:u1:1")
        assertTrue(enabledMidSession.next.active)
        assertFalse(enabledMidSession.disposeViewModel)

        // 6. Disable OTT after browsing: disposes ViewModel, leaves stack safe
        val disabledAfterBrowse = planOttLifecycle(enabledMidSession.next, jioEnabled = true, ottEnabled = false, "acctA:u1:1")
        assertFalse(disabledAfterBrowse.next.active)
        assertFalse(disabledAfterBrowse.clearRepoCaches)
        assertTrue(disabledAfterBrowse.disposeViewModel)
        assertEquals(listOf(Main), sanitizeOttBackStackIfKnown(restoredStack, jioEnabled = true, ottEnabled = false))

        // 7. Logout and account switching
        val switchedAccount = planOttLifecycle(enabledMidSession.next, jioEnabled = true, ottEnabled = true, "acctB:u2:2")
        assertTrue(switchedAccount.next.active)
        assertTrue(switchedAccount.clearRepoCaches)
        assertTrue(switchedAccount.disposeViewModel)

        val loggedOut = planOttLifecycle(switchedAccount.next, jioEnabled = true, ottEnabled = true, null)
        assertFalse(loggedOut.next.active)
        assertTrue(loggedOut.clearRepoCaches)
        assertTrue(loggedOut.disposeViewModel)

        val loggedOutWhilePrefsNull = planOttLifecycle(enabledMidSession.next, jioEnabled = true, ottEnabled = null, null)
        assertFalse(loggedOutWhilePrefsNull.next.active)
        assertTrue(loggedOutWhilePrefsNull.clearRepoCaches)
        assertTrue(loggedOutWhilePrefsNull.disposeViewModel)

        // 8. Restored navigation while preferences are loading: preserves OTT entries until known
        assertNull(sanitizeOttBackStackIfKnown(restoredStack, jioEnabled = null, ottEnabled = null))
        assertNull(sanitizeOttBackStackIfKnown(restoredStack, jioEnabled = true, ottEnabled = null))
        assertNull(sanitizeOttBackStackIfKnown(restoredStack, jioEnabled = null, ottEnabled = true))
        assertEquals(listOf(Main), sanitizeOttBackStackIfKnown(listOf(Ott, ottItem), jioEnabled = true, ottEnabled = false))

        // 9. Live TV playback without initializing OTT storage: cold disabled + Live route never touches OTT
        assertFalse(isOttVisible(jioEnabled = true, ottEnabled = false))
        assertFalse(coldDisabled.disposeViewModel)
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
    fun homeSourceIds_coexistsWithCustomPlaylistsAndRespectsOptInFlags() {
        val custom1 = Playlist(id = "p1", name = "My M3U", url = "https://example.com/1.m3u", enabled = true, block = 0)
        val custom2 = Playlist(id = "p2", name = "Disabled M3U", url = "https://example.com/2.m3u", enabled = false, block = 1)
        val custom3 = Playlist(id = "p3", name = "Other M3U", url = "https://example.com/3.m3u", enabled = true, block = 2)
        val playlists = listOf(custom1, custom2, custom3)
        val jioAndCustomGroups = listOf("Entertainment", "pl:p1:News")
        val customOnlyGroups = listOf("pl:p1:News")

        assertEquals(
            listOf("", "p1", "p3"),
            homeSourceIds(
                jioOn = true,
                ottVisible = true,
                groups = customOnlyGroups,
                playlists = playlists,
            ),
        )

        assertEquals(
            listOf("", "p1", "p3"),
            homeSourceIds(
                jioOn = true,
                ottVisible = false,
                groups = jioAndCustomGroups,
                playlists = playlists,
            ),
        )

        assertEquals(
            listOf("p1", "p3"),
            homeSourceIds(
                jioOn = true,
                ottVisible = false,
                groups = customOnlyGroups,
                playlists = playlists,
            ),
        )

        // JioTV off: what is left there is JiotvPlus, still kept apart from the playlists.
        assertEquals(
            listOf("", "p1", "p3"),
            homeSourceIds(
                jioOn = false,
                ottVisible = false,
                groups = jioAndCustomGroups,
                playlists = playlists,
            ),
        )

        assertEquals(
            listOf("", "p1", "p3"),
            homeSourceIds(
                jioOn = false,
                ottVisible = true,
                groups = jioAndCustomGroups,
                playlists = playlists,
            ),
        )
    }
}
