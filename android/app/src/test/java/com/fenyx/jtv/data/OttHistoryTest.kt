package com.fenyx.jtv.data

import kotlinx.coroutines.async
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OttHistoryTest {

    @Before
    fun setUp() {
        OttHistory.resetAudioForTest()
    }

    private fun movie(
        id: String = "m1",
        providerId: String = "200200",
        contentId: String? = id,
        language: String? = null,
        audioLanguages: List<OttAudioLanguage> = emptyList(),
    ) = OttCatalogItem(
        id = id,
        title = "Title $id",
        subtitle = null,
        description = null,
        imageUrl = null,
        streamType = OttStreamType.PROVIDER,
        providerId = providerId,
        channelId = contentId,
        contentId = contentId,
        subCategoryId = null,
        language = language,
        audioLanguages = audioLanguages,
    )

    @Test
    fun resolveAudioLanguages_prioritizesLearnedTracks_normalizesAndDeduplicates() {
        val meta = listOf(
            OttAudioLanguage("en", "English", isOriginal = true),
            OttAudioLanguage("hin", "Hindi"),
        )
        val item = movie(audioLanguages = meta)

        // Falls back to normalized, deduplicated metadata when nothing learned yet.
        val fromMeta = OttHistory.resolveAudioLanguages(item, emptyList(), partnerOnly = false)
        assertEquals(listOf("en", "hi"), fromMeta.map { it.code })
        assertEquals(listOf("English", "Hindi"), fromMeta.map { it.label })

        // Actual Media3 playback tracks override catalogue metadata and dedupe aliases.
        val learned = listOf(
            OttAudioLanguage("hi-IN", "hi-IN"),
            OttAudioLanguage("hin", "Hindi"),
            OttAudioLanguage("tam", "Tamil"),
            OttAudioLanguage("und", "Unknown"),
        )
        val resolved = OttHistory.resolveAudioLanguages(item, learned, partnerOnly = false)
        assertEquals(listOf("hi", "ta"), resolved.map { it.code })
        assertEquals(listOf("Hindi", "Tamil"), resolved.map { it.label })
        assertEquals(2, resolved.first().trackCount)
    }

    @Test
    fun singleOrMissingLanguageMetadata_doesNotShowSelectionControls() {
        val emptyItem = movie(language = "English", audioLanguages = emptyList())
        assertTrue(OttHistory.resolveAudioLanguages(emptyItem, emptyList(), false).isEmpty())
        assertNull(OttHistory.effectiveAudioSelection(emptyList(), "en"))

        val single = OttHistory.resolveAudioLanguages(
            movie(audioLanguages = listOf(OttAudioLanguage("hi", "Hindi"))),
            emptyList(),
            false,
        )
        assertEquals(1, single.size)
        assertNull(OttHistory.effectiveAudioSelection(single, "hi"))
    }

    @Test
    fun selectedAudio_persistsPerTitle_fallsBackWhenUnavailable_andIgnoresPartnerOnly() {
        val first = movie(id = "m1", providerId = "200200")
        val second = movie(id = "m2", providerId = "200200")
        val otherProvider = movie(id = "m1", providerId = "200140")

        OttHistory.recordLearnedAudio(first, listOf("hi-IN", "en", "tam", "und"))
        OttHistory.selectAudio(first, "Tamil")
        assertEquals("ta", OttHistory.selectedAudioOf(first))
        assertNull(OttHistory.selectedAudioOf(second))
        assertNull(OttHistory.selectedAudioOf(otherProvider))

        // Saved language restored when present; falls back cleanly to original/first when unavailable.
        val fullChoices = OttHistory.resolveAudioLanguages(first, OttHistory.audio.value[OttHistory.audioKey(first)]!!.learned, false)
        assertEquals("ta", OttHistory.effectiveAudioSelection(fullChoices, "ta"))
        val reducedChoices = listOf(
            OttAudioLanguage("en", "English", isOriginal = true),
            OttAudioLanguage("hi", "Hindi"),
        )
        assertEquals("en", OttHistory.effectiveAudioSelection(reducedChoices, "ta"))

        // Forget ("Start over") and Clear Continue Watching preserve audio preference.
        OttHistory.forget(first)
        OttHistory.clear()
        assertEquals("ta", OttHistory.selectedAudioOf(first))

        // Partner-app handoff titles hide selector and ignore JTV audio prefs/discovery.
        val partner = movie(id = "z1", providerId = "200022", audioLanguages = listOf(OttAudioLanguage("hi", "Hindi"), OttAudioLanguage("te", "Telugu")))
        OttHistory.selectAudio(partner, "te")
        OttHistory.markPartnerOnly(partner)
        OttHistory.selectAudio(partner, "hi")
        OttHistory.recordLearnedAudio(partner, listOf("hi", "te"))
        assertNull(OttHistory.selectedAudioOf(partner))
        assertTrue(OttHistory.resolveAudioLanguages(partner, emptyList(), OttHistory.audio.value[OttHistory.audioKey(partner)]!!.partnerOnly).isEmpty())
    }

    @Test
    fun audioJson_roundTrips_andResetsAcrossAccountSwitch() {
        val item = movie(id = "m1", providerId = "200200")
        val partner = movie(id = "z1", providerId = "200022")
        OttHistory.recordLearnedAudio(item, listOf("en", "hin"))
        OttHistory.selectAudio(item, "hin")
        OttHistory.markPartnerOnly(partner)

        val serialized = OttHistory.audioJson(OttHistory.audio.value)
        val parsed = OttHistory.parseAudio(serialized)
        assertEquals("hi", parsed[OttHistory.audioKey(item)]?.selectedCode)
        assertEquals(listOf("en", "hi"), parsed[OttHistory.audioKey(item)]?.learned?.map { it.code })
        assertTrue(parsed[OttHistory.audioKey(partner)]?.partnerOnly == true)
        assertFalse(parsed[OttHistory.audioKey(item)]?.partnerOnly == true)

        // Switching accounts resets in-memory audio prefs cleanly.
        OttHistory.resetAudioForTest(emptyMap())
        assertNull(OttHistory.selectedAudioOf(item))
    }

    @Test
    fun audioDisplayMode_matchesSingleVerifiedMultiPartnerAndHiddenStates() {
        // Multi-audio native title -> compact selectable chips (no helper text).
        assertEquals(
            OttHistory.AudioDisplayMode.MultiSelect,
            OttHistory.audioDisplayMode(choicesCount = 4, hasVerifiedLearned = true, partnerOnly = false, hasPrimaryLanguage = true),
        )
        // Scalar metadata language before playback -> highlighted read-only + helper text.
        assertEquals(
            OttHistory.AudioDisplayMode.SingleWithHint,
            OttHistory.audioDisplayMode(choicesCount = 1, hasVerifiedLearned = false, partnerOnly = false, hasPrimaryLanguage = true),
        )
        // Single language confirmed by Media3 -> highlighted read-only, NO helper text.
        assertEquals(
            OttHistory.AudioDisplayMode.SingleReadOnly,
            OttHistory.audioDisplayMode(choicesCount = 1, hasVerifiedLearned = true, partnerOnly = false, hasPrimaryLanguage = true),
        )
        // Partner-app title (e.g. ZEE5) -> read-only, NO helper text, NO selector even if metadata has 2 languages.
        assertEquals(
            OttHistory.AudioDisplayMode.SingleReadOnly,
            OttHistory.audioDisplayMode(choicesCount = 2, hasVerifiedLearned = false, partnerOnly = true, hasPrimaryLanguage = true),
        )
        // Missing language info -> hidden.
        assertEquals(
            OttHistory.AudioDisplayMode.Hidden,
            OttHistory.audioDisplayMode(choicesCount = 0, hasVerifiedLearned = false, partnerOnly = false, hasPrimaryLanguage = false),
        )
    }

    @Test
    fun fetchMetadataLanguage_parsesPrimaryAndPartnerDeepLink_andCaches() = kotlinx.coroutines.test.runTest {
        var calls = 0
        val transport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse {
                calls++
                assertEquals("296", headers["versioncode"])
                return when {
                    url.endsWith("bromance-1") -> OttRepository.HttpResponse(200, """{"language":"telugu","playbackType":"playback"}""")
                    url.endsWith("zee-1") -> OttRepository.HttpResponse(200, """{"language":"Hindi","playbackType":"deeplink"}""")
                    else -> OttRepository.HttpResponse(503, "")
                }
            }
        }
        val first = OttRepository.fetchMetadataLanguage("bromance-1", transport)
        val cached = OttRepository.fetchMetadataLanguage("bromance-1", transport)
        assertEquals("Telugu", first?.language)
        assertFalse(first?.isPartnerDeepLink == true)
        assertEquals(first, cached)
        assertEquals(1, calls)

        val zee = OttRepository.fetchMetadataLanguage("zee-1", transport)
        assertEquals("Hindi", zee?.language)
        assertTrue(zee?.isPartnerDeepLink == true)

        assertNull(OttRepository.fetchMetadataLanguage("missing-1", transport))
        assertNull(OttRepository.fetchMetadataLanguage(null, transport))
    }

    @Test
    fun fetchMetadataLanguage_deduplicatesConcurrentRequests_reusesCache_andIgnoresStaleFocus() = kotlinx.coroutines.test.runTest {
        OttRepository.clearAccountCache()
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val gate = kotlinx.coroutines.CompletableDeferred<OttRepository.HttpResponse>()
        var calls = 0
        val transport = object : OttRepository.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse {
                calls++
                if (url.endsWith("shared-1")) {
                    started.complete(Unit)
                    return gate.await()
                }
                return OttRepository.HttpResponse(200, """{"language":"Hindi","playbackType":"playback"}""")
            }
        }
        val heroCall = this.async { OttRepository.fetchMetadataLanguage("shared-1", transport) }
        val detailsCall = this.async { OttRepository.fetchMetadataLanguage("shared-1", transport) }
        started.await()
        gate.complete(OttRepository.HttpResponse(200, """{"language":"Telugu","playbackType":"playback"}"""))
        val a = heroCall.await()
        val b = detailsCall.await()
        assertEquals("Telugu", a?.language)
        assertEquals(a, b)
        assertEquals(1, calls)
        assertEquals("Telugu", OttRepository.cachedMetadataLanguage("shared-1")?.language)

        // Focus moves to another movie: cached metadata remains isolated per contentId.
        val other = OttRepository.fetchMetadataLanguage("other-2", transport)
        assertEquals("Hindi", other?.language)
        assertEquals("Telugu", OttRepository.cachedMetadataLanguage("shared-1")?.language)
    }

    @Test
    fun formatOttHeroFacts_usesMiddleDots_andHidesMissingSeparators() {
        val m = movie(id = "h1").copy(durationText = "2h 16m")
        assertEquals("2h 16m · Telugu", com.fenyx.jtv.ui.ott.formatOttHeroFacts(m, listOf("Telugu")))
        assertEquals(
            "2h 16m · Hindi · Tamil · Telugu · Malayalam",
            com.fenyx.jtv.ui.ott.formatOttHeroFacts(m, listOf("Hindi", "Tamil", "Telugu", "Malayalam")),
        )
        assertEquals("Telugu", com.fenyx.jtv.ui.ott.formatOttHeroFacts(movie(id = "h2"), listOf("Telugu")))
        assertEquals("2h 16m", com.fenyx.jtv.ui.ott.formatOttHeroFacts(m, emptyList()))
    }
}
