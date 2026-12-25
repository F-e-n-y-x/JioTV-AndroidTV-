package com.fenyx.jtv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OttWatchProgressStoreTest {

    @Rule
    @JvmField
    val tmp = TemporaryFolder()

    private var clockMs = 1_700_000_000_000L

    private fun newStore() = OttWatchProgressStore(tmp.root) { clockMs }

    private fun movie(
        id: String = "m1",
        providerId: String = "p1",
        contentId: String = "c1",
        title: String = "Movie",
        streamType: OttStreamType = OttStreamType.VOD,
    ) = OttCatalogItem(
        id = id,
        title = title,
        subtitle = "Action",
        description = "Desc",
        imageUrl = "https://img.example/poster.jpg",
        streamType = streamType,
        providerId = providerId,
        channelId = null,
        contentId = contentId,
        subCategoryId = "sub1",
    )

    @Test
    fun saveRestoreAcrossStoreRecreation_andCompositeIdentityIsolation() {
        val s1 = newStore()
        s1.setActiveAccount("acct-a")
        val p1Movie = movie(id = "shared", providerId = "sonyliv", contentId = "c1", title = "Same Title")
        val p2Movie = movie(id = "shared", providerId = "zee5", contentId = "c1", title = "Same Title")

        assertTrue(s1.save(p1Movie, 120_000L, 3_600_000L, isSeekable = true, selectedAudioLanguage = "hi"))
        clockMs += 5_000L
        assertTrue(s1.save(p2Movie, 240_000L, 3_600_000L, isSeekable = true, selectedAudioLanguage = "ta"))

        // Simulated app restart: brand new store instance reading same directory
        val s2 = newStore()
        s2.setActiveAccount("acct-a")
        assertEquals(120_000L, s2.getResumePositionMs(p1Movie))
        assertEquals(240_000L, s2.getResumePositionMs(p2Movie))
        assertEquals("hi", s2.getSavedAudioLanguage(p1Movie))
        assertEquals("ta", s2.getSavedAudioLanguage(p2Movie))
        assertEquals(2, s2.continueWatchingEntries().size)
        // Most recently watched first
        assertEquals("zee5", s2.continueWatchingEntries().first().providerId)
    }

    @Test
    fun accountIsolation_andPendingWriteFromOldAccountIgnored() {
        val s = newStore()
        val genA = s.setActiveAccount("acct-a")
        val m = movie()
        assertTrue(s.save(m, 90_000L, 1_800_000L, isSeekable = true))

        // Switch to Account B
        s.setActiveAccount("acct-b")
        assertNull(s.getEntry(m))
        assertTrue(s.continueWatchingEntries().isEmpty())

        // Stale pending write from Account A must be rejected
        assertFalse(s.save(m, 300_000L, 1_800_000L, isSeekable = true, expectedGeneration = genA))
        assertNull(s.getEntry(m))

        // Clearing Account B must not affect Account A
        s.save(m, 60_000L, 1_800_000L, isSeekable = true)
        s.clearCurrentAccount()
        assertTrue(s.continueWatchingEntries().isEmpty())

        s.setActiveAccount("acct-a")
        assertEquals(90_000L, s.getResumePositionMs(m))
    }

    @Test
    fun seriesEpisodes_keepIndependentProgress_andDeduplicateInContinueWatching() {
        val s = newStore()
        s.setActiveAccount("acct-a")
        val ep1 = movie(id = "ep1", contentId = "ep1", title = "Episode 1")
        val ep2 = movie(id = "ep2", contentId = "ep2", title = "Episode 2")

        assertTrue(s.save(ep1, 100_000L, 2_000_000L, isSeekable = true, seriesId = "ser-1", episodeId = "1"))
        clockMs += 10_000L
        assertTrue(s.save(ep2, 200_000L, 2_000_000L, isSeekable = true, seriesId = "ser-1", episodeId = "2"))

        // Both individual episode resume positions preserved
        assertEquals(100_000L, s.getResumePositionMs(ep1))
        assertEquals(200_000L, s.getResumePositionMs(ep2))
        // Continue Watching shows only the most recently watched unfinished episode
        val cw = s.continueWatchingEntries()
        assertEquals(1, cw.size)
        assertEquals("ep2", cw[0].itemId)
    }

    @Test
    fun eligibilityCompletionRestartBackwardSeekAndStaleWriteProtection() {
        val s = newStore()
        s.setActiveAccount("acct-a")
        val m = movie()

        // Below 30s threshold not eligible for Continue Watching
        assertTrue(s.save(m, 15_000L, 3_600_000L, isSeekable = true))
        assertEquals(-1L, s.getResumePositionMs(m))
        assertTrue(s.continueWatchingEntries().isEmpty())

        // Short-duration content adapts threshold (10% of 100s = 10s)
        val shortItem = movie(id = "short", contentId = "short")
        assertTrue(s.save(shortItem, 12_000L, 100_000L, isSeekable = true))
        assertEquals(12_000L, s.getResumePositionMs(shortItem))

        // Valid progress, backward seek, and explicit restart
        val seq1 = s.nextWriteSeq()
        assertTrue(s.save(m, 900_000L, 3_600_000L, isSeekable = true, selectedAudioLanguage = "en", writeSeq = seq1))
        assertEquals(900_000L, s.getResumePositionMs(m))

        // Transient 0 / invalid save must not erase valid progress
        assertFalse(s.save(m, 0L, 3_600_000L, isSeekable = true))
        assertEquals(900_000L, s.getResumePositionMs(m))

        // Backward seek preserved
        val seq2 = s.nextWriteSeq()
        assertTrue(s.save(m, 300_000L, 3_600_000L, isSeekable = true, writeSeq = seq2))
        assertEquals(300_000L, s.getResumePositionMs(m))

        // Explicit restart bumps writeSeq and resets position
        val restartSeq = s.nextWriteSeq()
        assertTrue(s.save(m, 0L, 3_600_000L, isSeekable = true, forceReset = true, writeSeq = restartSeq))
        assertEquals(-1L, s.getResumePositionMs(m))
        // Stale async write with older seq cannot undo restart
        assertFalse(s.save(m, 500_000L, 3_600_000L, isSeekable = true, writeSeq = seq2))
        assertEquals(-1L, s.getResumePositionMs(m))
        // Language preference preserved across restart
        assertEquals("en", s.getSavedAudioLanguage(m))

        // Completion (95% or STATE_ENDED) removes from Continue Watching
        assertTrue(s.save(m, 3_420_000L, 3_600_000L, isSeekable = true))
        assertEquals(-1L, s.getResumePositionMs(m))
        assertFalse(s.continueWatchingEntries().any { it.itemId == m.id })

        // Unknown duration does not falsely complete
        val unknownDur = movie(id = "unk", contentId = "unk")
        assertTrue(s.save(unknownDur, 120_000L, 0L, isSeekable = true))
        assertEquals(120_000L, s.getResumePositionMs(unknownDur))
        assertNotNull(s.continueWatchingEntries().firstOrNull { it.itemId == "unk" })

        // Non-VOD / Live TV / non-seekable streams are never persisted
        val live = movie(id = "live", contentId = "live", streamType = OttStreamType.PROVIDER)
        assertFalse(s.save(live, 60_000L, 0L, isSeekable = false))
        assertNull(s.getEntry(live))

        // Provider-backed finite-duration seekable OTT movies (e.g. SonyLIV/Hoichoi) ARE persisted
        val providerMovie = movie(id = "pm1", providerId = "sonyliv", contentId = "pc1", streamType = OttStreamType.PROVIDER)
        assertTrue(s.save(providerMovie, 900_000L, 7_200_000L, isSeekable = true))
        assertEquals(900_000L, s.getResumePositionMs(providerMovie))
    }

    @Test
    fun removeSingle_boundedRetention_andNoSecretsPersisted() {
        val s = newStore()
        s.setActiveAccount("acct-a")

        repeat(105) { i ->
            clockMs += 1_000L
            s.save(movie(id = "m$i", contentId = "c$i", title = "Title $i"), 60_000L, 600_000L, isSeekable = true)
        }
        assertEquals(OttWatchProgressStore.MAX_ENTRIES_PER_ACCOUNT, s.continueWatchingEntries().size)
        // Oldest entries (0..4) evicted; newest retained
        assertNull(s.getEntry(movie(id = "m0", contentId = "c0")))
        assertNotNull(s.getEntry(movie(id = "m104", contentId = "c104")))

        val key = OttWatchProgressStore.compositeKey("p1", "c104", "m104")
        assertTrue(s.remove(key))
        assertNull(s.getEntryByKey(key))

        // Verify disk file contains no secret field names
        val diskText = tmp.root.listFiles().orEmpty().joinToString("\n") { it.readText() }
        for (forbidden in listOf("ssoToken", "accessToken", "playbackToken", "Cookie", "hdnea", "licenseUrl")) {
            assertFalse("Unexpected secret token field $forbidden", diskText.contains(forbidden, ignoreCase = true))
        }
    }

    @Test
    fun learnedAudioLanguages_persistAcrossRestart_isolateAccountsAndTitles_andClearWithHistory() {
        val s1 = newStore()
        s1.setActiveAccount("acct-a")
        val m1 = movie(id = "haiwaan", providerId = "sonyliv", contentId = "c1")
        val m2 = movie(id = "haiwaan", providerId = "zee5", contentId = "c1")
        val langs = listOf(
            OttAudioLanguage(code = "hi", label = "Hindi", isOriginal = true, trackCount = 2),
            OttAudioLanguage(code = "ta", label = "Tamil", isOriginal = false, trackCount = 1),
        )
        assertTrue(s1.recordLearnedLanguages(m1, langs))

        // Process restart: new store instance loads persisted learned languages
        val s2 = newStore()
        s2.setActiveAccount("acct-a")
        val loaded = s2.getLearnedLanguages(m1)
        assertEquals(2, loaded.size)
        assertEquals("hi", loaded[0].code)
        assertTrue(loaded[0].isOriginal)
        assertEquals(2, loaded[0].trackCount)
        assertEquals("ta", loaded[1].code)
        // Different provider with identical item ID does NOT inherit learned languages
        assertTrue(s2.getLearnedLanguages(m2).isEmpty())

        // Different account does NOT see Account A's learned languages
        s2.setActiveAccount("acct-b")
        assertTrue(s2.getLearnedLanguages(m1).isEmpty())

        // Clearing history removes learned languages for that account only
        s2.setActiveAccount("acct-a")
        s2.clearCurrentAccount()
        assertTrue(s2.getLearnedLanguages(m1).isEmpty())

        // Logout (null account) and re-login as acct-b never leaks acct-a's learned languages
        s2.recordLearnedLanguages(m1, langs)
        s2.setActiveAccount(null)
        assertTrue(s2.getLearnedLanguages(m1).isEmpty())
        s2.setActiveAccount("acct-b")
        assertTrue(s2.getLearnedLanguages(m1).isEmpty())
    }
}
