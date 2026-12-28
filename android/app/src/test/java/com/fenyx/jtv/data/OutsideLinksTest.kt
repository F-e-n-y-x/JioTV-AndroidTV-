package com.fenyx.jtv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OutsideLinksTest {

    // ── host extraction ──
    @Test fun hostOfTakesTheLowercaseHost() {
        assertEquals("sliv.tgaadi.workers.dev", LinkProbe.hostOf("https://SLIV.tgaadi.workers.dev/sonyaathsd.m3u8?x=1"))
        assertEquals("jiotvpllive.cdn.jio.com", LinkProbe.hostOf("https://jiotvpllive.cdn.jio.com:443/a/b.mpd"))
    }

    @Test fun hostOfIsNullForGarbage() {
        assertNull(LinkProbe.hostOf("not a url"))
        assertNull(LinkProbe.hostOf(""))
    }

    // ── probe classification ──
    @Test fun httpErrorsAreDead() {
        for (code in listOf(400, 403, 404, 410, 500, 502, 503)) {
            assertEquals("$code", Verdict.DEAD, LinkProbe.classify(code, "").verdict)
        }
    }

    @Test fun okWithAManifestIsAlive() {
        assertEquals(Verdict.ALIVE, LinkProbe.classify(200, "#EXTM3U\n#EXT-X-VERSION:3").verdict)
        assertEquals(Verdict.ALIVE, LinkProbe.classify(200, "\uFEFF <?xml version=\"1.0\"?><MPD").verdict)
        assertEquals(Verdict.ALIVE, LinkProbe.classify(206, "<MPD xmlns=").verdict)
    }

    @Test fun okWithSomethingElseIsDead() {
        assertEquals(Verdict.DEAD, LinkProbe.classify(200, "<html>Worker threw exception</html>").verdict)
        assertEquals(Verdict.DEAD, LinkProbe.classify(200, "").verdict)
    }

    @Test fun oddStatusIsUnknown() {
        assertEquals(Verdict.UNKNOWN, LinkProbe.classify(304, "").verdict)
    }

    @Test fun timeoutIsUnknownNotAlive() {
        assertEquals(Verdict.UNKNOWN, LinkProbe.classifyError(java.net.SocketTimeoutException("read timed out")).verdict)
        assertEquals(Verdict.UNKNOWN, LinkProbe.classifyError(java.io.InterruptedIOException("timeout")).verdict)
    }

    @Test fun refusedOrUnresolvableIsADeadNetworkError() {
        val o = LinkProbe.classifyError(java.net.ConnectException("refused"))
        assertEquals(Verdict.DEAD, o.verdict)
        assertTrue(o.networkError)
        assertTrue(LinkProbe.classifyError(java.net.UnknownHostException("x")).networkError)
    }

    @Test fun forJioANetworkErrorIsUnknown() {
        assertEquals(Verdict.UNKNOWN, LinkProbe.classifyError(java.net.ConnectException("x")).forJio())
        assertEquals(Verdict.DEAD, LinkProbe.classify(404, "").forJio())
    }

    @Test fun serverErrorsAndNetworkErrorsBlameTheHost() {
        assertTrue(LinkProbe.classify(500, "").blamesHost)
        assertTrue(LinkProbe.classify(503, "").blamesHost)
        assertTrue(LinkProbe.classifyError(java.net.ConnectException("x")).blamesHost)
        assertFalse(LinkProbe.classify(404, "").blamesHost)
        assertFalse(LinkProbe.classify(200, "<html>").blamesHost)
    }

    // ── dead-link store ──
    private val h = 6 * 3600_000L
    private val c = 2 * 3600_000L

    @Test fun aDeadHostSkipsEveryChannelOnIt() {
        val s = DeadLinkStore(h, c)
        s.markHost("sliv.tgaadi.workers.dev", now = 1_000)
        assertTrue(s.isDead("154", "sliv.tgaadi.workers.dev", now = 2_000))
        assertTrue(s.isDead("872", "sliv.tgaadi.workers.dev", now = 2_000))
        assertFalse(s.isDead("872", "other.example", now = 2_000))
    }

    @Test fun aDeadChannelOnlySkipsThatChannel() {
        val s = DeadLinkStore(h, c)
        s.markChannel("154", now = 1_000)
        assertTrue(s.isDead("154", "a.example", now = 2_000))
        assertFalse(s.isDead("155", "a.example", now = 2_000))
    }

    @Test fun marksExpire() {
        val s = DeadLinkStore(h, c)
        s.markHost("a.example", now = 0)
        s.markChannel("154", now = 0)
        assertTrue(s.isDead("1", "a.example", now = h - 1))
        assertFalse(s.isDead("1", "a.example", now = h))
        assertFalse(s.isDead("154", "b.example", now = c))
    }

    @Test fun aHostThatAnswersOkClearsItsMarks() {
        val s = DeadLinkStore(h, c)
        s.markHost("a.example", now = 0)
        s.markChannel("154", now = 0)
        assertTrue(s.clear("154", "a.example"))
        assertFalse(s.isDead("154", "a.example", now = 1))
        assertFalse(s.clear("154", "a.example"))
    }

    @Test fun hostMarkedAtReportsTheMarkTime() {
        val s = DeadLinkStore(h, c)
        assertNull(s.hostMarkedAt("a.example", now = 5))
        s.markHost("a.example", now = 5)
        assertEquals(5L, s.hostMarkedAt("a.example", now = 10))
    }

    @Test fun serializeAndLoadRoundTripDroppingExpiredAndGarbage() {
        val s = DeadLinkStore(h, c)
        s.markHost("a.example", now = 100)
        s.markChannel("154", now = 200)
        s.markChannel("old", now = -c)
        val text = s.serialize(now = 300)
        assertFalse(text.contains("old"))
        val t = DeadLinkStore(h, c)
        t.load(text + "garbage line\nhost\tb.example\tnot-a-number\nweird\tx\t1\n", now = 300)
        assertTrue(t.isDead("9", "a.example", now = 300))
        assertTrue(t.isDead("154", null, now = 300))
        assertFalse(t.isDead("9", "b.example", now = 300))
        assertEquals(text, t.serialize(now = 300))
    }

    @Test fun nullHostOnlyChecksTheChannel() {
        val s = DeadLinkStore(h, c)
        assertFalse(s.isDead("154", null, now = 0))
    }

    // ── DASH/HLS choice from the probes (null = that URL is absent) ──
    @Test fun aliveDashIsUsedAndSaved() {
        assertEquals(LiveModeChoice(useMpd = true, remember = Remember.DISK), chooseLiveMode(Verdict.ALIVE, Verdict.ALIVE))
        assertEquals(LiveModeChoice(true, Remember.DISK), chooseLiveMode(Verdict.ALIVE, null))
    }

    @Test fun deadDashWithAliveHlsSavesHls() {
        assertEquals(LiveModeChoice(false, Remember.DISK), chooseLiveMode(Verdict.DEAD, Verdict.ALIVE))
    }

    @Test fun aDashThatDoesNotAnswerIsNeverSavedAsDash() {
        // 9X channels: the DASH hangs; HLS works -> HLS for this session, nothing on disk.
        assertEquals(LiveModeChoice(false, Remember.SESSION), chooseLiveMode(Verdict.UNKNOWN, Verdict.ALIVE))
        // Nothing better known: try DASH, remember nothing.
        assertEquals(LiveModeChoice(true, Remember.NONE), chooseLiveMode(Verdict.UNKNOWN, Verdict.DEAD))
        assertEquals(LiveModeChoice(true, Remember.NONE), chooseLiveMode(Verdict.UNKNOWN, Verdict.UNKNOWN))
        assertEquals(LiveModeChoice(true, Remember.NONE), chooseLiveMode(Verdict.UNKNOWN, null))
    }

    @Test fun deadDashWithUnknownHlsTriesHlsWithoutSaving() {
        assertEquals(LiveModeChoice(false, Remember.SESSION), chooseLiveMode(Verdict.DEAD, Verdict.UNKNOWN))
    }

    @Test fun bothDeadIsUnavailable() {
        assertNull(chooseLiveMode(Verdict.DEAD, Verdict.DEAD))
        assertNull(chooseLiveMode(Verdict.DEAD, null))
        assertNull(chooseLiveMode(null, Verdict.DEAD))
    }

    @Test fun hlsOnly() {
        assertEquals(LiveModeChoice(false, Remember.DISK), chooseLiveMode(null, Verdict.ALIVE))
        assertEquals(LiveModeChoice(false, Remember.SESSION), chooseLiveMode(null, Verdict.UNKNOWN))
    }

    @Test fun zeeUsesDashOnlyWhenHlsIsDefinitelyDead() {
        assertEquals(true, zeeUsesDash(hasDash = true, hls = Verdict.DEAD))
        assertEquals(false, zeeUsesDash(hasDash = true, hls = Verdict.ALIVE))
        assertEquals(false, zeeUsesDash(hasDash = true, hls = Verdict.UNKNOWN))
        assertEquals(false, zeeUsesDash(hasDash = false, hls = Verdict.DEAD))
    }

    @Test fun sourceLatencyPrefersMeaningfullyFasterSource() {
        SourceLatency.clear()
        assertFalse(SourceLatency.isFaster("cncverse", "jio"))
        SourceLatency.record("jio", 240)
        SourceLatency.record("cncverse", 120)
        assertTrue(SourceLatency.isFaster("cncverse", "jio"))
        assertFalse(SourceLatency.isFaster("jio", "cncverse"))
        SourceLatency.record("cncverse", 220)
        // EWMA moves toward 220: (120*7 + 220*3)/10 = 150 (still >40ms faster than 240)
        assertEquals(150L, SourceLatency.get("cncverse"))
        SourceLatency.clear()
    }
}
