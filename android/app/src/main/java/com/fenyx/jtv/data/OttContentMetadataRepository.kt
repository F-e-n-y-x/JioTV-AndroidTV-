package com.fenyx.jtv.data

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.coroutines.resume

/**
 * Fetches and caches individual OTT content metadata from JioTV's public metadata endpoint.
 * Intentionally sends NO Jio auth credentials, cookies, device IDs, or usergroup headers.
 * Trailer URLs and deep links are never persisted to disk.
 */
object OttContentMetadataRepository {

    const val METADATA_BASE_URL = "https://api-jiotv.media.jio.com/metadata/apis/v1/"
    const val DEFAULT_TTL_MS = 6L * 60L * 60L * 1000L
    const val MAX_DISK_FILES = 100
    const val DEFAULT_TIMEOUT_MS = 8_000L
    const val TRAILER_AUTOPLAY_DELAY_MS = 3_000L

    /** Pure eligibility gate for inline hero/preview trailer playback. */
    fun shouldAutoplayTrailer(
        hasTrailerUrl: Boolean,
        isHeroVisible: Boolean,
        isLifecycleStarted: Boolean,
        isLaunchingPlayback: Boolean,
        hasEnded: Boolean,
        hasFailed: Boolean,
    ): Boolean = hasTrailerUrl && isHeroVisible && isLifecycleStarted &&
        !isLaunchingPlayback && !hasEnded && !hasFailed

    /** Pure gate deciding whether a trailer start should wait the 3s delay. */
    fun shouldDelayTrailerStart(
        isManualReplay: Boolean,
        resumingInterrupted: Boolean,
    ): Boolean = !isManualReplay || resumingInterrupted

    /**
     * Pure gate deciding whether a trailer playback attempt should proceed.
     * Prevents repeated autoplay after scrolling offscreen while allowing explicit replay.
     */
    fun shouldStartTrailerPlayback(
        isKeepAliveEligible: Boolean,
        hasTrailerUrl: Boolean,
        alreadyPlayingThisToken: Boolean,
        isManualReplay: Boolean,
        hasAutoplayed: Boolean,
    ): Boolean {
        if (!isKeepAliveEligible || !hasTrailerUrl) return false
        if (alreadyPlayingThisToken) return false
        return isManualReplay || !hasAutoplayed
    }

    /** Computes whether at least [minVisibleFraction] of the preview vertical bounds sit inside the viewport. */
    fun isPreviewVisibleInViewport(
        previewTop: Float,
        previewBottom: Float,
        viewportTop: Float,
        viewportBottom: Float,
        minVisibleFraction: Float = 0.25f,
    ): Boolean {
        if (!previewTop.isFinite() || !previewBottom.isFinite() || !viewportTop.isFinite() || !viewportBottom.isFinite()) {
            return false
        }
        val height = previewBottom - previewTop
        if (height <= 0f || viewportBottom <= viewportTop) return false
        val overlap = (minOf(previewBottom, viewportBottom) - maxOf(previewTop, viewportTop)).coerceAtLeast(0f)
        return (overlap / height) >= minVisibleFraction
    }

    /** Compact dedicated-preview details layout breakpoint (phones + narrow tablet panes). */
    fun isCompactDetailsLayout(isTv: Boolean, widthDp: Float): Boolean = !isTv && widthDp < 600f

    /** Pure visibility gate for the primary-language info note below metadata.language. */
    fun shouldShowPrimaryAudioNote(
        verifiedLanguageCount: Int,
        primaryMetaLanguage: String?,
    ): Boolean = verifiedLanguageCount == 0 && !primaryMetaLanguage.isNullOrBlank()

    private val REQUEST_HEADERS = mapOf(
        "Accept" to "application/json",
        "devicetype" to "web",
        "os" to "web",
        "versioncode" to "296",
    )

    internal interface MetadataTransport {
        suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse
    }

    private data class CacheEntry(
        val accountKey: String,
        val savedAtMs: Long,
        val value: OttContentMetadata,
    )

    private val executor = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "ott-metadata-http").apply { isDaemon = true }
    }

    private val defaultTransport = object : MetadataTransport {
        override suspend fun get(url: String, headers: Map<String, String>): OttRepository.HttpResponse =
            suspendCancellableCoroutine { cont ->
                val activeConn = java.util.concurrent.atomic.AtomicReference<HttpURLConnection?>(null)
                val future = executor.submit {
                    var conn: HttpURLConnection? = null
                    try {
                        conn = (URL(url).openConnection() as HttpURLConnection).apply {
                            requestMethod = "GET"
                            connectTimeout = 6_000
                            readTimeout = 8_000
                            instanceFollowRedirects = false
                            headers.forEach { (k, v) -> setRequestProperty(k, v) }
                        }
                        activeConn.set(conn)
                        if (!cont.isActive) return@submit
                        val code = conn.responseCode
                        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                        val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
                        if (cont.isActive) cont.resume(OttRepository.HttpResponse(code, body))
                    } catch (t: Throwable) {
                        if (cont.isActive) cont.resumeWith(Result.failure(t))
                    } finally {
                        runCatching { conn?.disconnect() }
                    }
                }
                cont.invokeOnCancellation {
                    future.cancel(true)
                    runCatching { activeConn.get()?.disconnect() }
                }
            }
    }

    private val lock = Any()
    private val memoryCache = LinkedHashMap<String, CacheEntry>(32, 0.75f, true)
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<OttResult<OttContentMetadata>>>()
    @Volatile
    private var accountGeneration: Long = 0L
    private var currentAccountKey: String = "anon"

    fun setAccountScope(rawAccountKey: String?) {
        val next = rawAccountKey?.takeIf { it.isNotBlank() }?.let(::sha256Short) ?: "anon"
        synchronized(lock) {
            if (next != currentAccountKey) {
                currentAccountKey = next
                accountGeneration++
                memoryCache.clear()
                inFlight.clear()
            }
        }
    }

    fun clearAccountCache(context: Context? = null) {
        val key = synchronized(lock) {
            accountGeneration++
            memoryCache.clear()
            inFlight.clear()
            currentAccountKey
        }
        context?.let {
            val dir = accountCacheDir(File(it.applicationContext.cacheDir, "ott_metadata"), key)
            runCatching { dir?.deleteRecursively() }
        }
    }

    internal fun resetForTest() {
        synchronized(lock) {
            accountGeneration++
            memoryCache.clear()
            inFlight.clear()
            currentAccountKey = "anon"
        }
    }

    suspend fun fetchMetadata(
        context: Context,
        contentId: String,
        providerId: String? = null,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        forceRefresh: Boolean = false,
    ): OttResult<OttContentMetadata> {
        val cacheDir = File(context.applicationContext.cacheDir, "ott_metadata")
        return fetchMetadata(
            contentId = contentId,
            providerId = providerId,
            transport = defaultTransport,
            cacheDir = cacheDir,
            timeoutMs = timeoutMs,
            forceRefresh = forceRefresh,
        )
    }

    internal suspend fun fetchMetadata(
        contentId: String,
        providerId: String? = null,
        transport: MetadataTransport,
        cacheDir: File? = null,
        nowMs: Long = JioClock.nowMs(),
        ttlMs: Long = DEFAULT_TTL_MS,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        forceRefresh: Boolean = false,
    ): OttResult<OttContentMetadata> {
        val cleanId = contentId.trim()
        if (cleanId.isEmpty()) return OttResult.Failure(OttError.InvalidResponse("Empty contentId"))
        val cleanProvider = providerId?.trim().orEmpty()
        val (accKey, gen) = synchronized(lock) { currentAccountKey to accountGeneration }
        val cacheKey = "${cleanProvider.uppercase(Locale.ROOT)}:$cleanId"

        var staleFallback: OttContentMetadata? = null
        if (!forceRefresh) {
            synchronized(lock) {
                val mem = memoryCache[cacheKey]
                if (mem != null && mem.accountKey == accKey) {
                    if (nowMs - mem.savedAtMs < ttlMs) {
                        return OttResult.Success(mem.value, fromCache = true)
                    }
                    staleFallback = mem.value
                }
            }
            if (staleFallback == null && cacheDir != null) {
                withContext(Dispatchers.IO) { readDiskCache(cacheDir, accKey, cacheKey) }?.let { disk ->
                    if (nowMs - disk.savedAtMs < ttlMs) {
                        synchronized(lock) {
                            if (gen == accountGeneration) putMemoryLocked(cacheKey, disk)
                        }
                        return OttResult.Success(disk.value, fromCache = true)
                    }
                    staleFallback = disk.value
                }
            }
        }

        val timed = withTimeoutOrNull(timeoutMs) {
            deduplicate("$gen:$cacheKey") {
                val url = METADATA_BASE_URL + URLEncoder.encode(cleanId, "UTF-8")
                val http = try {
                    transport.get(url, REQUEST_HEADERS)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    return@deduplicate OttResult.Failure(OttError.NetworkFailure(t.message ?: "Metadata fetch failed"))
                }
                if (http.code !in 200..299) {
                    return@deduplicate if (http.code == 404) {
                        OttResult.Failure(OttError.ContentUnavailable("Metadata unavailable", http.code))
                    } else {
                        OttResult.Failure(OttError.UpstreamUnavailable(http.code, "Metadata HTTP ${http.code}"))
                    }
                }
                val parsed = parseContentMetadata(http.body, cleanId, cleanProvider.ifEmpty { null })
                    ?: return@deduplicate OttResult.Failure(OttError.InvalidResponse("Invalid or mismatched metadata"))

                val entry = CacheEntry(accKey, nowMs, parsed)
                synchronized(lock) {
                    if (gen != accountGeneration) {
                        return@deduplicate OttResult.Failure(OttError.AuthExpired("Account changed"))
                    }
                    putMemoryLocked(cacheKey, entry)
                }
                if (cacheDir != null) {
                    withContext(Dispatchers.IO) { writeDiskCache(cacheDir, accKey, cacheKey, entry) }
                }
                OttResult.Success(parsed)
            }
        }

        val result = timed ?: OttResult.Failure(OttError.NetworkFailure("Metadata request timed out"))
        return if (result is OttResult.Failure && staleFallback != null) {
            OttResult.Success(staleFallback, fromCache = true, isStaleFallback = true)
        } else {
            result
        }
    }

    private suspend fun deduplicate(
        key: String,
        block: suspend () -> OttResult<OttContentMetadata>,
    ): OttResult<OttContentMetadata> {
        while (true) {
            val created = CompletableDeferred<OttResult<OttContentMetadata>>()
            val existing = inFlight.putIfAbsent(key, created)
            if (existing != null) {
                try {
                    return existing.await()
                } catch (ce: CancellationException) {
                    if (!currentCoroutineContext().isActive) throw ce
                }
                continue
            }
            try {
                val res = block()
                created.complete(res)
                return res
            } catch (t: Throwable) {
                inFlight.remove(key, created)
                created.completeExceptionally(t)
                throw t
            } finally {
                inFlight.remove(key, created)
            }
        }
    }

    internal fun parseContentMetadata(
        rawJson: String,
        expectedContentId: String,
        expectedProviderId: String? = null,
    ): OttContentMetadata? {
        val root = OttRepository.parseJsonObject(rawJson) ?: return null
        val returnedId = (root["contentId"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (!returnedId.equals(expectedContentId.trim(), ignoreCase = true)) return null

        val returnedProvider = (root["providerId"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        if (expectedProviderId != null && returnedProvider != null &&
            !returnedProvider.equals(expectedProviderId.trim(), ignoreCase = true)
        ) {
            // Provider mismatch: refuse cross-provider metadata contamination.
            return null
        }

        val rawDuration = (root["totalDuration"] as? Number)?.toLong()
            ?: (root["totalDuration"] as? String)?.trim()?.toLongOrNull()
        val durationText = normalizeMetadataDuration(rawDuration)

        val primaryLang = (root["language"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { OttRepository.normalizeOttLanguage(it)?.second ?: it }

        val genres = cleanStringList(root["genres"])
        val directors = cleanStringList(root["directors"])
        val cast = cleanStringList(root["starcast"])

        val trailerObj = root["trailer"] as? Map<*, *>
        val urlsObj = trailerObj?.get("urls") as? Map<*, *>
        val trailers = if (urlsObj != null) {
            val phone = extractSafeTrailerUrl(urlsObj["PHONE"])
            val tab = extractSafeTrailerUrl(urlsObj["TAB"])
            val tv = extractSafeTrailerUrl(urlsObj["TV"])
            if (phone != null || tab != null || tv != null) OttTrailerUrls(phone, tab, tv) else null
        } else null

        val businessType = ((root["bussinessType"] as? String) ?: (root["businessType"] as? String))
            ?.trim()?.takeIf { it.isNotEmpty() }

        return OttContentMetadata(
            contentId = returnedId,
            providerId = returnedProvider ?: expectedProviderId,
            name = (root["name"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
            contentType = (root["contentType"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
            bannerUrl = OttRepository.normalizeImageUrl(root["banner"] as? String),
            imageUrl = OttRepository.normalizeImageUrl(root["image"] as? String),
            playbackType = (root["playbackType"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
            businessType = businessType,
            isPremium = root["isPremium"] as? Boolean,
            year = (root["year"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
            showdate = (root["showdate"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
            description = (root["description"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
            maturityRating = (root["maturityRating"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
            provider = (root["provider"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
            vendor = (root["vendor"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
            primaryLanguage = primaryLang,
            genres = genres,
            directors = directors,
            cast = cast,
            rawTotalDuration = rawDuration,
            durationText = durationText,
            subtitle = (root["subtitle"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
            isLiveEvent = root["isLiveEvent"] as? Boolean ?: false,
            trailerUrls = trailers,
        )
    }

    /**
     * Normalizes metadata totalDuration only when the value unambiguously looks like seconds (>= 600s = 10m).
     * Small ambiguous values (e.g. 99 for Jeet Ki Zid) and 0 (Hoichoi) return null instead of guessing units.
     */
    internal fun normalizeMetadataDuration(rawDuration: Long?): String? {
        if (rawDuration == null || rawDuration < 600L || rawDuration > 86_400L) return null
        val totalMin = rawDuration / 60L
        val h = totalMin / 60L
        val m = totalMin % 60L
        return when {
            h > 0L && m > 0L -> "${h}h ${m}m"
            h > 0L -> "${h}h"
            else -> "${m}m"
        }
    }

    private fun extractSafeTrailerUrl(node: Any?): String? {
        val m = node as? Map<*, *> ?: return null
        val raw = (m["auto"] as? String)?.trim() ?: return null
        if (!raw.startsWith("https://", ignoreCase = true)) return null
        val host = runCatching { URL(raw).host }.getOrNull() ?: return null
        if (host.isBlank()) return null
        return raw
    }

    private fun cleanStringList(node: Any?): List<String> =
        (node as? List<*>)
            ?.mapNotNull { (it as? String)?.trim()?.takeIf(String::isNotEmpty) }
            ?.distinct()
            ?: emptyList()

    private fun putMemoryLocked(key: String, entry: CacheEntry) {
        memoryCache[key] = entry
        while (memoryCache.size > MAX_DISK_FILES) {
            val oldest = memoryCache.entries.firstOrNull()?.key ?: break
            memoryCache.remove(oldest)
        }
    }

    private fun accountCacheDir(root: File, accountKey: String): File = File(root, accountKey)

    private fun cacheFile(root: File, accountKey: String, cacheKey: String): File =
        File(accountCacheDir(root, accountKey), "meta_${sha256Short(cacheKey)}.tsv")

    private fun writeDiskCache(root: File, accountKey: String, cacheKey: String, entry: CacheEntry) {
        runCatching {
            val dir = accountCacheDir(root, accountKey)
            if (!dir.exists()) dir.mkdirs()
            val target = cacheFile(root, accountKey, cacheKey)
            val tmp = File(dir, "${target.name}.tmp")
            val m = entry.value
            // Safe display metadata ONLY — never persist trailerUrls, deepLinkUrl, credentials, or raw JSON.
            val line = listOf(
                entry.savedAtMs.toString(),
                esc(m.contentId),
                esc(m.providerId),
                esc(m.name),
                esc(m.contentType),
                esc(m.bannerUrl),
                esc(m.imageUrl),
                esc(m.playbackType),
                esc(m.businessType),
                esc(m.year),
                esc(m.description),
                esc(m.maturityRating),
                esc(m.provider),
                esc(m.vendor),
                esc(m.primaryLanguage),
                esc(m.genres.joinToString("\u001F")),
                esc(m.directors.joinToString("\u001F")),
                esc(m.cast.joinToString("\u001F")),
                m.rawTotalDuration?.toString().orEmpty(),
                esc(m.durationText),
                if (m.isLiveEvent) "1" else "0",
                if (m.hasTrailerHint) "1" else "0",
            ).joinToString("\t")
            tmp.writeText(line, Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
                tmp.delete()
            }
            val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".tsv") }.orEmpty()
                .sortedBy { it.lastModified() }
            if (files.size > MAX_DISK_FILES) {
                files.take(files.size - MAX_DISK_FILES).forEach { runCatching { it.delete() } }
            }
        }
    }

    private fun readDiskCache(root: File, accountKey: String, cacheKey: String): CacheEntry? {
        val f = cacheFile(root, accountKey, cacheKey)
        if (!f.exists()) return null
        return runCatching {
            val p = f.readText(Charsets.UTF_8).split('\t')
            if (p.size < 21) return null
            val savedAt = p[0].toLongOrNull() ?: return null
            val contentId = unesc(p[1]) ?: return null
            CacheEntry(
                accountKey = accountKey,
                savedAtMs = savedAt,
                value = OttContentMetadata(
                    contentId = contentId,
                    providerId = unesc(p[2]),
                    name = unesc(p[3]),
                    contentType = unesc(p[4]),
                    bannerUrl = unesc(p[5]),
                    imageUrl = unesc(p[6]),
                    playbackType = unesc(p[7]),
                    businessType = unesc(p[8]),
                    year = unesc(p[9]),
                    description = unesc(p[10]),
                    maturityRating = unesc(p[11]),
                    provider = unesc(p[12]),
                    vendor = unesc(p[13]),
                    primaryLanguage = unesc(p[14]),
                    genres = unesc(p[15])?.split('\u001F')?.filter { it.isNotBlank() } ?: emptyList(),
                    directors = unesc(p[16])?.split('\u001F')?.filter { it.isNotBlank() } ?: emptyList(),
                    cast = unesc(p[17])?.split('\u001F')?.filter { it.isNotBlank() } ?: emptyList(),
                    rawTotalDuration = p[18].toLongOrNull(),
                    durationText = unesc(p[19]),
                    isLiveEvent = p[20] == "1",
                    trailerUrls = null, // Memory-only: never persisted to disk.
                    hasTrailerHint = p.getOrNull(21) == "1",
                ),
            )
        }.getOrNull()
    }

    private fun esc(s: String?): String =
        if (s == null) "\\N" else s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r")

    private fun unesc(s: String): String? {
        if (s == "\\N") return null
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (ch == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    '\\' -> sb.append('\\')
                    't' -> sb.append('\t')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    else -> sb.append(s[i + 1])
                }
                i += 2
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }

    private fun sha256Short(raw: String): String =
        MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            .take(12).joinToString("") { "%02x".format(it) }
}

/** Minimal platform-agnostic handle for single-owner inline trailer playback lifecycle. */
internal interface TrailerPlayerHandle {
    fun setMuted(muted: Boolean)
    fun currentPositionMs(): Long = 0L
    fun silence()
    fun stop()
    fun release()
}

/**
 * Owns at most one inline trailer player instance and keeps UI state strictly bound
 * to the actual player lifecycle (silence -> stop -> release before clearing active state).
 */
internal class OttTrailerController(
    private val createPlayer: (
        url: String,
        onFirstFrame: () -> Unit,
        onEnded: () -> Unit,
        onError: () -> Unit,
    ) -> TrailerPlayerHandle,
    private val onStateChanged: (TrailerPlaybackState) -> Unit = {},
) {
    enum class TrailerUiState { IDLE, LOADING, PLAYING, COMPLETED, ERROR }

    data class TrailerPlaybackState(
        val active: Boolean = false,
        val firstFrame: Boolean = false,
        val muted: Boolean = true,
        val ended: Boolean = false,
        val failed: Boolean = false,
        val hasAutoplayed: Boolean = false,
        val interrupted: Boolean = false,
        val savedPositionMs: Long = 0L,
    ) {
        val uiState: TrailerUiState
            get() = when {
                ended -> TrailerUiState.COMPLETED
                failed -> TrailerUiState.ERROR
                active && firstFrame -> TrailerUiState.PLAYING
                active -> TrailerUiState.LOADING
                else -> TrailerUiState.IDLE
            }
        val controlsVisible: Boolean get() = uiState == TrailerUiState.PLAYING
        val showTrailerButton: Boolean get() =
            uiState == TrailerUiState.IDLE || uiState == TrailerUiState.LOADING || uiState == TrailerUiState.ERROR
    }

    private var currentTitleKey: String? = null
    private var currentPlayer: TrailerPlayerHandle? = null
    private var lastStartedToken: Int = -1
    private var manualTokenSeq: Int = 0
    private var pendingStartPositionMs: Long = 0L
    var state: TrailerPlaybackState = TrailerPlaybackState()
        private set

    /** Consumed once by createPlayer to seek before prepare() when resuming an interrupted TV trailer. */
    fun consumePendingStartPositionMs(): Long = pendingStartPositionMs.also { pendingStartPositionMs = 0L }

    /**
     * Synchronously gates manual Watch Trailer clicks: rejects duplicates while loading/playing
     * and rejects activation after natural completion during the same details visit.
     */
    fun beginManualStart(): Int? {
        if (state.ended || currentPlayer != null || state.active) return null
        prepareReplay()
        return ++manualTokenSeq
    }

    private fun update(newState: TrailerPlaybackState) {
        state = newState
        onStateChanged(newState)
    }

    fun resetForTitle(titleKey: String) {
        if (currentTitleKey == titleKey) return
        releasePlayerInternal()
        currentTitleKey = titleKey
        lastStartedToken = -1
        manualTokenSeq = 0
        pendingStartPositionMs = 0L
        update(TrailerPlaybackState())
    }

    fun prepareReplay() {
        pendingStartPositionMs = 0L
        update(state.copy(ended = false, failed = false, interrupted = false, savedPositionMs = 0L))
    }

    fun setMuted(muted: Boolean) {
        currentPlayer?.setMuted(muted)
        update(state.copy(muted = muted))
    }

    fun start(
        url: String,
        isManualReplay: Boolean,
        replayToken: Int,
        allowResumeInterrupted: Boolean = false,
    ): Boolean {
        val resumingInterrupted = allowResumeInterrupted && state.interrupted && !state.ended && !state.failed
        if (currentPlayer != null || state.active) return false
        if (!isManualReplay && (state.ended || state.failed)) return false
        if (!resumingInterrupted) {
            // Each replay token may start at most once (prevents duplicates AND scroll-back replay).
            if (lastStartedToken == replayToken) return false
            if (!isManualReplay && state.hasAutoplayed) return false
        }
        // Always teardown any previous player before constructing a new one.
        releasePlayerInternal()
        val seekMs = if (resumingInterrupted) state.savedPositionMs.coerceAtLeast(0L) else 0L
        pendingStartPositionMs = seekMs
        lastStartedToken = replayToken
        var handleRef: TrailerPlayerHandle? = null
        val created = createPlayer(
            url,
            {
                if (handleRef != null && currentPlayer === handleRef) {
                    update(state.copy(firstFrame = true))
                }
            },
            {
                if (handleRef != null && currentPlayer === handleRef) {
                    releasePlayerInternal()
                    pendingStartPositionMs = 0L
                    update(
                        state.copy(
                            active = false,
                            firstFrame = false,
                            muted = true,
                            ended = true,
                            interrupted = false,
                            savedPositionMs = 0L,
                        )
                    )
                }
            },
            {
                if (handleRef != null && currentPlayer === handleRef) {
                    releasePlayerInternal()
                    pendingStartPositionMs = 0L
                    update(
                        state.copy(
                            active = false,
                            firstFrame = false,
                            muted = true,
                            failed = true,
                            interrupted = false,
                        )
                    )
                }
            },
        )
        handleRef = created
        currentPlayer = created
        update(
            state.copy(
                active = true,
                firstFrame = false,
                muted = true,
                ended = false,
                failed = false,
                hasAutoplayed = true,
                interrupted = false,
            )
        )
        return true
    }

    /** Stops and releases an active TV trailer while saving its position for a later 3s hero resume. */
    fun interruptAndRelease() {
        val pos = runCatching { currentPlayer?.currentPositionMs() ?: 0L }.getOrDefault(0L)
            .takeIf { it > 0L } ?: state.savedPositionMs
        val hadActive = currentPlayer != null || state.active || state.firstFrame
        releasePlayerInternal()
        pendingStartPositionMs = 0L
        if (hadActive && !state.ended && !state.failed) {
            update(
                state.copy(
                    active = false,
                    firstFrame = false,
                    muted = true,
                    interrupted = true,
                    savedPositionMs = pos,
                )
            )
        }
    }

    fun release() {
        val hadPlayer = currentPlayer != null
        val hadUiActive = state.active || state.firstFrame
        releasePlayerInternal()
        pendingStartPositionMs = 0L
        if (hadPlayer || hadUiActive) {
            update(state.copy(active = false, firstFrame = false, muted = true))
        }
    }

    fun releaseAll() {
        releasePlayerInternal()
        lastStartedToken = -1
        manualTokenSeq = 0
        pendingStartPositionMs = 0L
        currentTitleKey = null
        update(TrailerPlaybackState())
    }

    private fun releasePlayerInternal() {
        val p = currentPlayer ?: return
        currentPlayer = null
        // Independent guards ensure a failure in silence() or stop() never skips release().
        runCatching { p.silence() }
        runCatching { p.stop() }
        runCatching { p.release() }
    }
}
