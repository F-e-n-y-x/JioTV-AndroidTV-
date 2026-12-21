package com.fenyx.jtv.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelPlanTest {
    private fun ch(business: String, premium: Boolean = false) =
        Channel(id = "1", name = "x", logoUrl = "", group = "", streamUrl = "", isPremium = premium, businessType = business)

    @Test fun onlyBusinessTypePremiumIsAPaidAddOn() {
        assertTrue(ch("premium").isPaidAddOn)
        assertTrue(ch("PREMIUM").isPaidAddOn)
        // is_premium alone is set on many channels every plan includes.
        assertFalse(ch("jio", premium = true).isPaidAddOn)
        assertFalse(ch("").isPaidAddOn)
    }
}
