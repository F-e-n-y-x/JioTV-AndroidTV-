package com.fenyx.jtv.ui.ott

import com.fenyx.jtv.data.OttContentMetadataRepository
import com.fenyx.jtv.data.OttTrailerController
import com.fenyx.jtv.data.OttTrailerController.TrailerUiState
import com.fenyx.jtv.data.TrailerPlayerHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OttTvDetailsTest {

    @Test
    fun heroViewportSizing_andTwoStateModes() {
        assertEquals(486f, tvHeroHeightDp(540f), 0.01f)
        assertEquals(648f, tvHeroHeightDp(720f), 0.01f)
        assertEquals(972f, tvHeroHeightDp(1080f), 0.01f)
        assertEquals(360f, tvHeroHeightDp(300f), 0.01f)

        // Exactly two deterministic TV states: HERO and RECOMMENDATIONS (no Trailers & More section).
        assertEquals(
            listOf(OttTvViewMode.HERO, OttTvViewMode.RECOMMENDATIONS),
            OttTvViewMode.entries,
        )
    }

    @Test
    fun horizontalScrim_clearsTrailerBrightnessOnRightHalf() {
        val stops = tvHeroHorizontalScrimStops.toMap()
        assertTrue(stops.getValue(0.00f) in 0.80f..0.92f)
        assertTrue(stops.getValue(0.35f) in 0.40f..0.60f)
        assertEquals(0.00f, stops.getValue(0.55f), 0.001f)
        assertEquals(0.00f, stops.getValue(1.00f), 0.001f)
    }

    @Test
    fun tvTrailerSession_interruptedResumesFromSavedPosition_completedNeverRepeats_reopenResets() {
        var createdCount = 0
        var releasedCount = 0
        val seekPositions = mutableListOf<Long>()
        var simulatedPosMs = 0L
        var lastFirstFrame: (() -> Unit)? = null
        var lastEnded: (() -> Unit)? = null

        lateinit var controller: OttTrailerController
        controller = OttTrailerController(
            createPlayer = { _, ff, ended, _ ->
                createdCount++
                seekPositions.add(controller.consumePendingStartPositionMs())
                lastFirstFrame = ff
                lastEnded = ended
                object : TrailerPlayerHandle {
                    override fun setMuted(muted: Boolean) = Unit
                    override fun currentPositionMs(): Long = simulatedPosMs
                    override fun silence() = Unit
                    override fun stop() = Unit
                    override fun release() { releasedCount++ }
                }
            }
        )

        // 1. Initial entry: starts muted at 0ms.
        controller.resetForTitle("200140:movie-1")
        assertTrue(controller.start("https://example.invalid/t.m3u8", isManualReplay = false, replayToken = 0, allowResumeInterrupted = true))
        lastFirstFrame?.invoke()
        assertEquals(1, createdCount)
        assertEquals(0L, seekPositions.last())
        assertTrue(controller.state.controlsVisible)
        assertTrue(controller.state.muted)

        // 2. User unmutes, watches to 18.5s, enters More Like This -> silenced/stopped/released, pos saved.
        controller.setMuted(false)
        simulatedPosMs = 18_500L
        controller.interruptAndRelease()
        assertEquals(1, releasedCount)
        assertFalse(controller.state.active)
        assertTrue(controller.state.muted)
        assertTrue(controller.state.interrupted)
        assertEquals(18_500L, controller.state.savedPositionMs)

        // 3. Return to HERO (after 3s delay): resumes muted from 18_500ms, never creates duplicate player.
        assertTrue(controller.start("https://example.invalid/t.m3u8", isManualReplay = false, replayToken = 0, allowResumeInterrupted = true))
        lastFirstFrame?.invoke()
        assertEquals(2, createdCount)
        assertEquals(18_500L, seekPositions.last())
        assertTrue(controller.state.muted)
        assertFalse(controller.state.interrupted)
        // Duplicate start while already active must fail.
        assertFalse(controller.start("https://example.invalid/t.m3u8", isManualReplay = false, replayToken = 0, allowResumeInterrupted = true))
        assertEquals(2, createdCount)

        // 4. Trailer finishes naturally -> marked ended, released, banner-only afterwards.
        lastEnded?.invoke()
        assertEquals(2, releasedCount)
        assertTrue(controller.state.ended)
        assertFalse(controller.state.active)
        assertFalse(controller.state.interrupted)

        // 5. Repeated DOWN/UP (interruptAndRelease + start) must NOT auto-replay after natural completion.
        controller.interruptAndRelease()
        assertFalse(controller.start("https://example.invalid/t.m3u8", isManualReplay = false, replayToken = 0, allowResumeInterrupted = true))
        assertEquals(2, createdCount)

        // 6. Exit details and reopen same title (releaseAll + resetForTitle) -> fresh autoplay allowed.
        controller.releaseAll()
        controller.resetForTitle("200140:movie-1")
        assertTrue(controller.start("https://example.invalid/t.m3u8", isManualReplay = false, replayToken = 0, allowResumeInterrupted = true))
        assertEquals(3, createdCount)
        assertEquals(0L, seekPositions.last())
    }

    @Test
    fun primaryAudioInfoNote_matchesMobileRule() {
        assertTrue(OttContentMetadataRepository.shouldShowPrimaryAudioNote(0, "Telugu"))
        assertFalse(OttContentMetadataRepository.shouldShowPrimaryAudioNote(1, "Telugu"))
        assertFalse(OttContentMetadataRepository.shouldShowPrimaryAudioNote(5, "Telugu"))
        assertFalse(OttContentMetadataRepository.shouldShowPrimaryAudioNote(0, null))
        assertFalse(OttContentMetadataRepository.shouldShowPrimaryAudioNote(0, " "))
    }

    @Test
    fun trailerButtonState_loadingDuplicateClicks_completedHidden_errorRetry_andReopenReset() {
        var createdCount = 0
        var lastFirstFrame: (() -> Unit)? = null
        var lastEnded: (() -> Unit)? = null
        var lastError: (() -> Unit)? = null
        val controller = OttTrailerController(
            createPlayer = { _, ff, ended, err ->
                createdCount++
                lastFirstFrame = ff
                lastEnded = ended
                lastError = err
                object : TrailerPlayerHandle {
                    override fun setMuted(muted: Boolean) = Unit
                    override fun silence() = Unit
                    override fun stop() = Unit
                    override fun release() = Unit
                }
            }
        )

        // 1. IDLE on open -> Watch Trailer visible.
        controller.resetForTitle("200140:movie-2")
        assertEquals(TrailerUiState.IDLE, controller.state.uiState)
        assertTrue(controller.state.showTrailerButton)

        // 2. Manual click during pending 3s autoplay -> immediate LOADING, single player.
        val token1 = controller.beginManualStart()
        assertEquals(1, token1)
        assertTrue(controller.start("https://example.invalid/t.m3u8", isManualReplay = true, replayToken = token1!!))
        assertEquals(TrailerUiState.LOADING, controller.state.uiState)
        assertTrue(controller.state.showTrailerButton)
        assertEquals(1, createdCount)

        // 3. Duplicate DPAD_CENTER clicks or stale autoplay timer while LOADING -> blocked synchronously.
        assertEquals(null, controller.beginManualStart())
        assertFalse(controller.start("https://example.invalid/t.m3u8", isManualReplay = false, replayToken = 0))
        assertFalse(controller.start("https://example.invalid/t.m3u8", isManualReplay = true, replayToken = 1))
        assertEquals(1, createdCount)

        // 4. First frame renders -> PLAYING, trailer action hidden.
        lastFirstFrame?.invoke()
        assertEquals(TrailerUiState.PLAYING, controller.state.uiState)
        assertFalse(controller.state.showTrailerButton)
        assertEquals(null, controller.beginManualStart())

        // 5. Error restores ERROR state, allows controlled retry (no duplicate clicks while retrying).
        lastError?.invoke()
        assertEquals(TrailerUiState.ERROR, controller.state.uiState)
        assertTrue(controller.state.showTrailerButton)
        val token2 = controller.beginManualStart()
        assertEquals(2, token2)
        assertTrue(controller.start("https://example.invalid/t.m3u8", isManualReplay = true, replayToken = token2!!))
        assertEquals(TrailerUiState.LOADING, controller.state.uiState)
        assertEquals(2, createdCount)

        // 6. First frame -> natural completion -> COMPLETED, trailer action stays HIDDEN, manual blocked.
        lastFirstFrame?.invoke()
        lastEnded?.invoke()
        assertEquals(TrailerUiState.COMPLETED, controller.state.uiState)
        assertFalse(controller.state.showTrailerButton)
        assertEquals(null, controller.beginManualStart())
        assertFalse(controller.start("https://example.invalid/t.m3u8", isManualReplay = false, replayToken = 0))
        assertEquals(2, createdCount)

        // 7. Exit details and reopen -> fresh IDLE eligibility.
        controller.releaseAll()
        controller.resetForTitle("200140:movie-2")
        assertEquals(TrailerUiState.IDLE, controller.state.uiState)
        assertTrue(controller.state.showTrailerButton)
        val token3 = controller.beginManualStart()
        assertEquals(1, token3)
    }

    @Test
    fun interruptedManualTrailer_stillWaitsThreeSecondDelayOnHeroReturn() {
        // Initial autoplay waits 3s.
        assertTrue(OttContentMetadataRepository.shouldDelayTrailerStart(isManualReplay = false, resumingInterrupted = false))
        // Fresh manual Watch Trailer click starts immediately without delay.
        assertFalse(OttContentMetadataRepository.shouldDelayTrailerStart(isManualReplay = true, resumingInterrupted = false))
        // Interrupted manual trailer returning to HERO MUST wait 3s again!
        assertTrue(OttContentMetadataRepository.shouldDelayTrailerStart(isManualReplay = true, resumingInterrupted = true))
        // Interrupted automatic trailer returning to HERO MUST also wait 3s!
        assertTrue(OttContentMetadataRepository.shouldDelayTrailerStart(isManualReplay = false, resumingInterrupted = true))
    }
}
