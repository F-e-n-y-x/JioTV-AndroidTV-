package com.fenyx.jtv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Zee5LinkTest {
    private val auth = JioApiClient.AuthData("s", "t", "c", "u", "d", "x")

    @Test
    fun `only ZEE5's own addresses are opened`() {
        listOf("zee5://www.zee5.com/movies/details/1", "zee5://www.zee5.com/x", "https://www.zee5.com/movies/a?t=1", "https://zee5.onelink.me/a")
            .forEach { assertTrue(it, OttRepository.isValidZee5DeepLink(it)) }
        listOf(null, "", "https://zee5.com.evil.example/a", "https://evil.example/?u=zee5.com", "https://zee5.com@evil.example/", "zee5://evil.example/a", "intent://zee5.com#Intent;end", "javascript:alert(1)", "file:///x", "not a link")
            .forEach { assertFalse("$it", OttRepository.isValidZee5DeepLink(it)) }
    }

    @Test
    fun `links are kept for ZEE5 answers only and never written out`() {
        fun parse(algo: Int) = OttRepository.parsePlaybackOutcome("""{"algoNumber":$algo,"nativeDeepLinkUrl":"zee5://www.zee5.com/movies/details/1?token=secret","deepLinkUrl":"https://www.zee5.com/a?token=secret"}""", auth, true) as OttPlaybackResolution.PartnerDeepLink
        val zee5 = parse(10)
        assertEquals("zee5://www.zee5.com/movies/details/1?token=secret", zee5.nativeDeepLinkUrl)
        assertEquals("https://www.zee5.com/a?token=secret", zee5.deepLinkUrl)
        assertFalse(zee5.toString().contains("secret"))
        assertNull(parse(3).nativeDeepLinkUrl)
        assertNull(parse(3).deepLinkUrl)
    }
}
