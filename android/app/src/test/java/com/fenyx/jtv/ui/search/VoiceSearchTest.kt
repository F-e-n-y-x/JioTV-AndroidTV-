package com.fenyx.jtv.ui.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSearchTest {
    @Test
    fun `silence, no internet and a refused microphone lead to different things`() {
        assertEquals(VoiceFailure.NotHeard, voiceFailure(7)) // no match
        assertEquals(VoiceFailure.NotHeard, voiceFailure(6)) // nobody spoke
        assertEquals(VoiceFailure.NoInternet, voiceFailure(2))
        assertEquals(VoiceFailure.SystemPopup, voiceFailure(9))
        assertEquals(VoiceFailure.OtherLanguage, voiceFailure(12))
        assertEquals(VoiceFailure.NotWorking, voiceFailure(8)) // busy
        assertEquals(VoiceFailure.NotWorking, voiceFailure(999))
    }

    @Test
    fun `every step has an end, so it can never freeze`() {
        VoicePhase.entries.filter { it != VoicePhase.Off }.forEach { assertTrue("$it", it.limitMs in 1_000..15_000) }
    }
}
