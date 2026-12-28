package com.fenyx.jtv.data

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress

/** LinkProbe.probe against a local HTTP server (no outside network). */
class LinkProbeHttpTest {
    private lateinit var server: HttpServer
    private val base get() = "http://127.0.0.1:${server.address.port}"

    @Before fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        fun route(path: String, code: Int, body: String, delayMs: Long = 0) = server.createContext(path) { ex ->
            if (delayMs > 0) Thread.sleep(delayMs)
            val bytes = body.toByteArray()
            ex.sendResponseHeaders(code, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            if (bytes.isNotEmpty()) ex.responseBody.use { it.write(bytes) } else ex.close()
        }
        route("/dead.m3u8", 500, "Worker threw exception")
        route("/gone.m3u8", 404, "")
        route("/ok.m3u8", 200, "#EXTM3U\n#EXT-X-VERSION:3\n")
        route("/slow.m3u8", 200, "#EXTM3U\n", delayMs = 2_000)
        server.executor = java.util.concurrent.Executors.newCachedThreadPool()
        server.start()
    }

    @After fun stop() = server.stop(0)

    @Test fun relayAnswering500IsDeadAndBlamesTheHost() = runBlocking {
        val o = LinkProbe.probe("$base/dead.m3u8", emptyMap(), 3_000)
        assertEquals(Verdict.DEAD, o.verdict)
        assertEquals(500, o.code)
        assertTrue(o.blamesHost)
    }

    @Test fun missingStreamIsDeadForTheChannelOnly() = runBlocking {
        val o = LinkProbe.probe("$base/gone.m3u8", emptyMap(), 3_000)
        assertEquals(Verdict.DEAD, o.verdict)
        assertEquals(404, o.code)
        assertEquals(false, o.networkError)
        assertTrue(o.latencyMs >= 0L)
    }

    @Test fun manifestIsAlive() = runBlocking {
        assertEquals(Verdict.ALIVE, LinkProbe.probe("$base/ok.m3u8", mapOf("User-Agent" to "x"), 3_000).verdict)
    }

    @Test fun slowIsUnknownAndReturnsAtTheTimeout() = runBlocking {
        val t0 = System.nanoTime()
        val o = LinkProbe.probe("$base/slow.m3u8", emptyMap(), 300)
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertEquals(Verdict.UNKNOWN, o.verdict)
        assertTrue("took $ms ms", ms < 1_500)
    }

    @Test fun refusedConnectionIsADeadNetworkError() = runBlocking {
        val port = java.net.ServerSocket(0).use { it.localPort }
        val o = LinkProbe.probe("http://127.0.0.1:$port/x.m3u8", emptyMap(), 3_000)
        assertEquals(Verdict.DEAD, o.verdict)
        assertTrue(o.networkError)
    }
}
