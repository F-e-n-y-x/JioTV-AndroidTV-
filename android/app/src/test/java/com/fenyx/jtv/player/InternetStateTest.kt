package com.fenyx.jtv.player

import com.fenyx.jtv.R
import com.fenyx.jtv.ui.player.endsWithInternet
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InternetStateTest {
    @Test
    fun `a pulled cable and a dead router both count as no internet, and as back again`() {
        val s = InternetState(connected = true)
        s.network(confirmedNow = true); assertTrue(s.usable)
        s.lost(); assertFalse(s.usable)
        // The network is there again, the internet not yet.
        s.network(confirmedNow = false); assertFalse(s.usable)
        s.network(confirmedNow = true); assertTrue(s.usable)
        // Still on Wi-Fi, but the line behind it is down.
        s.network(confirmedNow = false); assertFalse(s.usable)
    }

    @Test
    fun `a network Android can never confirm is not called offline`() {
        val s = InternetState(connected = true)
        s.network(confirmedNow = false); assertTrue(s.usable)
        s.lost(); assertFalse(s.usable)
        s.network(confirmedNow = false); assertTrue(s.usable)
    }

    @Test
    fun `started without a network, or held back by a firewall`() {
        assertFalse(InternetState(connected = false).usable)
        val s = InternetState(connected = true)
        s.network(confirmedNow = true)
        s.blocked(true); assertFalse(s.usable)
        s.blocked(false); assertTrue(s.usable)
    }

    @Test
    fun `only errors a missing connection can cause go away with it`() {
        assertTrue(endsWithInternet(R.string.player_err_picture_stopped))
        assertTrue(endsWithInternet(R.string.player_err_did_not_load))
        assertTrue(endsWithInternet(R.string.player_err_offline))
        assertTrue(endsWithInternet(R.string.player_err_no_replay))
        assertFalse(endsWithInternet(R.string.player_err_not_signed_in))
        assertFalse(endsWithInternet(R.string.player_err_not_provided))
    }
}
