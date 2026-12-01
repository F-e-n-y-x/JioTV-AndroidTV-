package com.fenyx.jtv.ui.main

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MainStartupTest {

    @Test
    fun startupGate_startsLoading_preventsDuplicateFetch_andWaitsForFilterPipeline() {
        val gate = StartupLoadGate()
        assertTrue(gate.isLoading)

        assertTrue(gate.tryBeginFetch(alreadyLoaded = false))
        assertFalse(gate.tryBeginFetch(alreadyLoaded = false)) // duplicate fetch prevented

        // Publishing channels keeps isLoading=true until the async filter pipeline emits
        gate.onChannelsPublished(hasChannels = true)
        gate.onFetchFinished()
        assertTrue(gate.isLoading)

        // Even if the selected category is genuinely empty, emission completes loading
        assertTrue(gate.onFilteredEmitted(hasAllChannels = true))
        assertFalse(gate.isLoading)
    }

    @Test
    fun startupGate_clearsLoadingWhenNoChannelsFoundOrNetworkFails() {
        val gate = StartupLoadGate()
        assertTrue(gate.tryBeginFetch(alreadyLoaded = false))
        gate.onChannelsPublished(hasChannels = false)
        gate.onFetchFinished()
        assertFalse(gate.isLoading)
    }
}
