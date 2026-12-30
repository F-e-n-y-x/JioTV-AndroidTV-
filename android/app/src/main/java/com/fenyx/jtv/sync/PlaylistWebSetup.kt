package com.fenyx.jtv.sync

import android.content.Context
import com.fenyx.jtv.data.Playlist
import com.fenyx.jtv.data.SettingsManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * "Add a playlist from your phone or PC": while its screen is open on the TV, a tiny page on the home
 * network (http://<tv-ip>:8765) takes an M3U link or an Xtream login and saves it as a playlist.
 *
 * Safe by construction: LAN addresses only ([MiniHttpServer]); every save needs the 4-digit code shown on
 * the TV, and 5 wrong codes stop the server; it runs only while the screen is open and at most 10
 * minutes; it never sends saved playlists or passwords back; JSON-only POST (a web page elsewhere can't
 * send one without a CORS preflight, which is never answered).
 */
object PlaylistWebSetup {
    const val PORT = 8765
    private const val MAX_WRONG = 5
    private const val LIFETIME_MS = 10 * 60 * 1000L

    data class State(
        val running: Boolean = false,
        /** "http://192.168.1.20:8765", or null when the TV has no home-network address. */
        val address: String? = null,
        val code: String = "",
        /** Name of the playlist just added from the page. */
        val added: String? = null,
        /** The server stopped after too many wrong codes or the time limit. */
        val stoppedReason: Reason? = null,
    )

    enum class Reason { WRONG_CODES, TIMEOUT }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private var server: MiniHttpServer? = null
    private var timer: Job? = null
    private var wrong = 0

    @Synchronized
    fun start(context: Context, scope: CoroutineScope) {
        if (server != null) return
        val app = context.applicationContext
        val settings = SettingsManager(app)
        val code = (1000..9999).random().toString()
        wrong = 0
        val srv = MiniHttpServer { req -> route(req, settings, code) }
        val port = runCatching { srv.start(scope, PORT) }.getOrNull()
        if (port == null) { _state.value = State(); return }
        server = srv
        _state.value = State(running = true, address = lanIp()?.let { "http://$it:$port" }, code = code)
        timer = scope.launch { delay(LIFETIME_MS); stop(Reason.TIMEOUT) }
    }

    @Synchronized
    fun stop(reason: Reason? = null) {
        server?.stop()
        server = null
        timer?.cancel()
        timer = null
        _state.value = _state.value.copy(running = false, stoppedReason = reason)
    }

    private suspend fun route(req: MiniHttpServer.Request, settings: SettingsManager, code: String): MiniHttpServer.Response = when {
        req.method == "GET" && (req.path == "/" || req.path == "/index.html") ->
            MiniHttpServer.Response(200, PAGE, "text/html; charset=utf-8")
        req.method == "POST" && req.path == "/add" -> add(req, settings, code)
        else -> MiniHttpServer.Response(404, """{"error":"not found"}""")
    }

    private suspend fun add(req: MiniHttpServer.Request, settings: SettingsManager, code: String): MiniHttpServer.Response {
        if (req.header("content-type")?.startsWith("application/json") != true) return err(415, "json")
        val o = runCatching { JSONObject(req.body) }.getOrNull() ?: return err(400, "bad")
        if (o.optString("code") != code) {
            if (++wrong >= MAX_WRONG) stop(Reason.WRONG_CODES)
            return err(403, "code")
        }
        val current = settings.playlistsFlow.first()
        val block = Playlist.freeBlock(current) ?: return err(409, "full")
        val xtream = o.optString("kind") == Playlist.XTREAM
        val p = Playlist(
            id = Playlist.newId(),
            name = o.optString("name").trim().take(40),
            kind = if (xtream) Playlist.XTREAM else Playlist.M3U,
            url = if (xtream) "" else o.optString("url").trim(),
            server = if (xtream) o.optString("server").trim() else "",
            user = if (xtream) o.optString("user").trim() else "",
            pass = if (xtream) o.optString("pass") else "",
            format = if (o.optString("format") == "m3u8") "m3u8" else "ts",
            block = block,
            userAgent = Playlist.cleanHeader(o.optString("ua")),
            guide = Playlist.splitLinks(o.optString("guide")).joinToString("\n"),
        ).named()
        Playlist.problem(p)?.let { return err(400, it.name.lowercase()) }
        settings.setPlaylists(current + p)
        _state.value = _state.value.copy(added = p.name)
        return MiniHttpServer.Response(200, JSONObject().put("ok", true).put("name", p.name).toString())
    }

    private fun err(status: Int, what: String) = MiniHttpServer.Response(status, JSONObject().put("error", what).toString())

    /** The TV's home-network IPv4 address (Wi-Fi or Ethernet), or null. */
    private fun lanIp(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .sortedBy { if (it.name.startsWith("wlan") || it.name.startsWith("eth")) 0 else 1 }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && !it.isLoopbackAddress && LanAddress.isPrivate(it) }
            ?.hostAddress
    }.getOrNull()

    /** The whole page: no external scripts, fonts or images. Messages are fixed strings, nothing is echoed back. */
    private val PAGE = """
<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>JTV · Add playlist</title>
<style>
:root{color-scheme:light dark;--a:#e4572e}
body{font:16px/1.45 system-ui,sans-serif;margin:0;padding:24px;max-width:520px;margin-inline:auto}
h1{font-size:22px;margin:0 0 4px}p{margin:0 0 16px;opacity:.75}
label{display:block;font-weight:600;margin:14px 0 4px}
input,select{width:100%;box-sizing:border-box;padding:11px;font:inherit;border:1px solid #8886;border-radius:8px;background:transparent;color:inherit}
.tabs{display:flex;gap:8px;margin-top:16px}.tabs button{flex:1;padding:10px;border-radius:8px;border:1px solid #8886;background:transparent;color:inherit;font:inherit;cursor:pointer}
.tabs button.on{background:var(--a);border-color:var(--a);color:#fff}
.go{margin-top:22px;width:100%;padding:13px;border:0;border-radius:8px;background:var(--a);color:#fff;font:600 17px system-ui;cursor:pointer}
#msg{margin-top:14px;font-weight:600}.hide{display:none}small{opacity:.7}
</style></head><body>
<h1>Add a playlist to JTV</h1>
<p>It shows up on your TV in its own section.</p>
<form id="f" autocomplete="off">
<label for="name">Name</label><input id="name" maxlength="40" placeholder="My IPTV (optional)">
<div class="tabs"><button type="button" id="tm" class="on">M3U link</button><button type="button" id="tx">Xtream login</button></div>
<div id="m3u"><label for="url">M3U link</label><input id="url" type="url" placeholder="https://example.com/playlist.m3u"></div>
<div id="xt" class="hide">
<label for="server">Server</label><input id="server" placeholder="http://server.example:8080">
<label for="user">Username</label><input id="user" autocapitalize="off">
<label for="pass">Password</label><input id="pass" type="password">
<label for="format">Stream format</label><select id="format"><option value="ts">MPEG-TS (most servers)</option><option value="m3u8">HLS (m3u8)</option></select>
</div>
<label for="guide">Programme guide link (optional)</label><input id="guide" type="url" placeholder="XMLTV link, like https://example.com/guide.xml.gz">
<label for="ua">User-Agent (optional)</label><input id="ua" maxlength="300" autocapitalize="off" placeholder="Only if your provider asks for one">
<label for="code">Code shown on the TV</label><input id="code" inputmode="numeric" maxlength="4" pattern="[0-9]{4}" required>
<button class="go" type="submit">Add playlist</button>
<div id="msg" role="status"></div>
<small>Only works on your home network while the "Add from phone or PC" screen is open on the TV.</small>
</form>
<script>
var kind='m3u',$=function(i){return document.getElementById(i)};
function pick(k){kind=k;$('tm').className=k=='m3u'?'on':'';$('tx').className=k=='xtream'?'on':'';$('m3u').className=k=='m3u'?'':'hide';$('xt').className=k=='xtream'?'':'hide'}
$('tm').onclick=function(){pick('m3u')};$('tx').onclick=function(){pick('xtream')};
var T={code:'Wrong code. Check the code on the TV.',name:'Enter a name.',guide:'The guide link must start with http:// or https://.',link:'Enter a full link starting with http:// or https://.',server:'Enter the server address, like http://server.example:8080.',login:'Enter the username and password.',full:'The TV already has 10 playlists. Remove one first.'};
$('f').onsubmit=function(e){e.preventDefault();var m=$('msg');m.textContent='Adding…';
var b={code:$('code').value.trim(),name:$('name').value,kind:kind,url:$('url').value,server:$('server').value,user:$('user').value,pass:$('pass').value,format:$('format').value,ua:$('ua').value,guide:$('guide').value};
fetch('/add',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(b)}).then(function(r){return r.json().then(function(j){return[r.ok,j]})})
.then(function(x){if(x[0]){m.textContent='Added. Look at your TV: the channels load in a moment.';$('f').reset();pick('m3u')}else m.textContent=T[x[1].error]||'Could not add it. Try again.'})
.catch(function(){m.textContent='The TV is not answering. Is the screen still open on the TV?'})};
</script></body></html>
""".trimIndent()
}
