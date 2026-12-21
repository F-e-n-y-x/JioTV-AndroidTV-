package com.fenyx.jtv.data

import org.junit.Assert.assertEquals
import org.junit.Test

class NumberWaitTest {

    @Test
    fun defaultIsThreeSeconds() {
        assertEquals(3_000, SettingsManager.numberWaitMs(null))
        assertEquals(3_000, SettingsManager.NUMBER_WAIT_DEFAULT_MS)
    }

    @Test
    fun choicesAreOneAndAHalfThreeAndFiveSeconds() {
        assertEquals(listOf(1_500, 3_000, 5_000), SettingsManager.NUMBER_WAIT_CHOICES_MS)
        SettingsManager.NUMBER_WAIT_CHOICES_MS.forEach { assertEquals(it, SettingsManager.numberWaitMs(it)) }
    }

    @Test
    fun anythingElseFallsBackToTheDefault() {
        // A restored backup or an older build's value must never mean "wait 0 ms" or "wait a minute".
        listOf(0, -1, 1_000, 60_000).forEach { assertEquals(3_000, SettingsManager.numberWaitMs(it)) }
    }
}
