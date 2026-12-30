package com.fenyx.jtv.data

import android.util.Base64
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import kotlinx.coroutines.flow.first

object JioApiClient {
    private const val TAG = "JioApiClient"

    // Default Headers
    private const val USER_AGENT = "okhttp/4.12.0"
    private const val APP_NAME = "RJIL_JioTV"
    private const val OS = "android"
    private const val DEVICE_TYPE = "phone"
    private const val HOST = "jiotvapi.media.jio.com"

    // Jio's own languageIdMapping (apis/v1.3/dictionary/dictionary). The old table had 10 ids wrong
    // (5/8/9/10/11/12/13/14/15/16), which labelled e.g. "Sony Yay Tamil" as Telugu and made language
    // grouping pick the wrong feed.
    private val JIO_LANG_MAP: Map<String, String> = mapOf(
        "1" to "Hindi", "2" to "Marathi", "3" to "Punjabi", "4" to "Urdu", "5" to "Bengali", "6" to "English",
        "7" to "Malayalam", "8" to "Tamil", "9" to "Gujarati", "10" to "Odia", "11" to "Telugu",
        "12" to "Bhojpuri", "13" to "Kannada", "14" to "Assamese", "15" to "Nepali", "16" to "French"
    )

    data class CatchupParams(
        val srno: String,
        val programId: String = "",
        val beginMs: Long,
        val endMs: Long,
        val showtime: String = ""
    )

    data class AuthData(
        val ssoToken: String,
        val authToken: String,
        val crmid: String,
        val uniqueId: String,
        val deviceId: String,
        val userId: String,
        // Distinct from authToken — captured at OTP login and required (as a body field) by the
        // refreshtoken endpoint. Empty for server-mode logins (the server refreshes centrally).
        val refreshToken: String = ""
    )

    /** Jio rejected our refresh (e.g. "refresh token not found"): only a new sign-in fixes it. */
    class SessionExpiredException(message: String) : Exception(message)

    /** Thrown inside [refreshToken] when Jio's token service answers 4xx (as opposed to a network error). */
    private class RefreshRejectedException(message: String) : Exception(message)

    /**
     * Only one credential refresh may run at a time. Jio's refresh token is fragile: firing several
     * refreshes at once (parallel 401s, a retry storm) can leave it "not found", after which nothing
     * but a new OTP sign-in works — the "streams stop after a while" bug (issue #3).
     */
    private val refreshMutex = kotlinx.coroutines.sync.Mutex()

    /**
     * Access token Jio last REJECTED a refresh for. Until the user signs in again (new token) we don't
     * ask Jio again: the session is gone and repeated attempts only spam the token service.
     */
    @Volatile private var rejectedAuthToken: String? = null

    /** Last ahead-of-time refresh attempt, so a failing refresh isn't retried on every stream request. */
    @Volatile private var lastProactiveRefreshMs = 0L
    private const val PROACTIVE_RETRY_GAP_MS = 10 * 60 * 1000L

    /** Refresh the 12 h access token once it has less than this left, while it's still valid. */
    // Must exceed TokenRefreshScheduler's 3 h interval, or the token can expire between two checks.
    private const val ACCESS_TOKEN_REFRESH_LEAD_SEC = 4 * 60 * 60L

    /** `exp` claim (epoch seconds) of a JWT, or 0 when it can't be read. */
    fun jwtExpirySec(token: String): Long = try {
        val part = token.split(".").getOrNull(1) ?: ""
        val json = String(Base64.decode(part, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP))
        JSONObject(json).optLong("exp", 0L)
    } catch (e: Exception) {
        0L
    }

    /** Jio refused this one channel (geturl 403 even with fresh credentials). Not a login problem. */
    open class ChannelBlockedException(message: String) : Exception(message)

    /** geturl 403 with Jio code 3012 "No eligible plans found": the account's plan doesn't include this channel. */
    class ChannelNotInPlanException(val ui: com.fenyx.jtv.i18n.UiText) :
        ChannelBlockedException("This channel isn't in your Jio plan.")

    /** A geturl 403 body saying the channel isn't in the user's plan (code 3012). */
    internal fun isNotInPlanBody(body: String): Boolean =
        body.contains("No eligible plans", ignoreCase = true) || Regex("\"code\"\\s*:\\s*\"?3012\\b").containsMatchIn(body)

    /**
     * Jio refused several different channels in a row, even after a credential refresh: the account or
     * the network (VPN, IP outside India) is refused, not one channel (issue #4).
     */
    class AllChannelsRefusedException(message: String) : Exception(message)

    /** Live channels that got a geturl 403 since the last stream Jio handed out. */
    private val refusedInARow = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
    private const val REFUSED_CHANNELS_LIMIT = 4

    /** Jio handed back stream URLs, but every one of them is dead on its CDN (404 / not a manifest). */
    class ChannelUnavailableException(message: String) : Exception(message)

    /** A channel whose only right stream is the outside one ([OWN_STREAM_WRONG_IDS]), while that is down. */
    class OutsideSourceDownException(message: String) : Exception(message)

    /**
     * Per-channel choice made on first play this session: "hls" when the DASH (Widevine) URL is dead
     * but the non-DRM HLS works (several Zee regional channels), "mpd" when the DASH URL is fine.
     * Remembered so each channel only pays for the manifest check once.
     */
    private val streamModeCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** When each [streamModeCache] entry was learned (epoch ms), for the on-disk copy's expiry. */
    private val streamModeLearnedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    @Volatile private var streamModesLoaded = false
    private const val STREAM_MODE_FILE = "stream_modes.tsv"
    /** A learned mode is trusted for a day, then re-probed (a dead DASH can come back, or die). */
    private const val STREAM_MODE_TTL_MS = 24 * 60 * 60 * 1000L

    /**
     * Loads the per-channel DASH/HLS choice saved by an earlier run, so the first zap after an app
     * restart doesn't redo the manifest probe. Lines are `channelId<TAB>mode<TAB>learnedAtMs`.
     */
    private fun ensureStreamModesLoaded(context: android.content.Context) {
        if (streamModesLoaded) return
        synchronized(streamModeCache) {
            if (streamModesLoaded) return
            try {
                modesDir = context.filesDir
                val f = java.io.File(context.filesDir, STREAM_MODE_FILE)
                if (f.exists()) {
                    val now = System.currentTimeMillis()
                    f.forEachLine { line ->
                        val parts = line.split('\t')
                        val at = parts.getOrNull(2)?.toLongOrNull() ?: return@forEachLine
                        val mode = parts[1]
                        if ((mode == "mpd" || mode == "hls") && now - at in 0 until STREAM_MODE_TTL_MS) {
                            streamModeCache.putIfAbsent(parts[0], mode)
                            streamModeLearnedAt.putIfAbsent(parts[0], at)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't read saved stream modes: ${e.message}")
            }
            streamModesLoaded = true
        }
    }

    /** Remembers [mode] for [channelId] in memory and on disk (atomic rewrite of a tiny file). */
    private fun rememberStreamMode(context: android.content.Context, channelId: String, mode: String) {
        sessionModes.remove(channelId)
        streamModeCache[channelId] = mode
        streamModeLearnedAt[channelId] = System.currentTimeMillis()
        saveStreamModes(context.filesDir)
    }

    /**
     * Choices from an unsure probe (the DASH didn't answer but HLS did): used for this session only,
     * for [SESSION_MODE_TTL_MS], never written to disk. Value = mode to when it was picked.
     */
    private val sessionModes = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()
    private const val SESSION_MODE_TTL_MS = 30 * 60_000L
    /** The app's files dir, known once [ensureStreamModesLoaded] ran (lets [forgetStreamMode] skip a Context). */
    @Volatile private var modesDir: java.io.File? = null

    /** The DASH/HLS choice in force for [channelId]: saved, else this session's, else null (probe). */
    private fun learnedMode(channelId: String): String? =
        streamModeCache[channelId] ?: sessionModes[channelId]
            ?.takeIf { System.currentTimeMillis() - it.second in 0 until SESSION_MODE_TTL_MS }?.first

    private fun rememberMode(context: android.content.Context, channelId: String, mode: String, how: Remember) {
        when (how) {
            Remember.DISK -> rememberStreamMode(context, channelId, mode)
            Remember.SESSION -> sessionModes[channelId] = mode to System.currentTimeMillis()
            Remember.NONE -> Unit
        }
    }

    /**
     * Forgets the DASH/HLS choice learned for [channelId] (memory and disk), so its next play probes both
     * again. For the player to call when a stream that used a learned choice fails to play. True when
     * there was one.
     */
    fun forgetStreamMode(channelId: String): Boolean {
        val session = sessionModes.remove(channelId) != null
        val saved = streamModeCache.remove(channelId) != null
        streamModeLearnedAt.remove(channelId)
        if (saved) modesDir?.let { saveStreamModes(it) }
        return saved || session
    }

    private fun saveStreamModes(dir: java.io.File) {
        try {
            synchronized(streamModeCache) {
                val tmp = java.io.File(dir, "$STREAM_MODE_FILE.tmp")
                tmp.writeText(buildString {
                    streamModeCache.forEach { (id, m) ->
                        append(id).append('\t').append(m).append('\t')
                            .append(streamModeLearnedAt[id] ?: System.currentTimeMillis()).append('\n')
                    }
                })
                if (!tmp.renameTo(java.io.File(dir, STREAM_MODE_FILE))) tmp.delete()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't save stream modes: ${e.message}")
        }
    }

    /**
     * Live stream URLs resolved ahead of a zap for the channels next to the one playing (see
     * [prefetchStreamUrl]). [getStreamUrl] hands a valid entry out once instead of calling geturl.
     */
    private val streamUrlCache = StreamUrlCache(maxEntries = 6, marginSec = 20)

    /**
     * Third-party channels (Sony, Zee) whose outside link failed and then played from Jio's own stream:
     * zaps within [OWN_STREAM_MEMORY_MS] go straight to Jio instead of waiting on the dead link again.
     * Renewed by every Jio fetch for it (the token loop), so a playing channel never flips source.
     */
    private val ownStreamSince = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * Jio's Zee-network channels (Zee, &, Zing). shortcut: Jio's ids as of 2026-12-07; add new Zee
     * channels here if one shows YRF Music.
     */
    internal val ZEE_NETWORK_IDS = setOf(
        "153", "165", "167", "185", "413", "414", "442", "445", "464", "472", "484", "487", "488", "504",
        "572", "585", "625", "628", "652", "654", "657", "658", "659", "661", "722", "724", "929", "1351",
        "1358", "1360", "1691", "1745", "1746", "1751", "1839", "2256", "2742", "2757", "3031", "3051",
        "3476", "9030",
    )
    private const val OWN_STREAM_MEMORY_MS = 15 * 60_000L

    /**
     * Channels whose Jio stream shows another channel, so only the outside link may play them (#65).
     * 1998 Star Sports Khel: Jio's StarSportsKhel_MOB stream carries Aakash Aath (checked 2026-12-23),
     * and Jio's current channel list no longer has Khel. Remove an id once Jio's stream is right again.
     */
    internal val OWN_STREAM_WRONG_IDS = setOf("1998")

    /** True when Jio's own stream may stand in for [channelId] (live). */
    internal fun ownStreamUsable(channelId: String, catchup: Boolean): Boolean =
        catchup || channelId !in OWN_STREAM_WRONG_IDS

    /**
     * Resolves [channelId]'s live stream URL in the background and keeps it in [streamUrlCache] for
     * the next zap. Network only (geturl + the one-off manifest probe). Never refreshes credentials: a
     * prefetch that hits an expired token just gives up and the real zap handles it. Returns true
     * when a usable entry is cached.
     */
    suspend fun prefetchStreamUrl(context: android.content.Context, channelId: String, authData: AuthData): Boolean {
        if (streamUrlCache.hasValid(channelId, authData.authToken)) return true
        val data = resolveStreamUrl(context, channelId, authData, allowRefreshRetry = false, useCache = false, prefetch = true)
            .getOrNull() ?: return false
        return streamUrlCache.put(channelId, data, authData.authToken)
    }

    /**
     * Drops [channelId]'s own-stream memory and its dead-outside-link mark (not its relay's), so the next
     * play checks the outside link again; true when there was own-stream memory.
     */
    fun forgetOwnStream(channelId: String): Boolean {
        if (dead { clearChannel(channelId) }) saveDeadLinks()
        return ownStreamSince.remove(channelId) != null
    }

    /** [channelId]'s prefetched stream, left in the cache for the zap (fast channel switching preloads it). */
    fun peekPrefetched(channelId: String, authData: AuthData): StreamData? = streamUrlCache.peek(channelId, authData.authToken)

    /** Drops [channelId]'s prefetched URL (e.g. its stream failed). */
    fun invalidateStreamUrl(channelId: String) = streamUrlCache.remove(channelId)

    /**
     * Checks a Jio manifest. On the shared OkHttp client: the connection it opens to the CDN goes back
     * to the pool and is reused by the player's own manifest request right after. A connection error or
     * timeout is UNKNOWN (never learned as "this format is dead" or "alive").
     */
    private suspend fun probeJio(url: String, headers: Map<String, String>): Verdict =
        LinkProbe.probe(url, headers, JIO_PROBE_TIMEOUT_MS).forJio()

    private const val JIO_PROBE_TIMEOUT_MS = 5_000L
    /** Once HLS answered OK, how much longer the DASH probe may take before HLS is used this session. */
    private const val DASH_GRACE_MS = 1_500L

    // ── Dead outside links (#55, #56, #60) ──

    /** How long an outside link is checked before giving up on it for this zap (slow is not dead). */
    private const val OUTSIDE_PROBE_TIMEOUT_MS = 3_000L
    private const val DEAD_HOST_TTL_MS = 6 * 60 * 60_000L
    private const val DEAD_CHANNEL_TTL_MS = 2 * 60 * 60_000L
    /** A relay marked dead longer ago than this is re-checked in the background (at most this often). */
    private const val DEAD_HOST_RECHECK_MS = 30 * 60_000L
    private const val DEAD_LINKS_FILE = "dead_links.tsv"

    private val deadLinks = DeadLinkStore(DEAD_HOST_TTL_MS, DEAD_CHANNEL_TTL_MS)
    @Volatile private var deadLinksDir: java.io.File? = null
    private val hostRecheckAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val background = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    private fun <T> dead(block: DeadLinkStore.() -> T): T = synchronized(deadLinks) { deadLinks.block() }

    private fun ensureDeadLinksLoaded(context: android.content.Context) {
        if (deadLinksDir != null) return
        synchronized(deadLinks) {
            if (deadLinksDir != null) return
            val dir = context.filesDir
            try {
                val f = java.io.File(dir, DEAD_LINKS_FILE)
                if (f.exists()) deadLinks.load(f.readText(), System.currentTimeMillis())
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't read dead outside links: ${e.message}")
            }
            deadLinksDir = dir
        }
    }

    private fun saveDeadLinks() {
        val dir = deadLinksDir ?: return
        try {
            synchronized(deadLinks) {
                java.io.File(dir, DEAD_LINKS_FILE).writeTextAtomically(deadLinks.serialize(System.currentTimeMillis()))
            }
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't save dead outside links: ${e.message}")
        }
    }

    private fun markOutsideDead(channelId: String, host: String?, outcome: ProbeOutcome) {
        val now = System.currentTimeMillis()
        dead { if (outcome.blamesHost && host != null) markHost(host, now) else markChannel(channelId, now) }
        saveDeadLinks()
        Log.i(TAG, "Outside link for $channelId dead (${outcome.code}${if (outcome.networkError) ", unreachable" else ""}) on $host" +
            if (outcome.blamesHost) ": skipping that host" else "")
    }

    private fun clearOutsideDead(channelId: String, host: String?) {
        if (dead { clear(channelId, host) }) saveDeadLinks()
    }

    /** A relay marked dead a while ago gets one quiet check; an OK answer clears its mark. */
    private fun maybeRecheckHost(host: String, link: StreamData) {
        val now = System.currentTimeMillis()
        val markedAt = dead { hostMarkedAt(host, now) } ?: return
        if (now - markedAt < DEAD_HOST_RECHECK_MS) return
        val last = hostRecheckAt[host]
        if (last != null && now - last < DEAD_HOST_RECHECK_MS) return
        hostRecheckAt[host] = now
        background.launch {
            if (LinkProbe.probe(link.streamUrl, link.headers, OUTSIDE_PROBE_TIMEOUT_MS).verdict == Verdict.ALIVE) {
                Log.i(TAG, "Outside host $host answers again")
                if (dead { clear("", host) }) saveDeadLinks()
            }
        }
    }

    data class StreamData(
        val streamUrl: String,
        val licenseUrl: String,
        val isMpd: Boolean,
        val headers: Map<String, String>,
        val licenseHeaders: Map<String, String>,
        /** Not DASH and not known HLS (own-playlist links): the player detects the format itself. */
        val detectType: Boolean = false,
        /** The type to open it as, when neither its link nor the player would get it right (own-playlist links only). */
        val mimeType: String? = null,
        /** Where it came from, for the zap timing log: "jio-dash", "jio-hls+probe", "third-party", "prefetch/...". */
        val via: String = "",
    )

    private fun readResponseBody(connection: HttpURLConnection, isError: Boolean = false): String {
        val isGzip = "gzip".equals(connection.contentEncoding, ignoreCase = true)
        val rawStream = if (isError) (connection.errorStream ?: connection.inputStream) else connection.inputStream
        val stream = if (isGzip && rawStream != null) java.util.zip.GZIPInputStream(rawStream) else rawStream
        return stream?.bufferedReader()?.use { it.readText() } ?: ""
    }

    suspend fun sendOTP(mobile: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val formattedMobile = if (!mobile.startsWith("+91")) "+91$mobile" else mobile
            val base64Mobile = Base64.encodeToString(formattedMobile.toByteArray(), Base64.NO_WRAP)
            
            val url = URL("https://jiotvapi.media.jio.com/userservice/apis/v1/loginotp/send")
            val connection = url.openConnection() as HttpURLConnection
            connection.connectTimeout = 10000; connection.readTimeout = 15000
            connection.requestMethod = "POST"
            connection.setRequestProperty("user-agent", USER_AGENT)
            connection.setRequestProperty("os", OS)
            connection.setRequestProperty("host", HOST)
            connection.setRequestProperty("devicetype", DEVICE_TYPE)
            connection.setRequestProperty("appname", APP_NAME)
            connection.setRequestProperty("Content-Type", "application/json")
            connection.doOutput = true

            val body = JSONObject().apply {
                put("number", base64Mobile)
            }.toString()

            val writer = OutputStreamWriter(connection.outputStream)
            writer.write(body)
            writer.flush()
            writer.close()

            val responseCode = connection.responseCode
            if (responseCode in 200..299 || responseCode == 204) {
                Result.success(Unit)
            } else {
                val errorText = readResponseBody(connection, isError = true)
                Log.e(TAG, "sendOTP failed: $responseCode - $errorText")
                Result.failure(Exception("Failed to send OTP: $responseCode"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Exception in sendOTP", e)
            Result.failure(e)
        }
    }

    suspend fun verifyOTP(mobile: String, otp: String): Result<AuthData> = withContext(Dispatchers.IO) {
        try {
            val formattedMobile = if (!mobile.startsWith("+91")) "+91$mobile" else mobile
            val base64Mobile = Base64.encodeToString(formattedMobile.toByteArray(), Base64.NO_WRAP)
            val androidId = UUID.randomUUID().toString()

            val url = URL("https://jiotvapi.media.jio.com/userservice/apis/v1/loginotp/verify")
            val connection = url.openConnection() as HttpURLConnection
            connection.connectTimeout = 10000; connection.readTimeout = 15000
            connection.requestMethod = "POST"
            connection.setRequestProperty("user-agent", USER_AGENT)
            connection.setRequestProperty("os", OS)
            connection.setRequestProperty("devicetype", DEVICE_TYPE)
            connection.setRequestProperty("appname", APP_NAME)
            connection.setRequestProperty("Content-Type", "application/json")
            connection.doOutput = true

            val body = JSONObject().apply {
                put("number", base64Mobile)
                put("otp", otp)
                put("deviceInfo", JSONObject().apply {
                    put("consumptionDeviceName", "unknown sdk_google_atv_x86")
                    put("info", JSONObject().apply {
                        put("type", "android")
                        put("platform", JSONObject().apply { put("name", "generic_x86") })
                        put("androidId", androidId)
                    })
                })
            }.toString()

            val writer = OutputStreamWriter(connection.outputStream)
            writer.write(body)
            writer.flush()
            writer.close()

            val responseCode = connection.responseCode
            if (responseCode in 200..299) {
                val responseText = readResponseBody(connection, isError = false)
                val json = JSONObject(responseText)
                
                if (json.has("ssoToken")) {
                    val sessionObj = json.optJSONObject("sessionAttributes")?.optJSONObject("user")
                    val authData = AuthData(
                        ssoToken = json.optString("ssoToken", ""),
                        authToken = json.optString("authToken", ""),
                        crmid = sessionObj?.optString("subscriberId", "") ?: "",
                        uniqueId = sessionObj?.optString("unique", "") ?: "",
                        deviceId = json.optString("deviceId", ""),
                        userId = sessionObj?.optString("uid", "") ?: "",
                        refreshToken = json.optString("refreshToken", "")
                    )
                    Result.success(authData)
                } else {
                    Result.failure(Exception(json.optString("message", "Unknown error in OTP verification")))
                }
            } else {
                val errorText = readResponseBody(connection, isError = true)
                Log.e(TAG, "verifyOTP failed: $responseCode - $errorText")
                Result.failure(Exception("Failed to verify OTP: $responseCode"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Exception in verifyOTP", e)
            Result.failure(e)
        }
    }

    suspend fun refreshToken(context: android.content.Context): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val settingsManager = com.fenyx.jtv.data.SettingsManager(context)
            val authData = settingsManager.authDataFlow.first()
                ?: return@withContext Result.failure(Exception("No token"))
            requestNewTokens(authData).map { fresh ->
                // Jio has already rotated the tokens: a cancelled caller must not lose them.
                withContext(NonCancellable) { settingsManager.saveAuthData(fresh) }
                true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Exception in refreshToken", e)
            Result.failure(e)
        }
    }

    /**
     * New tokens for a login kept apart from the app's own (an OTT login), always straight from Jio: refreshed, or
     * rebuilt when its refresh token is gone. The caller saves them, one renewal per login at a time.
     */
    internal suspend fun renewLogin(auth: AuthData, mobile: String): Result<AuthData> = withContext(Dispatchers.IO) {
        val refreshed = requestNewTokens(auth)
        if (refreshed.exceptionOrNull() !is RefreshRejectedException) return@withContext refreshed
        recoverSession(auth, mobile)?.let { Result.success(it) } ?: Result.failure(SessionExpiredException("Sign in again"))
    }

    /** Is this access token about to run out? */
    internal fun needsRenewal(auth: AuthData): Boolean =
        jwtExpirySec(auth.authToken).let { it > 0 && it - JioClock.nowMs() / 1000 < ACCESS_TOKEN_REFRESH_LEAD_SEC }

    /** Asks Jio's refresh service for new tokens. Blocking; saves nothing. */
    private fun requestNewTokens(authData: AuthData): Result<AuthData> {
        try {
            if (authData.ssoToken.isEmpty()) return Result.failure(Exception("No token"))
            if (authData.refreshToken.isEmpty()) {
                // Older logins never stored a refreshToken; the endpoint can't work without it.
                return Result.failure(Exception("No refresh token — sign out and sign in again to enable auto-refresh."))
            }

            val url = URL("https://auth.media.jio.com/tokenservice/apis/v1/refreshtoken?langId=6")
            val connection = url.openConnection() as HttpURLConnection
            connection.connectTimeout = 10000; connection.readTimeout = 15000
            connection.requestMethod = "POST"
            connection.setRequestProperty("ssotoken", authData.ssoToken)
            // The CURRENT access token must ride along as a header, or Jio always answers "refresh token
            // has expired" even with a valid refreshToken (verified against the live API).
            connection.setRequestProperty("accesstoken", authData.authToken)
            connection.setRequestProperty("appName", APP_NAME)
            connection.setRequestProperty("os", OS)
            connection.setRequestProperty("devicetype", DEVICE_TYPE)
            connection.setRequestProperty("deviceId", authData.deviceId)
            connection.setRequestProperty("uniqueId", authData.uniqueId)
            connection.setRequestProperty("versionCode", "422")
            connection.setRequestProperty("user-agent", USER_AGENT)
            connection.setRequestProperty("Content-Type", "application/json")
            connection.doOutput = true

            val body = JSONObject().apply {
                put("appName", APP_NAME)
                put("deviceId", authData.deviceId)
                put("refreshToken", authData.refreshToken)
                put("uniqueId", authData.uniqueId)
            }.toString()
            OutputStreamWriter(connection.outputStream).use { it.write(body); it.flush() }

            if (connection.responseCode in 200..299) {
                val responseText = readResponseBody(connection, isError = false)
                val json = JSONObject(responseText)
                // The refresh service returns a fresh authToken (and sometimes a new ssoToken /
                // refreshToken). Update whichever are present, keeping the rest.
                val newSsoToken = json.optString("ssoToken", "")
                val newAuthToken = json.optString("authToken", "")
                val newRefreshToken = json.optString("refreshToken", "")
                if (newSsoToken.isNotEmpty() || newAuthToken.isNotEmpty()) {
                    Log.d(TAG, "Token refreshed successfully")
                    return Result.success(
                        authData.copy(
                            ssoToken = newSsoToken.ifEmpty { authData.ssoToken },
                            authToken = newAuthToken.ifEmpty { authData.authToken },
                            refreshToken = newRefreshToken.ifEmpty { authData.refreshToken }
                        )
                    )
                }
            }
            val code = connection.responseCode
            val errText = readResponseBody(connection, isError = true)
            Log.e(TAG, "Refresh failed $code: $errText")
            val jioMessage = runCatching { JSONObject(errText).optString("message") }.getOrNull().orEmpty()
            return if (code in 400..499) Result.failure(RefreshRejectedException("Refresh rejected ($code): $jioMessage"))
            else Result.failure(Exception("Refresh failed with code $code"))
        } catch (e: Exception) {
            Log.e(TAG, "Exception in requestNewTokens", e)
            return Result.failure(e)
        }
    }

    /**
     * Refreshes the stored Jio credentials, choosing the right mechanism for the sign-in method:
     *  - **server mode**: re-pull the centrally-refreshed credentials from the proxy server (the app has
     *    no Jio refreshToken in this mode). This is what makes a server-mode TV self-heal instead of
     *    silently failing once the shared token rotates.
     *  - **phone mode**: use Jio's own refreshtoken endpoint ([refreshToken]).
     */
    suspend fun refreshCredentials(
        context: android.content.Context,
        failedAuthToken: String? = null
    ): Result<Boolean> = refreshMutex.withLock {
        val settingsManager = com.fenyx.jtv.data.SettingsManager(context)
        // Someone else refreshed while we waited for the lock: the token that failed is already
        // replaced, so don't spend (and risk) another refresh.
        if (failedAuthToken != null) {
            val current = settingsManager.authDataFlow.first()
            if (current != null && current.authToken != failedAuthToken) return@withLock Result.success(true)
        }
        val mode = settingsManager.setupModeFlow.first()
        return if (mode == "server" || mode == "jtv") {
            val urls = ServerClient.candidateUrls(mode, settingsManager.serverUrlFlow.first())
            val tok = settingsManager.serverTokenFlow.first()
            if (urls.all { it.isBlank() }) return Result.failure(Exception("No server configured"))
            ServerClient.refreshCredentials(urls, tok).fold(
                onSuccess = { auth -> withContext(NonCancellable) { settingsManager.saveAuthData(auth) }; Result.success(true) },
                onFailure = { Result.failure(it) }
            )
        } else {
            val current = settingsManager.authDataFlow.first()
            if (current != null && current.authToken == rejectedAuthToken) {
                return@withLock Result.failure(RefreshRejectedException("Jio already rejected this sign-in"))
            }
            val refreshed = refreshToken(context)
            if (refreshed.exceptionOrNull() is RefreshRejectedException && current != null) {
                // The refresh token is gone. Rebuild the session from the SSO token instead of making
                // the user sign in again; only if that fails too is the session really over.
                val mobile = settingsManager.authMobileFlow.first()
                // NonCancellable: exchangetoken issues a new pair; a cancel here (withContext's return
                // included) would drop it and the old pair is already dead.
                val recovered = withContext(Dispatchers.IO + NonCancellable) {
                    recoverSession(current, mobile)?.also { settingsManager.saveAuthData(it) }
                }
                if (recovered != null) {
                    Log.i(TAG, "Session recovered without a new sign-in")
                    return@withLock Result.success(true)
                }
                rejectedAuthToken = current.authToken
            }
            refreshed
        }
    }

    /**
     * Rebuilds a session whose refresh token Jio rejected, without an OTP: refresh the SSO token (it
     * has no expiry and still refreshes when the refresh token is dead), then trade it for a new access
     * + refresh token pair via `loginotp/exchangetoken` (the call the JioTV apps make after sign-in).
     * Needs the sign-in mobile number, saved since v1.5.7. Returns null when Jio says no.
     */
    private fun recoverSession(auth: AuthData, mobile: String): AuthData? {
        if (mobile.isBlank() || auth.ssoToken.isBlank()) return null
        return try {
            var ssoToken = auth.ssoToken
            (URL("https://tv.media.jio.com/apis/v2.0/loginotp/refresh?langId=6").openConnection() as HttpURLConnection).run {
                connectTimeout = 10000; readTimeout = 10000
                setRequestProperty("devicetype", DEVICE_TYPE)
                setRequestProperty("versionCode", "422")
                setRequestProperty("os", OS)
                setRequestProperty("user-agent", USER_AGENT)
                setRequestProperty("ssoToken", auth.ssoToken)
                setRequestProperty("uniqueid", auth.uniqueId)
                setRequestProperty("deviceid", auth.deviceId)
                if (responseCode in 200..299) {
                    JSONObject(readResponseBody(this)).optString("ssoToken").takeIf { it.isNotEmpty() }?.let { ssoToken = it }
                }
                disconnect()
            }

            val formatted = if (mobile.startsWith("+91")) mobile else "+91$mobile"
            val conn = URL("https://jiotvapi.media.jio.com/userservice/apis/v1/loginotp/exchangetoken").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 10000; conn.readTimeout = 10000
            conn.setRequestProperty("ssotoken", ssoToken)
            conn.setRequestProperty("appname", APP_NAME)
            conn.setRequestProperty("deviceid", auth.deviceId)
            conn.setRequestProperty("devicetype", DEVICE_TYPE)
            conn.setRequestProperty("os", OS)
            conn.setRequestProperty("subscriberid", auth.crmid)
            conn.setRequestProperty("persistentRefreshToken", "true")
            conn.setRequestProperty("versionCode", "422")
            conn.setRequestProperty("user-agent", USER_AGENT)
            conn.setRequestProperty("Content-Type", "application/json")
            conn.doOutput = true
            val body = JSONObject().put("number", Base64.encodeToString(formatted.toByteArray(), Base64.NO_WRAP)).toString()
            OutputStreamWriter(conn.outputStream).use { it.write(body) }
            if (conn.responseCode !in 200..299) {
                Log.w(TAG, "Session recovery rejected: ${conn.responseCode} ${readResponseBody(conn, isError = true).take(120)}")
                conn.disconnect()
                return null
            }
            val json = JSONObject(readResponseBody(conn))
            conn.disconnect()
            val newAuth = json.optString("authToken")
            if (newAuth.isEmpty()) return null
            auth.copy(
                ssoToken = ssoToken,
                authToken = newAuth,
                refreshToken = json.optString("refreshToken").ifEmpty { auth.refreshToken },
                userId = json.optString("userId").ifEmpty { auth.userId },
                crmid = json.optString("subscriberId").ifEmpty { auth.crmid }
            )
        } catch (e: Exception) {
            Log.w(TAG, "Session recovery failed: ${e.message}")
            null
        }
    }

    /**
     * Refreshes the access token BEFORE it expires (it lives 12 h). Refreshing only after Jio has
     * already answered 419 is what left long sessions stuck; this runs before every stream request and
     * from the background alarm, under the same single-refresh lock. Returns the newest credentials.
     */
    suspend fun ensureFreshAccessToken(context: android.content.Context): AuthData? {
        val settingsManager = com.fenyx.jtv.data.SettingsManager(context)
        val auth = settingsManager.authDataFlow.first() ?: return null
        val exp = jwtExpirySec(auth.authToken)
        val nowMs = JioClock.nowMs()
        if (exp > 0 && exp - nowMs / 1000 < ACCESS_TOKEN_REFRESH_LEAD_SEC &&
            nowMs - lastProactiveRefreshMs > PROACTIVE_RETRY_GAP_MS) {
            lastProactiveRefreshMs = nowMs
            Log.d(TAG, "Access token expires soon, refreshing ahead of time")
            refreshCredentials(context, failedAuthToken = auth.authToken)
            return settingsManager.authDataFlow.first() ?: auth
        }
        return auth
    }

    private fun sessionExpiredMessage(mode: String?): String =
        if (mode == "server" || mode == "jtv")
            "The Jio sign-in on your JTV server has expired. Sign in again on the server's web page, then press OK."
        else
            "Your Jio sign-in has expired. Open Settings → Logout and sign in again with OTP."

    private const val CHANNEL_CACHE_FILE = "channels_cache_v3.json" // v3: drops lists cached with every channel in "Other" (#21)
    const val CHANNEL_CACHE_TTL_MS = 24 * 60 * 60 * 1000L // 24 hours

    private fun channelCacheFile(context: android.content.Context): java.io.File {
        val cacheDir = context.getExternalFilesDir(null) ?: context.filesDir
        return java.io.File(cacheDir, CHANNEL_CACHE_FILE)
    }

    /**
     * Reads the persisted channel list regardless of age. Returns null if there is no usable cache.
     * This is a suspend function so Zee channels can be loaded without runBlocking (which can deadlock
     * the IO thread pool on phones/tablets with fewer cores).
     */
    suspend fun readChannelCache(context: android.content.Context): List<Channel>? =
        withContext(Dispatchers.IO) {
        val cacheFile = channelCacheFile(context)
        if (!cacheFile.exists()) return@withContext null
        try {
            val jsonArray = org.json.JSONArray(cacheFile.readText())
            val channels = mutableListOf<Channel>()
            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.getJSONObject(i)
                channels.add(Channel(
                    id = obj.getString("id"),
                    name = obj.getString("name"),
                    logoUrl = obj.getString("logoUrl"),
                    group = obj.getString("group"),
                    streamUrl = obj.optString("streamUrl", ""),
                    isDrm = obj.optBoolean("isDrm", false),
                    channelNumber = obj.optInt("channelNumber", 0),
                    licenseUrl = if (obj.has("licenseUrl")) obj.getString("licenseUrl") else null,
                    language = obj.optString("language", "English"),
                    isCatchup = obj.optBoolean("isCatchup", false),
                    stbNumber = obj.optInt("stbNumber", 0),
                    isPremium = obj.optBoolean("isPremium", false),
                    planType = obj.optString("planType", ""),
                    businessType = obj.optString("businessType", ""),
                    aspectRatio = obj.optString("aspectRatio", "")
                ))
            }
            // Clean up any legacy dummy Zee channels (e.g. "zee_9001" or group "Zee") from previous builds
            channels.removeAll { it.id.startsWith("zee_") || it.group == "Zee" }

            // Third-party channels from the on-disk playlist/token copies only: startup never waits on
            // the network. [refreshThirdPartyChannels] updates them in the background afterwards.
            mergeThirdParty(channels, ZeeRepository.loadZeeChannels(context, network = false) + CustomPlaylist.load(context, network = false))
                .also { ZeeRepository.registerChannelNames(it, context) }
                .ifEmpty { null }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read channel cache", e)
            null
        }
    }

    /**
     * [channels] with each third-party channel replacing the entry of the same number (keeping that
     * entry's Jio catch-up flag) and the rest added, sorted by number.
     */
    private fun mergeThirdParty(channels: List<Channel>, thirdParty: List<Channel>): List<Channel> {
        val byNumber = thirdParty.associateBy { it.channelNumber }
        // Own-playlist and unmapped CNCVerse channels come only from [thirdParty]: ones removed go away.
        val merged = channels.filterNot { CustomPlaylist.isCustom(it.channelNumber) || ZeeRepository.isCncVerseExtra(it.channelNumber) }
            .map { ch -> byNumber[ch.channelNumber]?.copy(isCatchup = ch.isCatchup) ?: ch }.toMutableList()
        val existing = merged.mapTo(HashSet()) { it.channelNumber }
        val existingNames = merged.mapTo(HashSet()) { ZeeRepository.normalizeChannelName(it.name) }
        for (ch in thirdParty) {
            if (ch.channelNumber in existing) continue
            // Unmapped CNCVerse channels only appear on Home if JioTV doesn't already carry the same name
            // (matching names are already handled via latency-based primary/backup switching).
            if (ZeeRepository.isCncVerseExtra(ch.channelNumber)) {
                val nkey = ZeeRepository.normalizeChannelName(ch.name)
                if (nkey.isNotEmpty() && !existingNames.add(nkey)) continue
            }
            merged.add(ch)
            existing.add(ch.channelNumber)
        }
        return merged.sortedBy { it.channelNumber }
    }

    /**
     * Downloads the third-party playlists + live tokens (concurrently) and merges them into [channels].
     * Run in the background after a cached list is shown; the caller re-publishes when the result differs.
     */
    suspend fun refreshThirdPartyChannels(context: android.content.Context, channels: List<Channel>): List<Channel> {
        val merged = mergeThirdParty(channels, ZeeRepository.loadZeeChannels(context, network = true) + CustomPlaylist.load(context, network = true))
        ZeeRepository.registerChannelNames(merged, context)
        return merged
    }

    /** True if a cache exists and is younger than the TTL. */
    fun isChannelCacheFresh(context: android.content.Context): Boolean {
        val cacheFile = channelCacheFile(context)
        return cacheFile.exists() && System.currentTimeMillis() - cacheFile.lastModified() < CHANNEL_CACHE_TTL_MS
    }

    /**
     * Jio's v3.1 list came back empty, or it or the category dictionary failed part-way: an outage,
     * never something to cache as the channel list.
     */
    internal fun useStaleCache(v31Count: Int, complete: Boolean = true): Boolean = v31Count == 0 || !complete

    /**
     * @param forceNetwork when true, skip the fresh-cache shortcut and always fetch from the network
     *        (used for background revalidation after a fast cached load).
     */
    suspend fun getMobileChannelList(
        context: android.content.Context,
        forceNetwork: Boolean = false
    ): Result<List<Channel>> = withContext(Dispatchers.IO) {
        try {
            val cacheFile = channelCacheFile(context)
            if (!forceNetwork && isChannelCacheFresh(context)) {
                readChannelCache(context)?.let { return@withContext Result.success(it) }
            }

            // Fetch dictionary
            var categoryMap = mapOf<String, String>()
            var dictOk = false
            try {
                val dictUrl = URL("https://jiotvapi.cdn.jio.com/apis/v1.3/dictionary/dictionary?langId=6")
                val dictConn = dictUrl.openConnection() as HttpURLConnection
                dictConn.connectTimeout = 10000; dictConn.readTimeout = 15000
                dictConn.requestMethod = "GET"
                dictConn.setRequestProperty("User-Agent", USER_AGENT)
                if (dictConn.responseCode in 200..299) {
                    val map = mutableMapOf<String, String>()
                    val reader = android.util.JsonReader(dictConn.inputStream.bufferedReader())
                    reader.beginObject()
                    while (reader.hasNext()) {
                        val key = reader.nextName()
                        if (key == "channelCategoryMapping") {
                            reader.beginObject()
                            while (reader.hasNext()) {
                                map[reader.nextName()] = reader.nextString()
                            }
                            reader.endObject()
                        } else {
                            reader.skipValue()
                        }
                    }
                    reader.endObject()
                    reader.close()
                    categoryMap = map
                    dictOk = map.isNotEmpty()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to fetch dictionary", e)
            }
            if (!dictOk) categoryMap = ChannelSources.FALLBACK_CATEGORIES

            val finalChannelsMap = mutableMapOf<Int, Channel>()

            /** False when the download or parse failed, possibly after [into] got part of the list. */
            fun parseChannels(urlStr: String, into: MutableMap<Int, Channel>): Boolean {
                try {
                    val conn = URL(urlStr).openConnection() as HttpURLConnection
                    conn.connectTimeout = 10000; conn.readTimeout = 15000
                    conn.requestMethod = "GET"
                    conn.setRequestProperty("User-Agent", USER_AGENT)
                    if (conn.responseCode in 200..299) {
                        val reader = android.util.JsonReader(conn.inputStream.bufferedReader())
                        reader.beginObject()
                        while (reader.hasNext()) {
                            if (reader.nextName() == "result") {
                                reader.beginArray()
                                while (reader.hasNext()) {
                                    reader.beginObject()
                                    var channelId = 0
                                    var channelName = ""
                                    var logoUrl = ""
                                    var catId = ""
                                    var langId = ""
                                    var isDrm = false
                                    var isCatchup = false
                                    var stb = 0
                                    var isPremium = false
                                    var planType = ""
                                    var businessType = ""
                                    var aspectRatio = ""
                                    while (reader.hasNext()) {
                                        when (reader.nextName()) {
                                            "channel_id" -> channelId = try { reader.nextInt() } catch(e: Exception) { reader.nextString().toIntOrNull() ?: 0 }
                                            "channel_name" -> channelName = reader.nextString()
                                            "logoUrl" -> logoUrl = reader.nextString()
                                            "channelCategoryId" -> catId = try { reader.nextString() } catch(e: Exception) { reader.nextInt().toString() }
                                            "channelLanguageId" -> langId = try { reader.nextString() } catch(e: Exception) { reader.nextInt().toString() }
                                            "isDrm" -> isDrm = try { reader.nextBoolean() } catch(e: Exception) { reader.nextString().toBoolean() }
                                            "isCatchupAvailable" -> isCatchup = try { reader.nextBoolean() } catch(e: Exception) { reader.nextString().toBoolean() }
                                            "stbChannelNumber" -> stb = try { reader.nextInt() } catch(e: Exception) { reader.nextString().toIntOrNull() ?: 0 }
                                            "is_premium" -> isPremium = try { reader.nextBoolean() } catch(e: Exception) { reader.nextString().toBoolean() }
                                            "plan_type" -> planType = try { reader.nextString() } catch(e: Exception) { reader.skipValue(); "" }
                                            "business_type" -> businessType = try { reader.nextString() } catch(e: Exception) { reader.skipValue(); "" }
                                            "aspectRatio" -> aspectRatio = try { reader.nextString() } catch(e: Exception) { reader.skipValue(); "" }
                                            else -> reader.skipValue()
                                        }
                                    }
                                    reader.endObject()
                                    if (channelId > 0 && !into.containsKey(channelId)) {
                                        into[channelId] = Channel(
                                            id = channelId.toString(),
                                            name = channelName.ifEmpty { "Unknown" },
                                            logoUrl = "https://jiotvimages.cdn.jio.com/dare_images/images/$logoUrl",
                                            group = categoryMap[catId] ?: "Other",
                                            isDrm = isDrm,
                                            channelNumber = channelId,
                                            streamUrl = "",
                                            language = JIO_LANG_MAP[langId] ?: "Other",
                                            isCatchup = isCatchup,
                                            stbNumber = stb.coerceAtLeast(0),
                                            isPremium = isPremium,
                                            planType = planType,
                                            businessType = businessType,
                                            aspectRatio = aspectRatio
                                        )
                                    }
                                }
                                reader.endArray()
                            } else {
                                reader.skipValue()
                            }
                        }
                        reader.endObject()
                        reader.close()
                        return true
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to fetch channels from $urlStr", e)
                }
                return false
            }

            // Jio's current list is v3.1; v1.4 only contributes the few allow-listed ids that still play
            // (see ChannelSources). Both lists download + parse IN PARALLEL, then merge with v3.1 winning.
            val v14 = mutableMapOf<Int, Channel>()
            val v31 = mutableMapOf<Int, Channel>()
            val zee = mutableListOf<Channel>()
            val custom = mutableListOf<Channel>()
            var v31Ok = false
            var v14Ok = false
            kotlinx.coroutines.coroutineScope {
                launch(Dispatchers.IO) { v31Ok = parseChannels(ChannelSources.V31_URL, v31) }
                launch(Dispatchers.IO) { v14Ok = parseChannels(ChannelSources.V14_URL, v14) }
                launch(Dispatchers.IO) {
                    // A third-party failure must never cancel the Jio list loading next to it.
                    try {
                        zee.addAll(ZeeRepository.loadZeeChannels(context))
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        Log.e(TAG, "Third-party channels failed to load", e)
                    }
                }
                launch(Dispatchers.IO) {
                    try {
                        custom.addAll(CustomPlaylist.load(context, network = true))
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        Log.e(TAG, "Own playlist failed to load", e)
                    }
                }
            }
            finalChannelsMap.putAll(ChannelSources.merge(v31, v14))
            // A third-party stream replaces Jio's entry for live, but the channel still has Jio catch-up.
            zee.forEach { zc -> finalChannelsMap[zc.channelNumber] = zc.copy(isCatchup = finalChannelsMap[zc.channelNumber]?.isCatchup ?: zc.isCatchup) }
            custom.forEach { finalChannelsMap[it.channelNumber] = it } // own numbers: never a Jio channel

            if (useStaleCache(v31.size, complete = dictOk && v31Ok)) {
                // Jio's list failed (the third-party channels alone would still fill the map, and were
                // once cached as a fresh 24 h list). Serve whatever is on disk, even if stale, and leave
                // the cache file untouched so the next start tries Jio again.
                readChannelCache(context)?.let {
                    Log.w(TAG, "Channel fetch incomplete (v3.1=${v31.size} ok=$v31Ok dict=$dictOk); serving stale cache (${it.size} channels)")
                    return@withContext Result.success(it)
                }
                // No cache either: show what did load (third-party / v1.4), but don't save it.
                if (finalChannelsMap.isEmpty()) return@withContext Result.failure(Exception("Failed to fetch channels from endpoints"))
                return@withContext Result.success(finalChannelsMap.values.sortedBy { it.channelNumber })
            }

            val finalChannels = finalChannelsMap.values.sortedBy { it.channelNumber }
            if (!v14Ok) {
                // v1.4 only adds a few allow-listed ids: serve the fresh list, but uncached, so a dead
                // v1.4 feed neither freezes the list on an old cache nor drops those ids for 24 h.
                Log.w(TAG, "v1.4 channel feed failed; serving the list uncached")
                return@withContext Result.success(finalChannels)
            }

            // Save to cache
            try {
                val jsonArray = org.json.JSONArray()
                // Own-playlist channels are added on every load (readChannelCache), never saved here.
                finalChannels.filterNot { CustomPlaylist.isCustom(it.channelNumber) }.forEach { ch ->
                    val obj = JSONObject()
                    obj.put("id", ch.id)
                    obj.put("name", ch.name)
                    obj.put("logoUrl", ch.logoUrl)
                    obj.put("group", ch.group)
                    obj.put("streamUrl", ch.streamUrl)
                    obj.put("isDrm", ch.isDrm)
                    obj.put("channelNumber", ch.channelNumber)
                    obj.put("language", ch.language)
                    obj.put("isCatchup", ch.isCatchup)
                    if (ch.stbNumber > 0) obj.put("stbNumber", ch.stbNumber)
                    if (ch.isPremium) obj.put("isPremium", true)
                    if (ch.planType.isNotEmpty()) obj.put("planType", ch.planType)
                    if (ch.businessType.isNotEmpty()) obj.put("businessType", ch.businessType)
                    if (ch.aspectRatio.isNotEmpty()) obj.put("aspectRatio", ch.aspectRatio)
                    ch.licenseUrl?.let { obj.put("licenseUrl", it) }
                    jsonArray.put(obj)
                }
                cacheFile.writeTextAtomically(jsonArray.toString())
            } catch (e: Exception) {
                Log.e(TAG, "Failed to write cache", e)
            }

            Result.success(finalChannels)
        } catch (e: Exception) {
            Log.e(TAG, "Exception in getMobileChannelList", e)
            Result.failure(e)
        }
    }

    /**
     * Returns the value of the `__hdnea__` query parameter (the Akamai token) from a Jio stream URL,
     * or "" if absent. Jio appends this token last, so everything after `__hdnea__=` is the token.
     */
    fun extractHdneaToken(url: String): String {
        val marker = "__hdnea__="
        val i = url.indexOf(marker)
        return if (i >= 0) url.substring(i + marker.length) else ""
    }

    /** Parses the `exp=` epoch-seconds out of an `__hdnea__` token; 0 if not found. */
    fun extractTokenExpiryEpochSec(token: String): Long {
        val m = Regex("exp=(\\d+)").find(token) ?: return 0
        return m.groupValues[1].toLongOrNull() ?: 0
    }

    /** True when [url]'s `__hdnea__` token has an `exp` that is already past (Jio time). No token = false. */
    fun isStreamTokenExpired(url: String, nowSec: Long = JioClock.nowMs() / 1000): Boolean =
        extractTokenExpiryEpochSec(extractHdneaToken(url)) in 1..nowSec

    private const val STREAM_EXPIRED_MESSAGE =
        "This channel's stream link has expired at its source and no fresh one is available right now. " +
        "Try again in a few minutes or pick another channel."

    /**
     * The form body of a geturl request. Live: `stream_type=Live&channel_id=…`. Catch-up: the same
     * fields, in the same order and encoding, as the companion server (server/src/jio/stream.ts) and
     * the Kodi plugin send: srno, programId (the guide's showId), begin/end as epoch MILLISECONDS
     * (Jio echoes them into the catch-up URL), and the guide's showtime.
     */
    internal fun geturlBody(channelId: String, catchup: CatchupParams?): String {
        val enc = ::encodeUriComponent
        return if (catchup != null) {
            "stream_type=Catchup&channel_id=${enc(channelId)}&srno=${enc(catchup.srno)}" +
                "&programId=${enc(catchup.programId)}&begin=${catchup.beginMs}&end=${catchup.endMs}" +
                "&showtime=${enc(catchup.showtime)}"
        } else {
            "stream_type=Live&channel_id=${enc(channelId)}"
        }
    }

    /** JavaScript's encodeURIComponent (what the server uses), so both send byte-identical bodies. */
    internal fun encodeUriComponent(s: String): String =
        java.net.URLEncoder.encode(s, "UTF-8")
            .replace("+", "%20").replace("%21", "!").replace("%27", "'")
            .replace("%28", "(").replace("%29", ")").replace("%7E", "~")

    suspend fun getStreamUrl(
        context: android.content.Context,
        channelId: String,
        authData: AuthData,
        allowRefreshRetry: Boolean = true,
        catchup: CatchupParams? = null,
        // false = always ask geturl (token refresh loop, prefetch). A cached URL is taken (removed) on
        // use, so a load that fails with it retries against the network.
        useCache: Boolean = true,
        // false = Jio's own stream even for a channel a third-party feed carries (the player's retry
        // after that stream failed: dead SonyLIV links, broken third-party entries).
        thirdParty: Boolean = true,
        // The player's retry after a failure: an own playlist downloads its list again first (#71).
        retrying: Boolean = false,
        // Manual source override from player Options: "auto", "jio", or "cncverse".
        preferredSource: String? = null,
    ): Result<StreamData> = resolveStreamUrl(context, channelId, authData, allowRefreshRetry, catchup, useCache, thirdParty, retrying = retrying, preferredSource = preferredSource)

    /** [getStreamUrl]; [prefetch] = a zap-neighbour prefetch, which never falls back to Jio for a dead outside link. */
    private suspend fun resolveStreamUrl(
        context: android.content.Context,
        channelId: String,
        authData: AuthData,
        allowRefreshRetry: Boolean = true,
        catchup: CatchupParams? = null,
        useCache: Boolean = true,
        thirdParty: Boolean = true,
        prefetch: Boolean = false,
        /** The player is retrying after a failure (own playlists download their list again, #71). */
        retrying: Boolean = false,
        preferredSource: String? = null,
    ): Result<StreamData> = withContext(Dispatchers.IO) {
        try {
            // Own playlist: its own stream, never Jio's geturl (no Jio token or header goes to its host).
            if (CustomPlaylist.isCustom(channelId)) {
                return@withContext CustomPlaylist.streamData(context, channelId, failed = retrying)?.let { Result.success(it) }
                    ?: Result.failure(UserFacingException(com.fenyx.jtv.i18n.UiText.of(com.fenyx.jtv.R.string.custom_playlist_channel_gone), "Channel no longer in your playlist"))
            }
            // Use the newest stored credentials (refreshed ahead of expiry if needed); the caller's copy
            // may be stale if a refresh happened since it read them.
            // Manual server override from player Options ("jio" or "cncverse").
            if (catchup == null && !prefetch && preferredSource == "cncverse") {
                val forced = (if (ZeeRepository.isZeeChannel(channelId)) ZeeRepository.getStreamDataForChannel(context, channelId, forceRefresh = retrying) else null)
                    ?: ZeeRepository.getCncVerseForChannel(context, channelId)
                if (forced != null) {
                    val host = LinkProbe.hostOf(forced.streamUrl)
                    val probe = LinkProbe.probe(forced.streamUrl, forced.headers, OUTSIDE_PROBE_TIMEOUT_MS)
                    if (probe.verdict != Verdict.DEAD) {
                        if (host != null && probe.latencyMs >= 0L) SourceLatency.record(host, probe.latencyMs)
                        return@withContext Result.success(forced.copy(via = "cncverse"))
                    }
                }
            }
            val authData = if (allowRefreshRetry) (ensureFreshAccessToken(context) ?: authData) else authData
            val ownOnly = (preferredSource == "jio") ||
                (!thirdParty && ownStreamUsable(channelId, catchup != null)) ||
                (ownStreamSince[channelId]?.let { System.currentTimeMillis() - it < OWN_STREAM_MEMORY_MS } == true)
            if (catchup == null && useCache && !ownOnly) {
                streamUrlCache.take(channelId, authData.authToken)?.let {
                    Log.d(TAG, "Stream URL for $channelId from prefetch")
                    return@withContext Result.success(it.copy(via = "prefetch/${it.via}"))
                }
            }
            // Set when the outside link is dead: Jio's own stream is used straight away (and remembered
            // like the player's own-stream retry) instead of the player finding out over ~15 s.
            var fellBack = false
            // Skipped on a remembered mark without asking: tried after all if Jio has nothing.
            var skippedLink: StreamData? = null
            // Unreachable (not an HTTP answer): only blamed on the relay once Jio proves we're online.
            var unconfirmed: ProbeOutcome? = null
            var outsideHost: String? = null
            // Catch-up always goes through Jio's geturl: the third-party feed is live only.
            if (catchup == null && !ownOnly && ZeeRepository.isZeeChannel(channelId)) {
                // No forced refresh: getStreamDataForChannel re-fetches the live tokens itself once the
                // token is expired. Forcing it on every zap reloaded all third-party playlists each time.
                val streamData = ZeeRepository.getStreamDataForChannel(
                    context = context,
                    channelId = channelId,
                    forceRefresh = false
                )
                // An expired third-party token falls through to Jio's own geturl: Jio carries many of
                // these channels itself (Zee 24 Taas, issue #15), and the third-party tokens often die.
                // The token loop (useCache = false, not a prefetch) of a playing outside stream keeps its
                // source: switching it to Jio's URL mid-play would hand the player a token for another file.
                if (streamData != null && !isStreamTokenExpired(streamData.streamUrl) && !useCache && !prefetch) {
                    return@withContext Result.success(streamData.copy(via = "third-party"))
                }
                if (streamData != null && !isStreamTokenExpired(streamData.streamUrl)) {
                    ensureDeadLinksLoaded(context)
                    val host = LinkProbe.hostOf(streamData.streamUrl)
                    outsideHost = host
                    if (dead { isDead(channelId, host, System.currentTimeMillis()) }) {
                        Log.i(TAG, "Outside link for $channelId known dead ($host), using Jio's own")
                        if (host != null) maybeRecheckHost(host, streamData)
                        skippedLink = streamData
                        fellBack = true
                    } else {
                        // Ask the link first (one quick round trip; its connection is pooled for the
                        // player): a relay answering 500 used to cost ~15 s of player retries.
                        val outcome = LinkProbe.probe(streamData.streamUrl, streamData.headers, OUTSIDE_PROBE_TIMEOUT_MS)
                        if (outcome.verdict != Verdict.DEAD) {
                            if (host != null && outcome.latencyMs >= 0L) SourceLatency.record(host, outcome.latencyMs)
                            return@withContext Result.success(streamData.copy(via = "third-party"))
                        }
                        if (outcome.networkError) unconfirmed = outcome else markOutsideDead(channelId, host, outcome)
                        fellBack = true
                    }
                    // A prefetch only learns the mark; the real zap asks Jio (keeps prefetches from
                    // counting Jio refusals toward "all channels refused").
                    if (prefetch) return@withContext Result.failure(ChannelUnavailableException("Outside link dead"))
                } else {
                    Log.i(TAG, "Third-party stream for $channelId unusable, trying Jio's own")
                }
            }
            if (!ownStreamUsable(channelId, catchup != null)) {
                // Jio's stream would show another channel: the outside link or nothing (#65).
                val link = skippedLink
                if (link != null && LinkProbe.probe(link.streamUrl, link.headers, OUTSIDE_PROBE_TIMEOUT_MS).verdict != Verdict.DEAD) {
                    clearOutsideDead(channelId, outsideHost)
                    return@withContext Result.success(link.copy(via = "third-party"))
                }
                return@withContext Result.failure(OutsideSourceDownException("Outside source for $channelId is down; Jio's own stream shows another channel"))
            }
            // For any Jio channel also carried by JiotvPlus (CNCVerse): use whichever responds faster
            // when latency already favours CNCVerse, and always fall back to CNCVerse if Jio fails.
            val cncCandidate = if (catchup == null && !ZeeRepository.isZeeChannel(channelId) && !prefetch) {
                ZeeRepository.getCncVerseForChannel(context, channelId)
            } else null
            val cncHost = cncCandidate?.let { LinkProbe.hostOf(it.streamUrl) }
            val cncAlive = cncCandidate != null && cncHost != null && !dead { isDead(channelId, cncHost, System.currentTimeMillis()) }

            if (cncCandidate != null && cncHost != null && cncAlive && SourceLatency.isFaster(cncHost, "jio")) {
                val probe = LinkProbe.probe(cncCandidate.streamUrl, cncCandidate.headers, OUTSIDE_PROBE_TIMEOUT_MS)
                if (probe.verdict == Verdict.ALIVE) {
                    SourceLatency.record(cncHost, probe.latencyMs)
                    return@withContext Result.success(cncCandidate.copy(via = "cncverse"))
                } else if (probe.verdict == Verdict.DEAD && !probe.networkError) {
                    markOutsideDead(channelId, cncHost, probe)
                }
            }

            val jioStartedNs = System.nanoTime()
            val jio = jioStreamUrl(context, channelId, authData, allowRefreshRetry, catchup, thirdParty, ownOnly || fellBack)
            val jioMs = (System.nanoTime() - jioStartedNs) / 1_000_000L
            if (jio.isSuccess) {
                SourceLatency.record("jio", jioMs)
                unconfirmed?.let { markOutsideDead(channelId, outsideHost, it) }
                // Opportunistically sample CNCVerse ping in background so future zaps pick the faster source.
                if (cncCandidate != null && cncHost != null && cncAlive && SourceLatency.get(cncHost) == null) {
                    val sampleUrl = cncCandidate.streamUrl
                    val sampleHeaders = cncCandidate.headers
                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                        val p = LinkProbe.probe(sampleUrl, sampleHeaders, OUTSIDE_PROBE_TIMEOUT_MS)
                        if (p.verdict == Verdict.ALIVE) SourceLatency.record(cncHost, p.latencyMs)
                    }
                }
                return@withContext jio
            }
            // Jio failed: fall back to CNCVerse candidate if available and alive.
            if (cncCandidate != null && cncHost != null && cncAlive) {
                val p = LinkProbe.probe(cncCandidate.streamUrl, cncCandidate.headers, OUTSIDE_PROBE_TIMEOUT_MS)
                if (p.verdict == Verdict.ALIVE) {
                    SourceLatency.record(cncHost, p.latencyMs)
                    return@withContext Result.success(cncCandidate.copy(via = "cncverse"))
                } else if (p.verdict == Verdict.DEAD && !p.networkError) {
                    markOutsideDead(channelId, cncHost, p)
                }
            }
            // Jio has nothing for it either: a link skipped on an old mark may be back, so ask it now.
            val link = skippedLink
            if (link != null && LinkProbe.probe(link.streamUrl, link.headers, OUTSIDE_PROBE_TIMEOUT_MS).verdict != Verdict.DEAD) {
                clearOutsideDead(channelId, outsideHost)
                return@withContext Result.success(link.copy(via = "third-party"))
            }
            jio
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Exception in getStreamUrl", e)
            Result.failure(e)
        }
    }

    /** One immediate geturl retry for a server error (5xx); 4xx answers have their own handling. */
    internal fun retryGeturlNow(responseCode: Int, alreadyRetried: Boolean): Boolean =
        responseCode in 500..599 && !alreadyRetried

    /** Jio's own geturl path of [getStreamUrl]. [ownOnly] = a third-party channel playing Jio's stream. */
    private suspend fun jioStreamUrl(
        context: android.content.Context,
        channelId: String,
        authData: AuthData,
        allowRefreshRetry: Boolean,
        catchup: CatchupParams?,
        thirdParty: Boolean,
        ownOnly: Boolean,
        serverRetried: Boolean = false,
    ): Result<StreamData> {
        try {
            ensureStreamModesLoaded(context)
            val url = URL("https://jiotvapi.media.jio.com/playback/apis/v1.1/geturl")
            val connection = url.openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.connectTimeout = 10000
            connection.readTimeout = 10000
            
            // Construct Sony Headers exactly like the Kodi plugin
            connection.setRequestProperty("Host", HOST)
            connection.setRequestProperty("Appkey", "NzNiMDhlYzQyNjJm")
            connection.setRequestProperty("Devicetype", DEVICE_TYPE)
            connection.setRequestProperty("Os", OS)
            connection.setRequestProperty("Deviceid", authData.deviceId)
            connection.setRequestProperty("Osversion", "13")
            connection.setRequestProperty("Dm", "Google Pixel 5")
            connection.setRequestProperty("Uniqueid", authData.deviceId) // Kodi sets this to deviceId
            connection.setRequestProperty("Usergroup", "tvYR7NSNn7rymo3F")
            connection.setRequestProperty("Languageid", "6")
            connection.setRequestProperty("Userid", authData.userId)
            connection.setRequestProperty("Sid", "892898ba-f9de-4572-b6c2-e717b0ad")
            connection.setRequestProperty("Crmid", authData.crmid)
            connection.setRequestProperty("Isott", "false")
            connection.setRequestProperty("Channel_id", channelId)
            connection.setRequestProperty("Langid", "6")
            connection.setRequestProperty("ssoToken", authData.ssoToken)
            connection.setRequestProperty("Accesstoken", authData.authToken)
            connection.setRequestProperty("Subscriberid", authData.crmid)
            connection.setRequestProperty("analyticsId", authData.deviceId)
            connection.setRequestProperty("Lbcookie", "1")
            connection.setRequestProperty("Versioncode", "422")
            connection.setRequestProperty("user-agent", USER_AGENT)
            connection.setRequestProperty("Connection", "keep-alive")
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            connection.doOutput = true

            val body = geturlBody(channelId, catchup)
            val writer = OutputStreamWriter(connection.outputStream)
            writer.write(body)
            writer.flush()
            writer.close()

            val responseCode = connection.responseCode
            JioClock.learn(connection.date)
            
            val tokenExpired = responseCode == 401 || responseCode == 419
            if (tokenExpired && allowRefreshRetry) {
                // Access token expired: refresh exactly once (allowRefreshRetry = false on the recursive
                // call). In server mode this re-pulls credentials from the proxy; in phone mode it uses
                // Jio's refreshtoken endpoint. A 403 is NOT a token problem (see below), so it never
                // triggers a refresh — every Zee press used to fire one, which wore the token out.
                Log.d(TAG, "Token expired ($responseCode), attempting refresh...")
                val refreshResult = refreshCredentials(context, failedAuthToken = authData.authToken)
                val mode = com.fenyx.jtv.data.SettingsManager(context).setupModeFlow.first()
                if (refreshResult.isSuccess) {
                    val newAuthData = com.fenyx.jtv.data.SettingsManager(context).authDataFlow.first()
                    if (newAuthData != null) {
                        return getStreamUrl(context, channelId, newAuthData, allowRefreshRetry = false, catchup = catchup, thirdParty = thirdParty)
                    }
                } else if (refreshResult.exceptionOrNull() is RefreshRejectedException) {
                    return Result.failure(SessionExpiredException(sessionExpiredMessage(mode)))
                }
            } else if (tokenExpired) {
                val mode = com.fenyx.jtv.data.SettingsManager(context).setupModeFlow.first()
                return Result.failure(SessionExpiredException(sessionExpiredMessage(mode)))
            }

            // 403 from geturl is per channel: Jio refuses this one (e.g. most Zee Entertainment
            // channels since Jio dropped them). No refresh or retry can fix it.
            if (responseCode == 403) {
                val body403 = runCatching { readResponseBody(connection, isError = true) }.getOrDefault("")
                // Sony-backed channels (Sony Yay, Vizha...) key a replay by its srno: Jio answers the
                // showId with "Sony Srno data is not mapped". Retry once with programId = srno.
                if (catchup != null && catchup.programId != catchup.srno &&
                    body403.contains("Srno data is not mapped", ignoreCase = true)) {
                    return getStreamUrl(context, channelId, authData, allowRefreshRetry = false,
                        catchup = catchup.copy(programId = catchup.srno), useCache = false)
                }
                // Not in the user's plan: a plan answer, not a refusal, so it never counts toward "all refused".
                if (isNotInPlanBody(body403)) {
                    if (catchup == null) SettingsManager(context).addNotInPlanChannel(channelId)
                    return Result.failure(ChannelNotInPlanException(
                        com.fenyx.jtv.i18n.UiText.of(com.fenyx.jtv.R.string.error_not_in_plan)))
                }
                if (catchup == null) refusedInARow.add(channelId)
                if (catchup == null && refusedInARow.size >= REFUSED_CHANNELS_LIMIT) {
                    if (allowRefreshRetry) {
                        Log.d(TAG, "geturl 403 on ${refusedInARow.size} channels in a row, refreshing credentials once")
                        if (refreshCredentials(context, failedAuthToken = authData.authToken).isSuccess) {
                            val newAuthData = com.fenyx.jtv.data.SettingsManager(context).authDataFlow.first()
                            if (newAuthData != null) {
                                return getStreamUrl(context, channelId, newAuthData, allowRefreshRetry = false, catchup = null, thirdParty = thirdParty)
                            }
                        }
                    }
                    return Result.failure(AllChannelsRefusedException(
                        "Jio refused ${refusedInARow.size} different channels in a row (HTTP 403)."
                    ))
                }
                return Result.failure(ChannelBlockedException(
                    "Jio isn't providing this channel right now (it refused the stream request). " +
                    "This is on Jio's side, not a login problem. Try another channel."
                ))
            }

            if (responseCode in 200..299) {
                refusedInARow.clear()
                val responseText = readResponseBody(connection, isError = false)
                val json = JSONObject(responseText)

                val hlsUrl = json.optString("result", "")
                val mpdObj = json.optJSONObject("mpd")
                val mpdUrl = mpdObj?.optString("result", "").orEmpty()
                val mpdKey = mpdObj?.optString("key", "").orEmpty()

                // Prefer the Widevine DASH (best quality). But for some channels Jio returns a DASH URL
                // whose CDN path 404s while the plain HLS still plays, so on first live play check the
                // DASH manifest and fall back to HLS if it's dead. Catch-up keeps the old behaviour.
                val probeHeaders = { u: String ->
                    buildMap {
                        put("User-Agent", "plaYtv/7.1.8 (Linux;Android 8.1.0) ExoPlayerLib/2.11.7")
                        if (u.contains("__hdnea__")) put("Cookie", "__hdnea__" + u.split("__hdnea__")[1])
                    }
                }
                val hlsUsable = hlsUrl.startsWith("http")
                var useMpd = mpdUrl.isNotEmpty()
                // Catch-up: clear VOD HLS first, but verify it is alive; if dead/404 (e.g. Sony YAY / Sony channels),
                // fall back to Widevine DASH (MPD) so replay succeeds!
                if (catchup != null && hlsUsable && !hlsUrl.contains("paywall", ignoreCase = true)) {
                    // Only a definite "dead" counts: a slow or failed check still tries the clear HLS.
                    val hlsAlive = probeJio(hlsUrl, probeHeaders(hlsUrl)) != Verdict.DEAD
                    useMpd = !hlsAlive && mpdUrl.isNotEmpty()
                }
                // Jio swaps YRF Music into Zee channels' DASH (same bytes as YRF's own stream) while their
                // HLS still carries the channel (#30, #35, #36): live Zee channels use HLS while it answers.
                // Since late December 2026 most of those HLS streams answer 502 and the DASH shows the right
                // channel (#92). Asked on every zap, never remembered, so HLS is back as soon as Jio's is.
                val zee = catchup == null && hlsUsable && channelId in ZEE_NETWORK_IDS
                val zeeDash = zee && zeeUsesDash(mpdUrl.isNotEmpty(), probeJio(hlsUrl, probeHeaders(hlsUrl)))
                if (zee) useMpd = zeeDash
                var probed = false
                if (catchup == null && useMpd && !zeeDash) {
                    val mode = learnedMode(channelId)
                    if (mode == "hls" && hlsUsable) {
                        useMpd = false
                    } else if (mode == null) {
                        // Check DASH and HLS at the SAME time: the first open of a channel waits for one
                        // round trip instead of two. Once HLS answers OK, DASH gets [DASH_GRACE_MS] more,
                        // not the full timeout (a hanging DASH made 9X channels slow every time).
                        probed = true
                        val (mpdV, hlsV) = kotlinx.coroutines.coroutineScope {
                            val m = async(Dispatchers.IO) { probeJio(mpdUrl, probeHeaders(mpdUrl)) }
                            val h = async(Dispatchers.IO) { if (hlsUsable) probeJio(hlsUrl, probeHeaders(hlsUrl)) else null }
                            // DASH answered OK first: that settles it, HLS isn't waited for.
                            val mpdFirst = kotlinx.coroutines.selects.select<Verdict?> { m.onAwait { it }; h.onAwait { null } }
                            if (mpdFirst == Verdict.ALIVE) { h.cancel(); return@coroutineScope Verdict.ALIVE to null }
                            val hv = h.await()
                            val mv = if (hv == Verdict.ALIVE) {
                                kotlinx.coroutines.withTimeoutOrNull(DASH_GRACE_MS) { m.await() }
                                    ?: Verdict.UNKNOWN.also { m.cancel() }
                            } else m.await()
                            mv to hv
                        }
                        val choice = chooseLiveMode(mpdV, hlsV)
                        if (choice == null) {
                            forgetStreamMode(channelId)
                            return Result.failure(ChannelUnavailableException(
                                "This channel is offline on Jio's servers right now (its stream isn't there). " +
                                "It's a Jio-side problem, not your login. Try again later or pick another channel."
                            ))
                        }
                        if (!choice.useMpd) Log.i(TAG, "DASH is $mpdV for $channelId, using HLS (${choice.remember})")
                        useMpd = choice.useMpd
                        rememberMode(context, channelId, if (useMpd) "mpd" else "hls", choice.remember)
                    }
                } else if (catchup == null && !zeeDash && hlsUsable && learnedMode(channelId) == null) {
                    probed = true
                    val choice = chooseLiveMode(null, probeJio(hlsUrl, probeHeaders(hlsUrl)))
                    if (choice == null) {
                        forgetStreamMode(channelId)
                        return Result.failure(ChannelUnavailableException(
                            "This channel is offline on Jio's servers right now (its stream isn't there). " +
                            "It's a Jio-side problem, not your login. Try again later or pick another channel."
                        ))
                    }
                    rememberMode(context, channelId, "hls", choice.remember)
                }

                val isMpd = useMpd
                val streamUrl = if (isMpd) mpdUrl else hlsUrl
                if (isStreamTokenExpired(streamUrl)) {
                    return Result.failure(ChannelUnavailableException(STREAM_EXPIRED_MESSAGE))
                }
                val licenseUrl = if (isMpd) mpdKey else ""

                // Extract cookie from response or headers
                var cookieStr = ""
                if (streamUrl.contains("__hdnea__")) {
                    cookieStr = "__hdnea__" + streamUrl.split("__hdnea__")[1]
                }
                
                // Build Widevine license headers
                val licenseHeaders = mutableMapOf<String, String>()
                licenseHeaders["User-Agent"] = "PlayTV/1.0"
                licenseHeaders["appName"] = APP_NAME
                licenseHeaders["x-platform"] = OS
                licenseHeaders["os"] = OS
                licenseHeaders["devicetype"] = DEVICE_TYPE
                licenseHeaders["osVersion"] = "13"
                licenseHeaders["srno"] = UUID.randomUUID().toString()
                licenseHeaders["channelid"] = channelId
                licenseHeaders["usergroup"] = "tvYR7NSNn7rymo3F"
                licenseHeaders["versionCode"] = "422"
                licenseHeaders["Accept-Encoding"] = "gzip, deflate"
                licenseHeaders["Content-Type"] = "application/octet-stream"
                licenseHeaders["Accept"] = "*/*"
                licenseHeaders["ssoToken"] = authData.ssoToken
                licenseHeaders["Accesstoken"] = authData.authToken
                licenseHeaders["userId"] = authData.userId
                licenseHeaders["uniqueId"] = authData.uniqueId
                licenseHeaders["crmid"] = authData.crmid
                licenseHeaders["deviceid"] = authData.deviceId
                
                if (cookieStr.isNotEmpty()) {
                    licenseHeaders["Cookie"] = cookieStr
                }

                // Build stream headers
                val streamHeaders = mutableMapOf<String, String>()
                streamHeaders["User-Agent"] = "plaYtv/7.1.8 (Linux;Android 8.1.0) ExoPlayerLib/2.11.7"
                streamHeaders["ssoToken"] = authData.ssoToken
                streamHeaders["userId"] = authData.userId
                streamHeaders["uniqueId"] = authData.uniqueId
                streamHeaders["crmid"] = authData.crmid
                streamHeaders["deviceid"] = authData.deviceId
                streamHeaders["devicetype"] = DEVICE_TYPE
                streamHeaders["os"] = "B2G"
                streamHeaders["osversion"] = "2.5"
                streamHeaders["versioncode"] = "353"
                if (cookieStr.isNotEmpty()) {
                    streamHeaders["Cookie"] = cookieStr
                }

                if (ownOnly && catchup == null && ZeeRepository.isZeeChannel(channelId)) ownStreamSince[channelId] = System.currentTimeMillis()
                return Result.success(StreamData(
                    streamUrl = streamUrl,
                    licenseUrl = licenseUrl,
                    isMpd = isMpd,
                    headers = streamHeaders,
                    licenseHeaders = licenseHeaders,
                    via = (if (ownOnly) "jio-own" else "jio") + (if (isMpd) "-dash" else "-hls") + (if (probed) "+probe" else ""),
                ))
            } else if (retryGeturlNow(responseCode, serverRetried)) {
                // A one-off 5xx from Jio's playback service (e.g. a Varnish "backend read error"):
                // ask again once at once instead of failing the zap into the player's slower retry.
                Log.w(TAG, "getStreamUrl $responseCode, retrying once")
                connection.disconnect()
                kotlinx.coroutines.delay(300)
                return jioStreamUrl(context, channelId, authData, allowRefreshRetry, catchup, thirdParty, ownOnly, serverRetried = true)
            } else {
                Log.e(TAG, "getStreamUrl failed: $responseCode")
                return Result.failure(Exception("Failed to get stream URL: $responseCode"))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Exception in getStreamUrl", e)
            return Result.failure(e)
        }
    }
}
