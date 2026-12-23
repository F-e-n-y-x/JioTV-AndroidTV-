package com.fenyx.jtv.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnStreamWrongTest {
    @Test fun khelLiveNeverFallsBackToJio() = assertFalse(JioApiClient.ownStreamUsable("1998", catchup = false))
    @Test fun khelCatchupStillUsesJio() = assertTrue(JioApiClient.ownStreamUsable("1998", catchup = true))
    @Test fun otherChannelsFallBackAsBefore() = assertTrue(JioApiClient.ownStreamUsable("1984", catchup = false))
}
