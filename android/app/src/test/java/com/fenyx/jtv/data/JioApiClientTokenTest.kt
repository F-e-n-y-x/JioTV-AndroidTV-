package com.fenyx.jtv.data

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pure-function tests for the Akamai `__hdnea__` token helpers. These drive the transparent
 * token-refresh path in the player, so they are the safety net for the Media3 upgrade — a regression
 * here would silently break live playback (403 loops / black screens) without failing to compile.
 */
class JioApiClientTokenTest {

    @Test
    fun extractHdnea_returnsEverythingAfterTheMarker() {
        val url = "https://cdn.example/live/master.m3u8?__hdnea__=st=100~exp=1783000000~hmac=abc123"
        assertEquals("st=100~exp=1783000000~hmac=abc123", JioApiClient.extractHdneaToken(url))
    }

    @Test
    fun extractHdnea_emptyWhenMarkerAbsent() {
        assertEquals("", JioApiClient.extractHdneaToken("https://cdn.example/live/master.m3u8?foo=bar"))
    }

    @Test
    fun extractHdnea_emptyForEmptyInput() {
        assertEquals("", JioApiClient.extractHdneaToken(""))
    }

    @Test
    fun extractExpiry_readsExpEpochSeconds() {
        assertEquals(1783000000L, JioApiClient.extractTokenExpiryEpochSec("st=100~exp=1783000000~hmac=abc"))
    }

    @Test
    fun extractExpiry_zeroWhenNoExpField() {
        assertEquals(0L, JioApiClient.extractTokenExpiryEpochSec("st=100~hmac=abc"))
    }

    @Test
    fun extractExpiry_zeroForEmptyToken() {
        assertEquals(0L, JioApiClient.extractTokenExpiryEpochSec(""))
    }

    @Test
    fun tokenHelpers_composeEndToEnd() {
        // The real flow: pull the token out of the stream URL, then read its expiry from that token.
        val url = "https://cdn.jio/live/x.m3u8?__hdnea__=st=1~exp=1799999999~hmac=deadbeef"
        val token = JioApiClient.extractHdneaToken(url)
        assertEquals(1799999999L, JioApiClient.extractTokenExpiryEpochSec(token))
    }

    @Test
    fun streamTokenExpired_onlyWhenExpIsPast() {
        val url = "https://cdn.jio/live/x.mpd?__hdnea__=st=1~exp=1000~hmac=ab"
        org.junit.Assert.assertTrue(JioApiClient.isStreamTokenExpired(url, nowSec = 1000))
        org.junit.Assert.assertTrue(JioApiClient.isStreamTokenExpired(url, nowSec = 5000))
        org.junit.Assert.assertFalse(JioApiClient.isStreamTokenExpired(url, nowSec = 999))
        // No token / unreadable exp: let the player try.
        org.junit.Assert.assertFalse(JioApiClient.isStreamTokenExpired("https://cdn/x.m3u8", nowSec = 5000))
        org.junit.Assert.assertFalse(JioApiClient.isStreamTokenExpired("https://cdn/x.m3u8?__hdnea__=st=1~hmac=ab", nowSec = 5000))
    }

    @Test
    fun emptyV31List_servesStaleCacheInsteadOfCaching() {
        org.junit.Assert.assertTrue(JioApiClient.useStaleCache(0))
        org.junit.Assert.assertFalse(JioApiClient.useStaleCache(1200))
        // A list that failed part-way (or without category names) is never cached as fresh.
        org.junit.Assert.assertTrue(JioApiClient.useStaleCache(1200, complete = false))
    }

    @Test
    fun extractAndRewriteHdnea_supportsBothSpellingsAndPreservesUnrelatedParams() {
        val dbl = "https://cdn.example/vod/master.mpd?quality=hd&__hdnea__=st=1~exp=1783000000~hmac=abc&foo=bar#frag"
        val single = "https://cdn.example/vod/master.m3u8?hdnea=st=2~exp=1783000100~hmac=def&lang=hi"
        val tokenless = "https://cdn.example/vod/master.m3u8?foo=bar&myhdnea=ignore"

        assertEquals("st=1~exp=1783000000~hmac=abc", JioApiClient.extractHdneaToken(dbl))
        assertEquals(1783000000L, JioApiClient.extractTokenExpiryEpochSec(JioApiClient.extractHdneaToken(dbl)))
        assertEquals("st=2~exp=1783000100~hmac=def", JioApiClient.extractHdneaToken(single))
        assertEquals(1783000100L, JioApiClient.extractTokenExpiryEpochSec(JioApiClient.extractHdneaToken(single)))
        assertEquals("", JioApiClient.extractHdneaToken(tokenless))

        // Rewrite updates ONLY the token value, keeping spelling and trailing query/fragment intact.
        assertEquals(
            "https://cdn.example/vod/master.mpd?quality=hd&__hdnea__=st=3~exp=1783000999~hmac=new&foo=bar#frag",
            JioApiClient.rewriteHdneaQueryParam(dbl, "st=3~exp=1783000999~hmac=new"),
        )
        assertEquals(
            "https://cdn.example/vod/master.m3u8?hdnea=st=4~exp=1783001234~hmac=new2&lang=hi",
            JioApiClient.rewriteHdneaQueryParam(single, "st=4~exp=1783001234~hmac=new2"),
        )
        assertEquals(tokenless, JioApiClient.rewriteHdneaQueryParam(tokenless, "st=5~exp=999~hmac=z"))
    }
}
