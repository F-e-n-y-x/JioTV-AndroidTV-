package com.fenyx.jtv.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicInteger

class OttContentMetadataRepositoryTest {

    @Rule
    @JvmField
    val tmp = TemporaryFolder()

    @Before
    fun setUp() {
        OttContentMetadataRepository.resetForTest()
    }

    private fun sampleJson(
        contentId: String = "862d5fe9e2dc54ccad0a356b00be59a4",
        providerId: String = "200200",
        language: String = "Tamil",
        totalDuration: Long = 8882L,
        playbackType: String = "playback",
        phoneTrailer: String? = "https://example.invalid/phone.m3u8",
        tabTrailer: String? = "https://example.invalid/tab.m3u8",
        tvTrailer: String? = "https://example.invalid/tv.m3u8",
        directors: String = """["  Director One  ", "", "Director Two"]""",
        starcast: String = """["  Actor A ", "Actor B", "   "]""",
    ): String {
        val urls = if (phoneTrailer == null && tabTrailer == null && tvTrailer == null) {
            "null"
        } else {
            buildString {
                append('{')
                val parts = mutableListOf<String>()
                phoneTrailer?.let { parts.add(""""PHONE":{"auto":"$it"}""") }
                tabTrailer?.let { parts.add(""""TAB":{"auto":"$it"}""") }
                tvTrailer?.let { parts.add(""""TV":{"auto":"$it"}""") }
                append(parts.joinToString(","))
                append('}')
            }
        }
        return """
            {
              "contentId": "$contentId",
              "contentType": "Movie",
              "name": "Sample Title",
              "banner": "metadata/banner.jpg",
              "image": "metadata/poster.jpg",
              "playbackType": "$playbackType",
              "bussinessType": "svod",
              "isPremium": true,
              "providerId": "$providerId",
              "year": "2026",
              "deepLinkUrl": "partner://secret/deep?tok=XYZ",
              "directors": $directors,
              "genres": ["Action", " Thriller ", "Action"],
              "totalDuration": $totalDuration,
              "description": "Test synopsis",
              "maturityRating": "A",
              "provider": "ProviderX",
              "starcast": $starcast,
              "language": "$language",
              "vendor": "VendorX",
              "trailer": {"trailerId":"t1","urls":$urls},
              "isLiveEvent": false
            }
        """.trimIndent()
    }

    @Test
    fun parseMetadata_handlesBussinessType_whitespace_durations_deepLink_andTrailerSchemes() {
        val parsed = OttContentMetadataRepository.parseContentMetadata(
            sampleJson(totalDuration = 6194L, playbackType = "deeplink"),
            expectedContentId = "862d5fe9e2dc54ccad0a356b00be59a4",
            expectedProviderId = "200200",
        )
        assertNotNull(parsed)
        assertEquals("svod", parsed!!.businessType)
        assertEquals("1h 43m", parsed.durationText)
        assertTrue(parsed.hasConfirmedPartnerHandoff)
        assertEquals(listOf("Action", "Thriller"), parsed.genres)
        assertEquals(listOf("Director One", "Director Two"), parsed.directors)
        assertEquals(listOf("Actor A", "Actor B"), parsed.cast)
        assertEquals("https://img.media.jio.com/metadata/banner.jpg?width=480&optimize=high", parsed.bannerUrl)
        assertEquals("https://example.invalid/phone.m3u8", parsed.trailerUrls?.urlFor(isTv = false, isTablet = false))
        assertEquals("https://example.invalid/tab.m3u8", parsed.trailerUrls?.urlFor(isTv = false, isTablet = true))
        assertEquals("https://example.invalid/tv.m3u8", parsed.trailerUrls?.urlFor(isTv = true, isTablet = false))

        // Ambiguous small duration (99) and zero duration (0) return null
        assertNull(OttContentMetadataRepository.normalizeMetadataDuration(99L))
        assertNull(OttContentMetadataRepository.normalizeMetadataDuration(0L))
        assertNull(OttContentMetadataRepository.normalizeMetadataDuration(-10L))
        assertEquals("2h 28m", OttContentMetadataRepository.normalizeMetadataDuration(8882L))

        // Invalid trailer scheme rejected (http://, javascript:)
        val badTrailer = OttContentMetadataRepository.parseContentMetadata(
            sampleJson(phoneTrailer = "http://insecure.invalid/t.m3u8", tabTrailer = "javascript:alert(1)", tvTrailer = null),
            expectedContentId = "862d5fe9e2dc54ccad0a356b00be59a4",
        )
        assertNull(badTrailer?.trailerUrls)

        // Content ID and provider ID mismatch rejected
        assertNull(OttContentMetadataRepository.parseContentMetadata(sampleJson(), expectedContentId = "wrong-id"))
        assertNull(OttContentMetadataRepository.parseContentMetadata(sampleJson(), expectedContentId = "862d5fe9e2dc54ccad0a356b00be59a4", expectedProviderId = "999999"))
    }

    @Test
    fun fetchMetadata_sendsNoAuthHeaders_cachesWithoutTrailerUrls_deduplicates_andFallsBackStale() = runBlocking {
        val calls = AtomicInteger(0)
        var capturedHeaders = emptyMap<String, String>()
        val gate = CompletableDeferred<Unit>()
        var failNext = false
        val transport = object : OttContentMetadataRepository.MetadataTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse {
                calls.incrementAndGet()
                capturedHeaders = headers
                gate.await()
                return if (failNext) OttRepository.HttpResponse(503, "")
                else OttRepository.HttpResponse(200, sampleJson())
            }
        }
        OttContentMetadataRepository.setAccountScope("acct-a")
        val d1 = async { OttContentMetadataRepository.fetchMetadata("862d5fe9e2dc54ccad0a356b00be59a4", "200200", transport, tmp.root, nowMs = 1_000L) }
        val d2 = async { OttContentMetadataRepository.fetchMetadata("862d5fe9e2dc54ccad0a356b00be59a4", "200200", transport, tmp.root, nowMs = 1_000L) }
        gate.complete(Unit)
        val results = awaitAll(d1, d2)
        assertEquals(1, calls.get())
        assertTrue(results.all { it is OttResult.Success })
        assertFalse(capturedHeaders.keys.any { it.equals("accesstoken", true) || it.equals("ssotoken", true) || it.equals("crmid", true) || it.equals("cookie", true) })

        // Verify disk cache contains no trailer URLs or deep links
        val diskText = tmp.root.walkTopDown().filter { it.isFile }.joinToString("\n") { it.readText() }
        assertFalse("must not persist trailer URL", diskText.contains("phone.m3u8"))
        assertFalse("must not persist deepLinkUrl", diskText.contains("partner://secret"))

        // Process restart: disk cache returns metadata with trailerUrls == null
        OttContentMetadataRepository.resetForTest()
        OttContentMetadataRepository.setAccountScope("acct-a")
        val fromDisk = OttContentMetadataRepository.fetchMetadata("862d5fe9e2dc54ccad0a356b00be59a4", "200200", transport, tmp.root, nowMs = 2_000L)
        assertTrue(fromDisk is OttResult.Success && fromDisk.fromCache)
        assertNull((fromDisk as OttResult.Success).data.trailerUrls)

        // Expired cache + upstream failure falls back to stale cache
        failNext = true
        val stale = OttContentMetadataRepository.fetchMetadata("862d5fe9e2dc54ccad0a356b00be59a4", "200200", transport, tmp.root, nowMs = 1_000L + OttContentMetadataRepository.DEFAULT_TTL_MS + 10_000L)
        assertTrue(stale is OttResult.Success && stale.isStaleFallback)
    }

    @Test
    fun fetchMetadata_ownerCancellationDoesNotCancelActiveWaiter() = runBlocking {
        val calls = AtomicInteger(0)
        val firstStarted = CompletableDeferred<Unit>()
        val allowFirst = CompletableDeferred<Unit>()
        val transport = object : OttContentMetadataRepository.MetadataTransport {
            override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse {
                if (calls.incrementAndGet() == 1) {
                    firstStarted.complete(Unit)
                    allowFirst.await()
                }
                return OttRepository.HttpResponse(200, sampleJson())
            }
        }
        val owner = launch { OttContentMetadataRepository.fetchMetadata("862d5fe9e2dc54ccad0a356b00be59a4", "200200", transport) }
        firstStarted.await()
        val waiter = async { OttContentMetadataRepository.fetchMetadata("862d5fe9e2dc54ccad0a356b00be59a4", "200200", transport) }
        owner.cancelAndJoin()
        val res = waiter.await()
        assertTrue(res is OttResult.Success)
        assertEquals(2, calls.get())
    }

    @Test
    fun trailerAutoplayEligibility_primaryAudioNote_andHasTrailerHintPersistence() = runBlocking {
        assertEquals(3_000L, OttContentMetadataRepository.TRAILER_AUTOPLAY_DELAY_MS)
        assertTrue(OttContentMetadataRepository.shouldAutoplayTrailer(true, true, true, false, false, false))
        assertFalse(OttContentMetadataRepository.shouldAutoplayTrailer(false, true, true, false, false, false))
        assertFalse(OttContentMetadataRepository.shouldAutoplayTrailer(true, false, true, false, false, false))
        assertFalse(OttContentMetadataRepository.shouldAutoplayTrailer(true, true, false, false, false, false))
        assertFalse(OttContentMetadataRepository.shouldAutoplayTrailer(true, true, true, true, false, false))
        assertFalse(OttContentMetadataRepository.shouldAutoplayTrailer(true, true, true, false, true, false))
        assertFalse(OttContentMetadataRepository.shouldAutoplayTrailer(true, true, true, false, false, true))

        assertTrue(OttContentMetadataRepository.shouldShowPrimaryAudioNote(0, "Tamil"))
        assertFalse(OttContentMetadataRepository.shouldShowPrimaryAudioNote(1, "Tamil"))
        assertFalse(OttContentMetadataRepository.shouldShowPrimaryAudioNote(5, "Tamil"))
        assertFalse(OttContentMetadataRepository.shouldShowPrimaryAudioNote(0, null))
        assertFalse(OttContentMetadataRepository.shouldShowPrimaryAudioNote(0, "  "))

        // Disk cache keeps hasTrailerHint=true while stripping signed trailer URLs
        val transport = object : OttContentMetadataRepository.MetadataTransport {
            override suspend fun get(url: String, headers: Map<String, String>) =
                OttRepository.HttpResponse(200, sampleJson())
        }
        OttContentMetadataRepository.setAccountScope("acct-a")
        OttContentMetadataRepository.fetchMetadata("862d5fe9e2dc54ccad0a356b00be59a4", "200200", transport, tmp.root, nowMs = 1_000L)
        OttContentMetadataRepository.resetForTest()
        OttContentMetadataRepository.setAccountScope("acct-a")
        val fromDisk = OttContentMetadataRepository.fetchMetadata("862d5fe9e2dc54ccad0a356b00be59a4", "200200", transport, tmp.root, nowMs = 2_000L) as OttResult.Success
        assertNull(fromDisk.data.trailerUrls)
        assertTrue(fromDisk.data.hasTrailerHint)
    }

    @Test
    fun previewVisibility_compactBreakpoint_andNoRepeatAutoplayAfterScroll() {
        // Compact layout breakpoint: phones & narrow tablet panes (<600dp), never TV.
        assertTrue(OttContentMetadataRepository.isCompactDetailsLayout(isTv = false, widthDp = 320f))
        assertTrue(OttContentMetadataRepository.isCompactDetailsLayout(isTv = false, widthDp = 360f))
        assertTrue(OttContentMetadataRepository.isCompactDetailsLayout(isTv = false, widthDp = 411f))
        assertTrue(OttContentMetadataRepository.isCompactDetailsLayout(isTv = false, widthDp = 599f))
        assertFalse(OttContentMetadataRepository.isCompactDetailsLayout(isTv = false, widthDp = 600f))
        assertFalse(OttContentMetadataRepository.isCompactDetailsLayout(isTv = true, widthDp = 411f))

        // Viewport-relative bounds visibility (default minVisibleFraction = 0.25f)
        assertTrue(OttContentMetadataRepository.isPreviewVisibleInViewport(0f, 200f, 0f, 800f))
        assertTrue(OttContentMetadataRepository.isPreviewVisibleInViewport(-150f, 50f, 0f, 800f)) // exactly 25% visible
        assertFalse(OttContentMetadataRepository.isPreviewVisibleInViewport(-151f, 49f, 0f, 800f)) // <25% visible
        assertFalse(OttContentMetadataRepository.isPreviewVisibleInViewport(-300f, -100f, 0f, 800f)) // completely above
        assertFalse(OttContentMetadataRepository.isPreviewVisibleInViewport(810f, 1010f, 0f, 800f)) // completely below
        assertFalse(OttContentMetadataRepository.isPreviewVisibleInViewport(Float.NaN, 200f, 0f, 800f))
        assertFalse(OttContentMetadataRepository.isPreviewVisibleInViewport(100f, 100f, 0f, 800f))

        // Prevent repeated autoplay after scrolling back up, while allowing manual replay.
        assertTrue(
            OttContentMetadataRepository.shouldStartTrailerPlayback(
                isKeepAliveEligible = true,
                hasTrailerUrl = true,
                alreadyPlayingThisToken = false,
                isManualReplay = false,
                hasAutoplayed = false,
            )
        )
        assertFalse(
            OttContentMetadataRepository.shouldStartTrailerPlayback(
                isKeepAliveEligible = true,
                hasTrailerUrl = true,
                alreadyPlayingThisToken = false,
                isManualReplay = false,
                hasAutoplayed = true,
            )
        )
        assertTrue(
            OttContentMetadataRepository.shouldStartTrailerPlayback(
                isKeepAliveEligible = true,
                hasTrailerUrl = true,
                alreadyPlayingThisToken = false,
                isManualReplay = true,
                hasAutoplayed = true,
            )
        )
        assertFalse(
            OttContentMetadataRepository.shouldStartTrailerPlayback(
                isKeepAliveEligible = true,
                hasTrailerUrl = true,
                alreadyPlayingThisToken = true,
                isManualReplay = false,
                hasAutoplayed = true,
            )
        )
    }

    @Test
    fun trailerController_lifecycle_unmutedOffscreen_noRepeat_replay_rapidScroll_andDisposal() {
        class FakeHandle(var throwOnStop: Boolean = false) : TrailerPlayerHandle {
            var mutedState = true
            var silenced = false
            var stopped = false
            var released = false
            var onFirstFrame: (() -> Unit)? = null
            var onEnded: (() -> Unit)? = null
            var onError: (() -> Unit)? = null
            override fun setMuted(muted: Boolean) { this.mutedState = muted }
            override fun silence() { silenced = true; mutedState = true }
            override fun stop() {
                stopped = true
                if (throwOnStop) throw IllegalStateException("stop failed")
            }
            override fun release() { released = true }
        }

        val created = mutableListOf<FakeHandle>()
        var nextThrowOnStop = false
        val controller = OttTrailerController(
            createPlayer = { _, ff, ended, err ->
                FakeHandle(throwOnStop = nextThrowOnStop).also {
                    it.onFirstFrame = ff
                    it.onEnded = ended
                    it.onError = err
                    created.add(it)
                }
            }
        )

        // 1. Visible -> playing -> unmuted -> fully offscreen -> silenced, stopped, released, UI synced.
        controller.resetForTitle("200140:hotspot2")
        assertTrue(controller.start("https://example.invalid/t.m3u8", isManualReplay = false, replayToken = 0))
        assertEquals(1, created.size)
        val p1 = created[0]
        p1.onFirstFrame?.invoke()
        assertTrue(controller.state.controlsVisible)
        assertFalse(controller.state.showTrailerButton)

        controller.setMuted(false)
        assertFalse(p1.mutedState)
        assertFalse(controller.state.muted)

        // Scroll completely offscreen (stop throws to prove release() still executes unconditionally!)
        nextThrowOnStop = false
        p1.throwOnStop = true
        controller.release()
        assertTrue("must silence player on offscreen", p1.silenced)
        assertTrue("must stop player on offscreen", p1.stopped)
        assertTrue("must release player even if stop() throws", p1.released)
        assertTrue("audio must be muted after release", p1.mutedState)
        assertFalse(controller.state.active)
        assertFalse(controller.state.controlsVisible)
        assertTrue(controller.state.showTrailerButton)

        // 2. Scroll back -> no automatic restart.
        assertFalse(controller.start("https://example.invalid/t.m3u8", isManualReplay = false, replayToken = 0))
        assertEquals(1, created.size)

        // 3. Manual replay -> visible -> playing (single new instance).
        controller.prepareReplay()
        assertTrue(controller.start("https://example.invalid/t.m3u8", isManualReplay = true, replayToken = 1))
        assertEquals(2, created.size)
        val p2 = created[1]
        assertTrue(controller.state.active)
        assertEquals(OttTrailerController.TrailerUiState.LOADING, controller.state.uiState)
        assertTrue(controller.state.showTrailerButton)
        p2.onFirstFrame?.invoke()
        assertEquals(OttTrailerController.TrailerUiState.PLAYING, controller.state.uiState)
        assertFalse(controller.state.showTrailerButton)

        // 4. Stale listener from p1 cannot corrupt p2.
        p1.onEnded?.invoke()
        assertTrue(controller.state.active)
        assertFalse(p2.released)

        // 5. Rapid re-start / duplicate token cannot create duplicate players.
        assertFalse(controller.start("https://example.invalid/t.m3u8", isManualReplay = true, replayToken = 1))
        assertEquals(2, created.size)

        // 6. Rapid scroll offscreen -> back (even with same manual replay token!) -> no automatic restart.
        controller.release()
        assertTrue(p2.silenced && p2.stopped && p2.released)
        assertFalse(controller.start("https://example.invalid/t.m3u8", isManualReplay = true, replayToken = 1))
        assertEquals(2, created.size)

        // 7. Navigation away / disposal releases everything and resets state.
        controller.prepareReplay()
        assertTrue(controller.start("https://example.invalid/t.m3u8", isManualReplay = true, replayToken = 2))
        val p3 = created[2]
        controller.releaseAll()
        assertTrue(p3.silenced && p3.stopped && p3.released)
        assertFalse(controller.state.active)
        assertEquals(3, created.size)
    }
}
