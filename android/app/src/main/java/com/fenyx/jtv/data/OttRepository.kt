package com.fenyx.jtv.data

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/**
 * Native OTT provider discovery and catalogue repository.
 * Reuses JioApiClient's authenticated session and refresh coordination without
 * hardcoding owner providers, device impersonation, or a companion server.
 */
object OttRepository {

    private const val ACTIVE_PLANS_URL = "https://jiotvapi.media.jio.com/userservice/apis/v1/plans"
    private const val LEGACY_PLANS_URL = "https://tv.media.jio.com/apis/v2.1/plans/get?langId=6"
    private const val PROVIDER_DIR_URL = "https://api-jiotv.media.jio.com/cnf/provider"
    private const val CATALOG_BASE_URL = "https://content-jiotv.media.jio.com/apis/browse/provider"
    private const val PLAYBACK_URL = "https://jiotvapi.media.jio.com/playback/apis/v1.1/geturl?langId=6"
    private const val GLOBAL_SEARCH_URL = "https://tv.media.jio.com/apis/v2.3/search/search"
    private const val GLOBAL_SEARCH_AUTO_URL = "https://tv.media.jio.com/apis/v2.3/search/searchauto"
    private const val METADATA_BASE_URL = "https://api-jiotv.media.jio.com/metadata/apis/v1/"
    private const val GLOBAL_SEARCH_USERGROUP = "tvYR7NSNn7rymo3F"
    private const val GLOBAL_SEARCH_MATURITY_RATING = "100"
    private const val IMAGE_BASE_URL = "https://img.media.jio.com/"

    private val NON_CONTENT_ENTITLEMENTS = setOf(
        "mobiledata",
        "mobiledataentitlement",
        "wifi",
        "ott",
        "ottentitlement",
        "genericott",
        "genericottentitlement",
        "jiodata",
    )

    private val LIVE_TV_BUNDLE_EXACT = setOf(
        "livetv",
        "livechannels",
        "tvchannels",
    )

    private val LIVE_TV_BUNDLE_SUFFIXES = listOf(
        "livetvchannels",
        "livetvchannel",
        "livechannels",
        "livechannel",
        "tvchannels",
        "tvchannel",
        "channelspack",
        "channelpack",
        "livebouquet",
        "channelbouquet",
        "livetvpack",
        "livetvbouquet",
    )

    private val LIVE_TV_META_MARKERS = listOf(
        "livechannel",
        "livetv",
        "lineartv",
        "linear",
    )

    private val OTT_META_MARKERS = listOf(
        "ott",
        "vod",
        "svod",
        "combo",
        "hybrid",
        "mixed",
    )

    private val Z_ENTITLEMENT_ID_REGEX = Regex("^[zZ]\\d+$")

    internal const val DIRECTORY_TTL_MS = 24 * 60 * 60 * 1000L
    internal const val PROVIDERS_TTL_MS = 5 * 60 * 1000L
    internal const val FILTER_TTL_MS = 60 * 60 * 1000L
    internal const val CATALOG_TTL_MS = 30 * 60 * 1000L
    private const val MAX_FILTER_CACHE = 16
    private const val MAX_CATALOG_CACHE = 24
    internal const val MAX_DISK_CACHE_FILES = 48
    private const val MAX_AMBIGUOUS_CANDIDATES = 3
    private const val DEFAULT_LIMIT = 30
    private const val LOG_TAG = "JTV_OTT"

    @Volatile
    var debugLogging: Boolean = false

    private fun logDiag(msg: String) {
        if (!debugLogging) return
        runCatching { android.util.Log.d(LOG_TAG, msg) }
    }

    internal data class HttpResponse(
        val code: Int,
        val body: String,
        val retryAfterSeconds: Int? = null,
    )

    internal interface HttpTransport {
        suspend fun get(url: String, headers: Map<String, String>): HttpResponse
        suspend fun postForm(url: String, headers: Map<String, String>, formBody: String): HttpResponse {
            return HttpResponse(405, "")
        }
    }

    internal interface AuthCoordinator {
        suspend fun currentAuth(): JioApiClient.AuthData?
        suspend fun refreshAuth(failedToken: String?): JioApiClient.AuthData?
    }

    private data class CacheEntry<T>(
        val accountKey: String,
        val timestampMs: Long,
        val value: T,
    )

    private val cacheLock = Any()
    private var activeAccountKey: String? = null
    private var accountGeneration: Long = 0L
    private var lastDiskCacheDir: File? = null
    private var providersCache: CacheEntry<List<OttProvider>>? = null
    private var directoryCache: CacheEntry<List<OttDirectoryEntry>>? = null
    private val filterCache = object : LinkedHashMap<String, CacheEntry<List<OttFilterGroup>>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry<List<OttFilterGroup>>>?): Boolean =
            size > MAX_FILTER_CACHE
    }
    private val catalogCache = object : LinkedHashMap<String, CacheEntry<OttCatalogPage>>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry<OttCatalogPage>>?): Boolean =
            size > MAX_CATALOG_CACHE
    }
    private val inFlightRequests = ConcurrentHashMap<String, CompletableDeferred<OttResult<Any?>>>()
    private val activeRequestCount = java.util.concurrent.atomic.AtomicInteger(0)
    private val maxConcurrentRequests = java.util.concurrent.atomic.AtomicInteger(0)
    private val playbackReqSeq = java.util.concurrent.atomic.AtomicLong(0L)
    private val httpExecutor: java.util.concurrent.ExecutorService by lazy {
        java.util.concurrent.Executors.newCachedThreadPool { r ->
            Thread(r, "OttHttpWorker").apply { isDaemon = true }
        }
    }

    private const val RESOLUTION_ATTEMPT_TIMEOUT_MS = 12_000L

    internal fun logUiEvent(msg: String) = logDiag(msg)

    private fun safeElapsedMs(): Long =
        runCatching { android.os.SystemClock.elapsedRealtime() }.getOrDefault(0L)

    private fun logPerf(reqId: String, stage: String, startMs: Long, extra: String = "") {
        if (!debugLogging) return
        val elapsed = (safeElapsedMs() - startMs).coerceAtLeast(0L)
        val suffix = if (extra.isNotEmpty()) " $extra" else ""
        runCatching { android.util.Log.d(LOG_TAG, "req=$reqId $stage elapsedMs=$elapsed$suffix") }
    }

    private val defaultTransport = object : HttpTransport {
        override suspend fun get(url: String, headers: Map<String, String>): HttpResponse =
            executeHttp("GET", url, headers, null)

        override suspend fun postForm(url: String, headers: Map<String, String>, formBody: String): HttpResponse =
            executeHttp("POST", url, headers, formBody)

        private suspend fun executeHttp(
            method: String,
            url: String,
            headers: Map<String, String>,
            bodyToSend: String?,
        ): HttpResponse = suspendCancellableCoroutine { cont ->
            val activeConn = java.util.concurrent.atomic.AtomicReference<HttpURLConnection?>(null)
            val future = httpExecutor.submit {
                var connection: HttpURLConnection? = null
                try {
                    connection = (URL(url).openConnection() as HttpURLConnection).apply {
                        requestMethod = method
                        connectTimeout = 8_000
                        readTimeout = 12_000
                        instanceFollowRedirects = false
                        headers.forEach { (k, v) -> setRequestProperty(k, v) }
                        if (bodyToSend != null) {
                            doOutput = true
                            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                        }
                    }
                    activeConn.set(connection)
                    if (!cont.isActive) return@submit
                    if (bodyToSend != null) {
                        connection.outputStream.use { it.write(bodyToSend.toByteArray(Charsets.UTF_8)) }
                    }
                    val code = connection.responseCode
                    val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                    val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
                    val retryAfter = connection.getHeaderField("Retry-After")?.trim()?.toIntOrNull()
                    if (cont.isActive) {
                        cont.resume(HttpResponse(code, body, retryAfter))
                    }
                } catch (t: Throwable) {
                    if (cont.isActive) {
                        cont.resumeWith(Result.failure(t))
                    }
                } finally {
                    runCatching { connection?.disconnect() }
                }
            }
            cont.invokeOnCancellation {
                runCatching { activeConn.get()?.disconnect() }
                future.cancel(true)
            }
        }
    }

    internal fun androidAuthCoordinator(context: Context): AuthCoordinator {
        val appContext = context.applicationContext
        return object : AuthCoordinator {
            override suspend fun currentAuth(): JioApiClient.AuthData? {
                val refreshed = JioApiClient.ensureFreshAccessToken(appContext)
                if (refreshed != null) return refreshed
                return SettingsManager(appContext).authDataFlow.first()
            }

            override suspend fun refreshAuth(failedToken: String?): JioApiClient.AuthData? {
                val ok = JioApiClient.refreshCredentials(appContext, failedToken).getOrDefault(false)
                if (!ok) return null
                return SettingsManager(appContext).authDataFlow.first()
            }
        }
    }

    private fun diskCacheDir(context: Context): File =
        File(context.cacheDir, "ott_cache").also { dir ->
            synchronized(cacheLock) { lastDiskCacheDir = dir }
        }

    fun clearAccountCache(context: Context? = null) {
        val dirToClean = context?.let { diskCacheDir(it) } ?: synchronized(cacheLock) { lastDiskCacheDir }
        synchronized(cacheLock) {
            accountGeneration++
            activeAccountKey = null
            providersCache = null
            directoryCache = null
            filterCache.clear()
            catalogCache.clear()
            globalSearchCache.clear()
            globalSuggestCache.clear()
            metadataLangCache.clear()
            inFlightRequests.clear()
        }
        if (dirToClean != null && dirToClean.exists()) {
            dirToClean.listFiles()?.filter { it.isDirectory && it.name.startsWith("acct_") }?.forEach {
                runCatching { it.deleteRecursively() }
            }
        }
    }

    private fun ensureAccountScope(accountKey: String, cacheDir: File? = null): Long {
        if (cacheDir != null) synchronized(cacheLock) { lastDiskCacheDir = cacheDir }
        return synchronized(cacheLock) {
            if (activeAccountKey != null && activeAccountKey != accountKey) {
                accountGeneration++
                providersCache = null
                directoryCache = null
                filterCache.clear()
                catalogCache.clear()
                globalSearchCache.clear()
                globalSuggestCache.clear()
                inFlightRequests.clear()
            }
            activeAccountKey = accountKey
            accountGeneration
        }
    }

    private fun isGenerationCurrent(accountKey: String, generation: Long): Boolean =
        synchronized(cacheLock) { activeAccountKey == accountKey && accountGeneration == generation }

    private fun isAccountStillCurrent(accountKey: String): Boolean =
        synchronized(cacheLock) { activeAccountKey == accountKey }

    @Suppress("UNCHECKED_CAST")
    private suspend fun <T> deduplicateInFlight(
        generation: Long,
        opKey: String,
        reqId: String? = null,
        startMs: Long = 0L,
        block: suspend () -> OttResult<T>,
    ): OttResult<T> {
        val fullKey = "$generation:$opKey"
        while (true) {
            val created = CompletableDeferred<OttResult<Any?>>()
            val existing = inFlightRequests.putIfAbsent(fullKey, created)
            if (reqId != null) logPerf(reqId, "inflight_lookup", startMs, "hit=${existing != null}")
            if (existing != null) {
                if (reqId != null) logPerf(reqId, "inflight_waiter", startMs)
                try {
                    return existing.await() as OttResult<T>
                } catch (ce: CancellationException) {
                    // Rethrow only if this waiter was cancelled; if the owner cancelled/timed out, retry as new owner.
                    if (!currentCoroutineContext().isActive) throw ce
                    continue
                }
            }
            if (reqId != null) logPerf(reqId, "inflight_owner", startMs)
            return try {
                val result = block()
                created.complete(result as OttResult<Any?>)
                result
            } catch (t: Throwable) {
                inFlightRequests.remove(fullKey, created)
                created.completeExceptionally(t)
                throw t
            } finally {
                inFlightRequests.remove(fullKey, created)
                if (reqId != null) logPerf(reqId, "inflight_cleanup", startMs)
            }
        }
    }

    private fun accountKeyFor(auth: JioApiClient.AuthData): String =
        "${auth.crmid}:${auth.uniqueId}:${auth.userId}"

    data class CachedSnapshot<T>(val data: T, val isStale: Boolean)

    enum class OttContentKind { MOVIE, SHOW, UNKNOWN }

    data class OttSearchMatch(
        val item: OttCatalogItem,
        val providerName: String,
        val contentKind: OttContentKind,
    ) {
        val isShow: Boolean get() = contentKind == OttContentKind.SHOW
        val isMovie: Boolean get() = contentKind == OttContentKind.MOVIE
    }

    data class OttSearchResult(
        val matches: List<OttSearchMatch>,
        val searchedProvidersCount: Int,
        val totalProvidersCount: Int,
        val isCachedOnlyFallback: Boolean = true,
    )

    private fun localAuthCoordinator(context: Context): AuthCoordinator {
        val appContext = context.applicationContext
        return object : AuthCoordinator {
            override suspend fun currentAuth(): JioApiClient.AuthData? =
                SettingsManager(appContext).authDataFlow.first()

            override suspend fun refreshAuth(failedToken: String?): JioApiClient.AuthData? = null
        }
    }

    suspend fun searchCachedCatalog(
        context: Context,
        query: String,
        limit: Int = 40,
    ): OttSearchResult = searchCachedCatalog(
        authCoordinator = localAuthCoordinator(context),
        query = query,
        cacheDir = diskCacheDir(context),
        limit = limit,
    )

    internal fun classifyContentKind(item: OttCatalogItem): OttContentKind {
        val kindText = (listOfNotNull(item.contentType, item.subtitle) + item.genres).joinToString(" ").lowercase()
        return when {
            kindText.contains("show") || kindText.contains("series") || kindText.contains("episode") -> OttContentKind.SHOW
            kindText.contains("movie") || kindText.contains("film") -> OttContentKind.MOVIE
            else -> OttContentKind.UNKNOWN
        }
    }

    internal suspend fun searchCachedCatalog(
        authCoordinator: AuthCoordinator,
        query: String,
        cacheDir: File?,
        limit: Int = 40,
    ): OttSearchResult = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext OttSearchResult(emptyList(), 0, 0, isCachedOnlyFallback = true)
        val auth = authCoordinator.currentAuth() ?: return@withContext OttSearchResult(emptyList(), 0, 0, isCachedOnlyFallback = true)
        val accountKey = accountKeyFor(auth)
        ensureAccountScope(accountKey, cacheDir)

        val providers = peekCachedProviders(authCoordinator, cacheDir)?.data.orEmpty()
            .filter { it.isResolved && !it.contentProviderId.isNullOrBlank() }
        val providerNameById = providers.associate { it.contentProviderId!!.uppercase() to it.name }

        val pages = ArrayList<OttCatalogPage>()
        synchronized(cacheLock) {
            catalogCache.values.filter { it.accountKey == accountKey }.forEach { pages.add(it.value) }
        }
        accountCacheDir(cacheDir, accountKey)?.takeIf { it.exists() }?.listFiles()
            ?.filter { it.isFile && it.name.startsWith("catalog_") && it.name.endsWith(".json") }
            ?.forEach { file ->
                readCatalogPageFromFile(file)?.let { pages.add(it) }
            }

        val searchedProviders = pages.map { it.providerId.uppercase() }.toSet().size
        val seen = HashSet<String>()
        val matches = ArrayList<OttSearchMatch>()
        for (page in pages) {
            for (item in page.items) {
                val dedupeKey = "${item.providerId.uppercase()}:${item.streamType.wireValue}:${item.id}"
                if (!seen.add(dedupeKey)) continue
                val pName = providerNameById[item.providerId.uppercase()] ?: item.providerId
                val hit = item.title.contains(q, ignoreCase = true) ||
                    (item.subtitle?.contains(q, ignoreCase = true) == true) ||
                    item.genres.any { it.contains(q, ignoreCase = true) } ||
                    (item.description?.contains(q, ignoreCase = true) == true) ||
                    pName.contains(q, ignoreCase = true)
                if (!hit) continue
                matches.add(OttSearchMatch(item = item, providerName = pName, contentKind = classifyContentKind(item)))
                if (matches.size >= limit) break
            }
            if (matches.size >= limit) break
        }
        OttSearchResult(
            matches = matches,
            searchedProvidersCount = searchedProviders,
            totalProvidersCount = providers.size,
            isCachedOnlyFallback = true,
        )
    }

    suspend fun peekCachedProviders(context: Context): CachedSnapshot<List<OttProvider>>? =
        peekCachedProviders(localAuthCoordinator(context), diskCacheDir(context))

    internal suspend fun peekCachedProviders(
        authCoordinator: AuthCoordinator,
        cacheDir: File?,
        nowMs: Long = JioClock.nowMs(),
    ): CachedSnapshot<List<OttProvider>>? = withContext(Dispatchers.IO) {
        val auth = authCoordinator.currentAuth() ?: return@withContext null
        val accountKey = accountKeyFor(auth)
        ensureAccountScope(accountKey, cacheDir)
        synchronized(cacheLock) {
            providersCache?.takeIf { it.accountKey == accountKey }?.let {
                return@withContext CachedSnapshot(it.value, nowMs - it.timestampMs >= PROVIDERS_TTL_MS)
            }
        }
        val disk = readProvidersDisk(cacheDir, accountKey) ?: return@withContext null
        synchronized(cacheLock) {
            if (activeAccountKey == accountKey) providersCache = disk
        }
        CachedSnapshot(disk.value, nowMs - disk.timestampMs >= PROVIDERS_TTL_MS)
    }

    suspend fun fetchProviders(context: Context, forceRefresh: Boolean = false): OttResult<List<OttProvider>> =
        fetchProviders(androidAuthCoordinator(context), defaultTransport, cacheDir = diskCacheDir(context), forceRefresh = forceRefresh)

    internal suspend fun fetchProviders(
        authCoordinator: AuthCoordinator,
        transport: HttpTransport,
        nowMs: Long = JioClock.nowMs(),
        cacheDir: File? = null,
        forceRefresh: Boolean = false,
    ): OttResult<List<OttProvider>> {
        val auth = authCoordinator.currentAuth()
            ?: return OttResult.Failure(OttError.AuthExpired("Authentication required"))
        val accountKey = accountKeyFor(auth)
        val gen = ensureAccountScope(accountKey, cacheDir)

        if (!forceRefresh) {
            synchronized(cacheLock) {
                val cached = providersCache
                if (cached != null && cached.accountKey == accountKey && nowMs - cached.timestampMs < PROVIDERS_TTL_MS) {
                    return OttResult.Success(cached.value, fromCache = true)
                }
            }
            readProvidersDisk(cacheDir, accountKey)?.let { disk ->
                if (nowMs - disk.timestampMs < PROVIDERS_TTL_MS) {
                    synchronized(cacheLock) {
                        if (isGenerationCurrent(accountKey, gen)) providersCache = disk
                    }
                    return OttResult.Success(disk.value, fromCache = true)
                }
            }
        }

        return deduplicateInFlight(gen, "providers") {
            if (!forceRefresh) {
                synchronized(cacheLock) {
                    val cached = providersCache
                    if (cached != null && cached.accountKey == accountKey && nowMs - cached.timestampMs < PROVIDERS_TTL_MS) {
                        return@deduplicateInFlight OttResult.Success(cached.value, fromCache = true)
                    }
                }
            }
            val priorSnapshot = synchronized(cacheLock) {
                providersCache?.takeIf { it.accountKey == accountKey }
            } ?: readProvidersDisk(cacheDir, accountKey)

            val discovered = LinkedHashMap<String, OttProvider>()
            val activePlansAuthoritative: Boolean

            val activeRes = executeGetWithAuth(authCoordinator, transport, ACTIVE_PLANS_URL) { a ->
                buildActivePlansHeaders(a)
            }
            when (activeRes) {
                is OttResult.Failure -> {
                    logDiag("stage=active_plans error=${activeRes.error::class.simpleName}")
                    if (activeRes.error is OttError.AuthExpired) return@deduplicateInFlight activeRes
                    if (priorSnapshot != null && priorSnapshot.value.isNotEmpty()) {
                        logDiag("stage=active_plans fallback=cached_snapshot count=${priorSnapshot.value.size}")
                        return@deduplicateInFlight OttResult.Success(
                            data = priorSnapshot.value,
                            fromCache = true,
                            isStaleFallback = true,
                        )
                    }
                    activePlansAuthoritative = false
                }
                is OttResult.Success -> {
                    activePlansAuthoritative = true
                    val extracted = extractProvidersFromPlansJson(activeRes.data.body, OttEntitlementStatus.CONFIRMED_ACTIVE)
                    logDiag("stage=active_plans http=${activeRes.data.code} keys=${topLevelKeys(activeRes.data.body)} discovered=${extracted.size}")
                    extracted.forEach { mergeDiscoveredProvider(discovered, it) }
                }
            }

            val legacyRes = executeGetWithAuth(authCoordinator, transport, LEGACY_PLANS_URL) { a ->
                buildLegacyPlansHeaders(a)
            }
            when (legacyRes) {
                is OttResult.Failure -> {
                    logDiag("stage=legacy_plans error=${legacyRes.error::class.simpleName}")
                    if (legacyRes.error is OttError.AuthExpired && discovered.isEmpty()) return@deduplicateInFlight legacyRes
                }
                is OttResult.Success -> {
                    val extracted = extractProvidersFromPlansJson(legacyRes.data.body, OttEntitlementStatus.PURCHASABLE_OR_LEGACY)
                    logDiag("stage=legacy_plans http=${legacyRes.data.code} keys=${topLevelKeys(legacyRes.data.body)} discovered=${extracted.size}")
                    extracted.forEach { mergeDiscoveredProvider(discovered, it) }
                }
            }

            if (discovered.isEmpty()) {
                val inferred = extractProvidersFromJwtToken(auth.authToken)
                logDiag("stage=jwt_fallback inferred=${inferred.size}")
                inferred.forEach { mergeDiscoveredProvider(discovered, it) }
            }

            if (discovered.isEmpty()) {
                if (!activePlansAuthoritative && activeRes is OttResult.Failure) {
                    return@deduplicateInFlight activeRes
                }
                if (!isGenerationCurrent(accountKey, gen)) {
                    return@deduplicateInFlight OttResult.Failure(OttError.AuthExpired("Account changed"))
                }
                val emptyEntry = CacheEntry(accountKey, nowMs, emptyList<OttProvider>())
                synchronized(cacheLock) {
                    if (!isGenerationCurrent(accountKey, gen)) {
                        return@deduplicateInFlight OttResult.Failure(OttError.AuthExpired("Account changed"))
                    }
                    providersCache = emptyEntry
                }
                writeProvidersDisk(cacheDir, accountKey, emptyEntry)
                logDiag("stage=provider_discovery totalDiscovered=0")
                return@deduplicateInFlight OttResult.Success(emptyList())
            }

            val dirResult = fetchProviderDirectory(authCoordinator, transport, accountKey, nowMs, cacheDir, forceRefresh)
            val directoryFallback: Boolean
            val directory = when (dirResult) {
                is OttResult.Success -> {
                    directoryFallback = false
                    logDiag("stage=provider_directory entries=${dirResult.data.size}")
                    dirResult.data
                }
                is OttResult.Failure -> {
                    logDiag("stage=provider_directory error=${dirResult.error::class.simpleName}")
                    if (dirResult.error is OttError.AuthExpired) return@deduplicateInFlight dirResult
                    val staleDir = synchronized(cacheLock) {
                        directoryCache?.takeIf { it.accountKey == accountKey }?.value
                    } ?: readDirectoryDisk(cacheDir)?.value
                    if (!staleDir.isNullOrEmpty()) {
                        directoryFallback = true
                        logDiag("stage=provider_directory fallback=stale_directory entries=${staleDir.size}")
                        staleDir
                    } else if (priorSnapshot != null && priorSnapshot.value.any { it.isResolved }) {
                        logDiag("stage=provider_directory fallback=cached_snapshot count=${priorSnapshot.value.size}")
                        return@deduplicateInFlight OttResult.Success(
                            data = priorSnapshot.value,
                            fromCache = true,
                            isStaleFallback = true,
                        )
                    } else {
                        return@deduplicateInFlight dirResult
                    }
                }
            }

            val initialResolved = resolveAndDeduplicateProviders(discovered.values.toList(), directory)
            val resolvedAll = if (directory.isNotEmpty() && !directoryFallback) {
                when (
                    val disambig = disambiguateAmbiguousProviders(
                        authCoordinator = authCoordinator,
                        transport = transport,
                        providers = initialResolved,
                        directory = directory,
                        nowMs = nowMs,
                        cacheDir = cacheDir,
                    )
                ) {
                    is OttResult.Failure -> if (disambig.error is OttError.AuthExpired) return@deduplicateInFlight disambig else initialResolved
                    is OttResult.Success -> disambig.data
                }
            } else {
                initialResolved
            }
            resolvedAll.forEach { p ->
                val reason = when {
                    p.isResolved -> "matched"
                    p.isAmbiguous && p.isBrowsable -> "ambiguous_browsable"
                    p.isAmbiguous -> "ambiguous"
                    isNonContentEntitlement(p) -> "excluded_non_content"
                    isLiveTvBundle(p) -> "excluded_live_tv_bundle"
                    directory.isEmpty() -> "directory_empty"
                    else -> "no_name_match"
                }
                logDiag("provider entId=${p.entitlementId} name='${p.name}' matchNames=${p.matchNames} status=${p.entitlementStatus} contentId=${p.contentProviderId} additionalIds=${p.additionalContentProviderIds} candidateIds=${p.candidateContentProviderIds} outcome=$reason")
            }
            val resolvedList = resolvedAll.filterNot { !it.isBrowsable && (isNonContentEntitlement(it) || isLiveTvBundle(it)) }
            if (!isGenerationCurrent(accountKey, gen)) {
                return@deduplicateInFlight OttResult.Failure(OttError.AuthExpired("Account changed"))
            }
            val isStaleFallback = !activePlansAuthoritative || directoryFallback
            if (!isStaleFallback) {
                val entry = CacheEntry(accountKey, nowMs, resolvedList)
                synchronized(cacheLock) {
                    if (!isGenerationCurrent(accountKey, gen)) {
                        return@deduplicateInFlight OttResult.Failure(OttError.AuthExpired("Account changed"))
                    }
                    providersCache = entry
                }
                writeProvidersDisk(cacheDir, accountKey, entry)
            }
            OttResult.Success(resolvedList, fromCache = false, isStaleFallback = isStaleFallback)
        }
    }

    suspend fun peekCachedProviderFilters(context: Context, contentProviderId: String): CachedSnapshot<List<OttFilterGroup>>? =
        peekCachedProviderFilters(localAuthCoordinator(context), contentProviderId, diskCacheDir(context))

    internal suspend fun peekCachedProviderFilters(
        authCoordinator: AuthCoordinator,
        contentProviderId: String,
        cacheDir: File?,
        nowMs: Long = JioClock.nowMs(),
    ): CachedSnapshot<List<OttFilterGroup>>? = withContext(Dispatchers.IO) {
        val cleanId = contentProviderId.trim()
        if (cleanId.isEmpty()) return@withContext null
        val auth = authCoordinator.currentAuth() ?: return@withContext null
        val accountKey = accountKeyFor(auth)
        ensureAccountScope(accountKey, cacheDir)
        synchronized(cacheLock) {
            filterCache[cleanId]?.takeIf { it.accountKey == accountKey }?.let {
                return@withContext CachedSnapshot(it.value, nowMs - it.timestampMs >= FILTER_TTL_MS)
            }
        }
        val disk = readFiltersDisk(cacheDir, accountKey, cleanId) ?: return@withContext null
        synchronized(cacheLock) {
            if (activeAccountKey == accountKey) filterCache[cleanId] = disk
        }
        CachedSnapshot(disk.value, nowMs - disk.timestampMs >= FILTER_TTL_MS)
    }

    suspend fun fetchProviderFilters(
        context: Context,
        contentProviderId: String,
        forceRefresh: Boolean = false,
    ): OttResult<List<OttFilterGroup>> =
        fetchProviderFilters(androidAuthCoordinator(context), defaultTransport, contentProviderId, cacheDir = diskCacheDir(context), forceRefresh = forceRefresh)

    internal suspend fun fetchProviderFilters(
        authCoordinator: AuthCoordinator,
        transport: HttpTransport,
        contentProviderId: String,
        nowMs: Long = JioClock.nowMs(),
        cacheDir: File? = null,
        forceRefresh: Boolean = false,
    ): OttResult<List<OttFilterGroup>> {
        val cleanId = contentProviderId.trim()
        if (cleanId.isEmpty()) {
            return OttResult.Failure(OttError.UnresolvedProvider(contentProviderId))
        }
        val auth = authCoordinator.currentAuth()
            ?: return OttResult.Failure(OttError.AuthExpired("Authentication required"))
        val accountKey = accountKeyFor(auth)
        val gen = ensureAccountScope(accountKey, cacheDir)

        if (!forceRefresh) {
            synchronized(cacheLock) {
                val cached = filterCache[cleanId]
                if (cached != null && cached.accountKey == accountKey && nowMs - cached.timestampMs < FILTER_TTL_MS) {
                    return OttResult.Success(cached.value)
                }
            }
            readFiltersDisk(cacheDir, accountKey, cleanId)?.let { disk ->
                if (nowMs - disk.timestampMs < FILTER_TTL_MS) {
                    synchronized(cacheLock) {
                        if (isGenerationCurrent(accountKey, gen)) filterCache[cleanId] = disk
                    }
                    return OttResult.Success(disk.value)
                }
            }
        }

        return deduplicateInFlight(gen, "filters:$cleanId") {
            if (!forceRefresh) {
                synchronized(cacheLock) {
                    val cached = filterCache[cleanId]
                    if (cached != null && cached.accountKey == accountKey && nowMs - cached.timestampMs < FILTER_TTL_MS) {
                        return@deduplicateInFlight OttResult.Success(cached.value)
                    }
                }
            }
            val url = "$PROVIDER_DIR_URL?providerId=${URLEncoder.encode(cleanId, "UTF-8")}"
            val res = executeGetWithAuth(authCoordinator, transport, url) { a -> buildProviderConfigHeaders(a) }
            when (res) {
                is OttResult.Failure -> res
                is OttResult.Success -> {
                    val groups = parseFilterGroups(res.data.body, cleanId)
                    val entry = CacheEntry(accountKey, nowMs, groups)
                    synchronized(cacheLock) {
                        if (!isGenerationCurrent(accountKey, gen)) {
                            return@deduplicateInFlight OttResult.Failure(OttError.AuthExpired("Account changed"))
                        }
                        filterCache[cleanId] = entry
                    }
                    writeFiltersDisk(cacheDir, accountKey, cleanId, entry)
                    OttResult.Success(groups)
                }
            }
        }
    }

    internal fun buildCatalogCacheKey(
        contentProviderId: String,
        page: Int,
        limit: Int,
        selectedFilters: Map<String, String>,
    ): String {
        val cleanId = contentProviderId.trim()
        val safePage = page.coerceAtLeast(0)
        val safeLimit = if (limit <= 0) DEFAULT_LIMIT else limit
        val cleanFilters = selectedFilters.filterValues { it.isNotBlank() && !it.equals("all", ignoreCase = true) }
        return "$cleanId:$safePage:$safeLimit:${cleanFilters.entries.sortedBy { it.key }.joinToString("&") { "${it.key}=${it.value}" }}"
    }

    suspend fun peekCachedCatalogPage(
        context: Context,
        contentProviderId: String,
        page: Int = 0,
        limit: Int = DEFAULT_LIMIT,
        selectedFilters: Map<String, String> = emptyMap(),
    ): CachedSnapshot<OttCatalogPage>? =
        peekCachedCatalogPage(localAuthCoordinator(context), contentProviderId, page, limit, selectedFilters, diskCacheDir(context))

    internal suspend fun peekCachedCatalogPage(
        authCoordinator: AuthCoordinator,
        contentProviderId: String,
        page: Int = 0,
        limit: Int = DEFAULT_LIMIT,
        selectedFilters: Map<String, String> = emptyMap(),
        cacheDir: File?,
        nowMs: Long = JioClock.nowMs(),
    ): CachedSnapshot<OttCatalogPage>? = withContext(Dispatchers.IO) {
        val cleanId = contentProviderId.trim()
        if (cleanId.isEmpty()) return@withContext null
        val auth = authCoordinator.currentAuth() ?: return@withContext null
        val accountKey = accountKeyFor(auth)
        ensureAccountScope(accountKey, cacheDir)
        val cacheKey = buildCatalogCacheKey(cleanId, page, limit, selectedFilters)
        synchronized(cacheLock) {
            catalogCache[cacheKey]?.takeIf { it.accountKey == accountKey }?.let {
                return@withContext CachedSnapshot(it.value, nowMs - it.timestampMs >= CATALOG_TTL_MS)
            }
        }
        val disk = readCatalogDisk(cacheDir, accountKey, cacheKey) ?: return@withContext null
        synchronized(cacheLock) {
            if (activeAccountKey == accountKey) catalogCache[cacheKey] = disk
        }
        CachedSnapshot(disk.value, nowMs - disk.timestampMs >= CATALOG_TTL_MS)
    }

    suspend fun fetchCatalogPage(
        context: Context,
        contentProviderId: String,
        page: Int = 0,
        limit: Int = DEFAULT_LIMIT,
        selectedFilters: Map<String, String> = emptyMap(),
        forceRefresh: Boolean = false,
    ): OttResult<OttCatalogPage> =
        fetchCatalogPage(
            androidAuthCoordinator(context),
            defaultTransport,
            contentProviderId,
            page,
            limit,
            selectedFilters,
            cacheDir = diskCacheDir(context),
            forceRefresh = forceRefresh,
        )

    internal suspend fun fetchCatalogPage(
        authCoordinator: AuthCoordinator,
        transport: HttpTransport,
        contentProviderId: String,
        page: Int = 0,
        limit: Int = DEFAULT_LIMIT,
        selectedFilters: Map<String, String> = emptyMap(),
        nowMs: Long = JioClock.nowMs(),
        cacheDir: File? = null,
        forceRefresh: Boolean = false,
    ): OttResult<OttCatalogPage> {
        val cleanId = contentProviderId.trim()
        if (cleanId.isEmpty()) {
            return OttResult.Failure(OttError.UnresolvedProvider(contentProviderId))
        }
        val safePage = page.coerceAtLeast(0)
        val safeLimit = if (limit <= 0) DEFAULT_LIMIT else limit

        val auth = authCoordinator.currentAuth()
            ?: return OttResult.Failure(OttError.AuthExpired("Authentication required"))
        val accountKey = accountKeyFor(auth)
        val gen = ensureAccountScope(accountKey, cacheDir)

        val cleanFilters = selectedFilters.filterValues { it.isNotBlank() && !it.equals("all", ignoreCase = true) }
        val cacheKey = buildCatalogCacheKey(cleanId, safePage, safeLimit, cleanFilters)

        if (!forceRefresh) {
            synchronized(cacheLock) {
                val cached = catalogCache[cacheKey]
                if (cached != null && cached.accountKey == accountKey && nowMs - cached.timestampMs < CATALOG_TTL_MS) {
                    logDiag("stage=catalog_cache hit=mem providerId=$cleanId page=$safePage")
                    return OttResult.Success(cached.value)
                }
            }
            val disk = if (cacheDir != null) {
                withContext(Dispatchers.IO) { readCatalogDisk(cacheDir, accountKey, cacheKey) }
            } else {
                null
            }
            disk?.let {
                if (nowMs - it.timestampMs < CATALOG_TTL_MS) {
                    synchronized(cacheLock) {
                        if (isGenerationCurrent(accountKey, gen)) catalogCache[cacheKey] = it
                    }
                    logDiag("stage=catalog_cache hit=disk providerId=$cleanId page=$safePage")
                    return OttResult.Success(it.value)
                }
            }
        }

        return deduplicateInFlight(gen, "catalog:$cacheKey") {
            if (!forceRefresh) {
                synchronized(cacheLock) {
                    val cached = catalogCache[cacheKey]
                    if (cached != null && cached.accountKey == accountKey && nowMs - cached.timestampMs < CATALOG_TTL_MS) {
                        logDiag("stage=catalog_cache hit=mem_post_lock providerId=$cleanId page=$safePage")
                        return@deduplicateInFlight OttResult.Success(cached.value)
                    }
                }
            }
            val active = activeRequestCount.incrementAndGet()
            maxConcurrentRequests.updateAndGet { prev -> maxOf(prev, active) }
            val startMs = safeElapsedMs()
            val filterSummary = cleanFilters.entries.sortedBy { it.key }.joinToString(",") { "${it.key}=${it.value}" }.ifEmpty { "none" }
            logDiag("stage=catalog_start providerId=$cleanId page=$safePage limit=$safeLimit filters=[$filterSummary] activeRequests=$active maxConcurrent=${maxConcurrentRequests.get()}")
            try {
                val firstAttempt = fetchRawCatalogPage(authCoordinator, transport, cleanId, safePage, safeLimit, cleanFilters)
                if (firstAttempt is OttResult.Failure) {
                    val elapsed = (safeElapsedMs() - startMs).coerceAtLeast(0L)
                    logDiag("stage=catalog_error providerId=$cleanId page=$safePage elapsedMs=$elapsed error=${firstAttempt.error::class.simpleName}")
                    return@deduplicateInFlight firstAttempt
                }

                var parsedPage = (firstAttempt as OttResult.Success).data
                if (cleanFilters.isEmpty() && parsedPage.items.isEmpty() && parsedPage.unsupportedCount == 0 && parsedPage.hasMore) {
                    val filtersRes = fetchProviderFilters(authCoordinator, transport, cleanId, nowMs, cacheDir, forceRefresh)
                    if (filtersRes is OttResult.Success) {
                        val fallbackFilters = buildDefaultFallbackFilters(filtersRes.data)
                        if (fallbackFilters.isNotEmpty()) {
                            val fallbackRes = fetchRawCatalogPage(authCoordinator, transport, cleanId, safePage, safeLimit, fallbackFilters)
                            if (fallbackRes is OttResult.Success) {
                                parsedPage = fallbackRes.data.copy(usedFallbackFilter = true)
                            }
                        }
                    }
                }

                val entry = CacheEntry(accountKey, nowMs, parsedPage)
                synchronized(cacheLock) {
                    if (!isGenerationCurrent(accountKey, gen)) {
                        return@deduplicateInFlight OttResult.Failure(OttError.AuthExpired("Account changed"))
                    }
                    catalogCache[cacheKey] = entry
                }
                if (cacheDir != null) {
                    withContext(Dispatchers.IO) { writeCatalogDisk(cacheDir, accountKey, cacheKey, entry) }
                }
                val elapsed = (safeElapsedMs() - startMs).coerceAtLeast(0L)
                val movieCount = parsedPage.items.count { classifyContentKind(it) == OttContentKind.MOVIE }
                val showCount = parsedPage.items.count { classifyContentKind(it) == OttContentKind.SHOW }
                val unknownCount = parsedPage.items.size - movieCount - showCount
                val hasContentTypeMeta = parsedPage.items.any { !it.contentType.isNullOrBlank() }
                logDiag("stage=catalog_done providerId=$cleanId page=$safePage limit=$safeLimit items=${parsedPage.items.size} kinds=[m=$movieCount,s=$showCount,u=$unknownCount] hasContentTypeMeta=$hasContentTypeMeta elapsedMs=$elapsed")
                OttResult.Success(parsedPage)
            } catch (e: CancellationException) {
                logDiag("stage=catalog_cancelled providerId=$cleanId page=$safePage")
                throw e
            } finally {
                activeRequestCount.decrementAndGet()
            }
        }
    }

    private suspend fun fetchRawCatalogPage(
        authCoordinator: AuthCoordinator,
        transport: HttpTransport,
        contentProviderId: String,
        page: Int,
        limit: Int,
        filters: Map<String, String>,
    ): OttResult<OttCatalogPage> {
        val url = buildCatalogUrl(contentProviderId, page, limit, filters)
        val res = executeGetWithAuth(authCoordinator, transport, url) { a -> buildCatalogHeaders(a) }
        return when (res) {
            is OttResult.Failure -> {
                logDiag("stage=catalog providerId=$contentProviderId page=$page error=${res.error::class.simpleName}")
                res
            }
            is OttResult.Success -> {
                val http = res.data
                if (http.code == 204) {
                    logDiag("stage=catalog providerId=$contentProviderId page=$page http=204 items=0")
                    return OttResult.Success(
                        OttCatalogPage(contentProviderId, page, limit, emptyList(), 0, hasMore = false)
                    )
                }
                val parsed = parseCatalogResponse(http.body, contentProviderId, page, limit)
                if (parsed is OttResult.Success) {
                    logDiag("stage=catalog providerId=$contentProviderId page=$page http=${http.code} items=${parsed.data.items.size} unsupported=${parsed.data.unsupportedCount} hasMore=${parsed.data.hasMore}")
                }
                parsed
            }
        }
    }

    private suspend fun fetchProviderDirectory(
        authCoordinator: AuthCoordinator,
        transport: HttpTransport,
        accountKey: String,
        nowMs: Long,
        cacheDir: File? = null,
        forceRefresh: Boolean = false,
    ): OttResult<List<OttDirectoryEntry>> {
        if (!forceRefresh) {
            synchronized(cacheLock) {
                val cached = directoryCache
                if (cached != null && cached.accountKey == accountKey && nowMs - cached.timestampMs < DIRECTORY_TTL_MS) {
                    return OttResult.Success(cached.value)
                }
            }
            readDirectoryDisk(cacheDir)?.let { disk ->
                if (nowMs - disk.timestampMs < DIRECTORY_TTL_MS) {
                    val entry = CacheEntry(accountKey, disk.timestampMs, disk.value)
                    synchronized(cacheLock) {
                        if (activeAccountKey == accountKey) directoryCache = entry
                    }
                    return OttResult.Success(disk.value)
                }
            }
        }
        val res = executeGetWithAuth(authCoordinator, transport, PROVIDER_DIR_URL) { a -> buildProviderConfigHeaders(a) }
        return when (res) {
            is OttResult.Failure -> res
            is OttResult.Success -> {
                val entries = parseProviderDirectory(res.data.body)
                val entry = CacheEntry(accountKey, nowMs, entries)
                synchronized(cacheLock) {
                    if (activeAccountKey == accountKey) directoryCache = entry
                }
                writeDirectoryDisk(cacheDir, entry)
                OttResult.Success(entries)
            }
        }
    }

    private suspend fun executeGetWithAuth(
        authCoordinator: AuthCoordinator,
        transport: HttpTransport,
        url: String,
        headersBuilder: (JioApiClient.AuthData) -> Map<String, String>,
    ): OttResult<HttpResponse> = executeWithAuth(authCoordinator, headersBuilder) { headers ->
        transport.get(url, headers)
    }

    private suspend fun executeWithAuth(
        authCoordinator: AuthCoordinator,
        headersBuilder: (JioApiClient.AuthData) -> Map<String, String>,
        call: suspend (Map<String, String>) -> HttpResponse,
    ): OttResult<HttpResponse> {
        var auth = authCoordinator.currentAuth()
            ?: return OttResult.Failure(OttError.AuthExpired("Authentication required"))
        var refreshedOnce = false
        var serverRetried = false

        while (true) {
            currentCoroutineContext().ensureActive()
            val response = try {
                call(headersBuilder(auth))
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                return OttResult.Failure(OttError.NetworkFailure(e.message ?: "Network error"))
            }

            when {
                response.code in 200..299 -> return OttResult.Success(response)
                response.code == 401 || response.code == 419 -> {
                    if (!refreshedOnce) {
                        refreshedOnce = true
                        val nextAuth = authCoordinator.refreshAuth(auth.authToken)
                        if (nextAuth != null) {
                            auth = nextAuth
                            continue
                        }
                    }
                    return OttResult.Failure(OttError.AuthExpired("Session expired (HTTP ${response.code})"))
                }
                response.code == 403 -> {
                    if (isSubscriptionDenialBody(response.body)) {
                        return OttResult.Failure(OttError.SubscriptionDenied("Subscription required", 403))
                    }
                    return OttResult.Failure(OttError.UpstreamUnavailable(403, "Access refused (HTTP 403)"))
                }
                response.code == 429 -> {
                    return OttResult.Failure(OttError.RateLimited(response.retryAfterSeconds, "Rate limited (HTTP 429)"))
                }
                response.code in 500..599 -> {
                    if (!serverRetried) {
                        serverRetried = true
                        continue
                    }
                    return OttResult.Failure(OttError.UpstreamUnavailable(response.code, "Upstream unavailable (HTTP ${response.code})"))
                }
                else -> {
                    return OttResult.Failure(OttError.UpstreamUnavailable(response.code, "Unexpected HTTP ${response.code}"))
                }
            }
        }
    }

    internal fun isSubscriptionDenialBody(body: String): Boolean {
        val lower = body.lowercase()
        return lower.contains("no eligible plans") ||
            lower.contains("not subscribed") ||
            lower.contains("subscription") ||
            lower.contains("\"code\":3012") ||
            lower.contains("\"code\": 3012")
    }

    internal fun parseJsonValue(rawJson: String): Any? =
        runCatching { JsonReaderLite(rawJson).parseRoot() }.getOrNull()

    @Suppress("UNCHECKED_CAST")
    internal fun parseJsonObject(rawJson: String): Map<String, Any?>? =
        parseJsonValue(rawJson) as? Map<String, Any?>

    @Suppress("UNCHECKED_CAST")
    private fun Map<String, Any?>.optObject(vararg keys: String): Map<String, Any?>? =
        keys.firstNotNullOfOrNull { this[it] as? Map<String, Any?> }

    @Suppress("UNCHECKED_CAST")
    private fun Map<String, Any?>.optArray(vararg keys: String): List<Any?>? =
        keys.firstNotNullOfOrNull { this[it] as? List<Any?> }

    private fun Map<String, Any?>.optString(vararg keys: String): String? =
        keys.firstNotNullOfOrNull { k ->
            when (val v = this[k]) {
                is String -> v.takeIf { it.isNotBlank() }
                is Number, is Boolean -> v.toString()
                else -> null
            }
        }

    private fun Map<String, Any?>.optNullableBool(vararg keys: String): Boolean? =
        keys.firstNotNullOfOrNull { k ->
            when (val v = this[k]) {
                is Boolean -> v
                is Number -> v.toInt() != 0
                is String -> when (v.trim().lowercase()) {
                    "true", "1", "yes", "y", "active" -> true
                    "false", "0", "no", "n", "inactive" -> false
                    else -> null
                }
                else -> null
            }
        }

    private fun Map<String, Any?>.optIntVal(vararg keys: String, default: Int = 0): Int =
        keys.firstNotNullOfOrNull { k ->
            when (val v = this[k]) {
                is Number -> v.toInt()
                is String -> v.toIntOrNull()
                else -> null
            }
        } ?: default

    private class JsonReaderLite(private val src: String) {
        private var pos = 0

        fun parseRoot(): Any? {
            skipWs()
            if (pos >= src.length) error("Empty JSON")
            val v = readValue()
            skipWs()
            return v
        }

        private fun readValue(): Any? {
            skipWs()
            if (pos >= src.length) error("Unexpected EOF")
            return when (src[pos]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()
                't', 'f' -> readBoolean()
                'n' -> { expect("null"); null }
                else -> readNumber()
            }
        }

        private fun readObject(): Map<String, Any?> {
            pos++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWs()
            if (pos < src.length && src[pos] == '}') { pos++; return map }
            while (pos < src.length) {
                skipWs()
                val key = readString()
                skipWs()
                if (pos >= src.length || src[pos] != ':') error("Expected ':'")
                pos++
                map[key] = readValue()
                skipWs()
                if (pos < src.length && src[pos] == ',') { pos++; continue }
                if (pos < src.length && src[pos] == '}') { pos++; return map }
                error("Expected ',' or '}'")
            }
            error("Unterminated object")
        }

        private fun readArray(): List<Any?> {
            pos++ // '['
            val list = ArrayList<Any?>()
            skipWs()
            if (pos < src.length && src[pos] == ']') { pos++; return list }
            while (pos < src.length) {
                list.add(readValue())
                skipWs()
                if (pos < src.length && src[pos] == ',') { pos++; continue }
                if (pos < src.length && src[pos] == ']') { pos++; return list }
                error("Expected ',' or ']'")
            }
            error("Unterminated array")
        }

        private fun readString(): String {
            if (src[pos] != '"') error("Expected '\"'")
            pos++
            val sb = StringBuilder()
            while (pos < src.length) {
                val c = src[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= src.length) error("Unterminated escape")
                        when (val esc = src[pos++]) {
                            '"', '\\', '/' -> sb.append(esc)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                val hex = src.substring(pos, pos + 4)
                                sb.append(hex.toInt(16).toChar())
                                pos += 4
                            }
                            else -> sb.append(esc)
                        }
                    }
                    else -> sb.append(c)
                }
            }
            error("Unterminated string")
        }

        private fun readBoolean(): Boolean = if (src.startsWith("true", pos)) {
            pos += 4; true
        } else {
            expect("false"); false
        }

        private fun readNumber(): Number {
            val start = pos
            while (pos < src.length && src[pos] in "0123456789-+.eE") pos++
            val raw = src.substring(start, pos)
            return if (raw.contains('.') || raw.contains('e', true)) raw.toDouble() else raw.toLong()
        }

        private fun expect(lit: String) {
            if (!src.startsWith(lit, pos)) error("Expected $lit")
            pos += lit.length
        }

        private fun skipWs() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }
    }

    @Suppress("UNCHECKED_CAST")
    internal fun extractProvidersFromPlansJson(
        rawJson: String,
        defaultStatus: OttEntitlementStatus,
    ): List<OttProvider> {
        val root = parseJsonObject(rawJson) ?: return emptyList()
        val resultObj = root.optObject("result", "Result")
        val out = ArrayList<OttProvider>()

        val packageArray = root.optArray("PackageInfo", "packageInfo") ?: resultObj?.optArray("PackageInfo", "packageInfo")
        if (packageArray != null) {
            for (elem in packageArray) {
                val pkg = elem as? Map<String, Any?> ?: continue
                val isActive = pkg.optNullableBool("isactive", "isActive", "IsActive", "status", "planstatus")
                val status = if (defaultStatus == OttEntitlementStatus.CONFIRMED_ACTIVE) {
                    when (isActive) {
                        true -> OttEntitlementStatus.CONFIRMED_ACTIVE
                        false -> OttEntitlementStatus.PURCHASABLE_OR_LEGACY
                        null -> OttEntitlementStatus.ACCOUNT_PLAN_DETECTED
                    }
                } else {
                    defaultStatus
                }
                val packDetail = pkg.optObject("packageDetail", "PackageDetail", "package_detail")
                val providersArr = packDetail?.optArray("providers", "Providers")
                    ?: pkg.optArray("Providers", "providers")
                if (providersArr != null) {
                    collectPlanProviders(providersArr, status, out, isLiveTvPackageMetadata(pkg, packDetail))
                }
            }
        }

        val plansArr = resultObj?.optArray("plans", "Plans")
        if (plansArr != null) {
            for (elem in plansArr) {
                val plan = elem as? Map<String, Any?> ?: continue
                plan.optArray("providers", "Providers")?.let {
                    collectPlanProviders(it, defaultStatus, out, isLiveTvPackageMetadata(plan, null))
                }
            }
        }
        return out
    }

    private fun isLiveTvPackageMetadata(pkg: Map<String, Any?>, packDetail: Map<String, Any?>?): Boolean {
        val rawFields = listOfNotNull(
            pkg.optString("packageType", "package_type", "packType", "pack_type", "type", "category", "entitlementType", "entitlement_type", "packageCategory", "package_category"),
            packDetail?.optString("packageType", "package_type", "packType", "pack_type", "type", "category", "entitlementType", "entitlement_type", "packageCategory", "package_category"),
        )
        if (rawFields.isEmpty()) return false
        val norms = rawFields.map { normalizeProviderName(it) }
        if (norms.any { n -> OTT_META_MARKERS.any { n.contains(it) } }) return false
        return norms.any { n -> LIVE_TV_META_MARKERS.any { n.contains(it) } || n == "live" || n == "channels" }
    }

    private fun isLiveTvProviderMetadata(obj: Map<String, Any?>, pkgLiveOnlyHint: Boolean): Boolean {
        if (pkgLiveOnlyHint) return true
        if (obj.optNullableBool("isLiveTv", "is_live_tv", "isLiveOnly", "liveOnly", "isLinear") == true) {
            return true
        }
        val meta = obj.optString(
            "type", "providerType", "provider_type",
            "category", "contentType", "content_type",
            "entitlementType", "entitlement_type",
            "businessType", "business_type",
            "channelType", "channel_type",
            "mediaType", "media_type",
        ) ?: return false
        val norm = normalizeProviderName(meta)
        return LIVE_TV_META_MARKERS.any { norm.contains(it) } || norm == "channels" || norm == "channel"
    }

    private fun selectExplicitCatalogueId(
        explicitFieldId: String?,
        altProviderId: String?,
        entitlementId: String,
    ): String? {
        explicitFieldId?.trim()?.takeIf { it.isNotEmpty() && !Z_ENTITLEMENT_ID_REGEX.matches(it) }?.let { return it }
        altProviderId?.trim()?.takeIf {
            it.isNotEmpty() && it != entitlementId && !Z_ENTITLEMENT_ID_REGEX.matches(it)
        }?.let { return it }
        return entitlementId.trim().takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
    }

    @Suppress("UNCHECKED_CAST")
    private fun collectPlanProviders(
        providersArr: List<Any?>,
        status: OttEntitlementStatus,
        out: MutableList<OttProvider>,
        pkgLiveOnlyHint: Boolean = false,
    ) {
        for (elem in providersArr) {
            val obj = elem as? Map<String, Any?> ?: continue
            val id = obj.optString("id", "ID", "providerId", "provider_id") ?: continue
            val explicitFieldId = obj.optString(
                "contentProviderId", "content_provider_id",
                "catalogProviderId", "catalogueProviderId",
                "catalogId", "catalogueId",
            )
            val altProviderId = obj.optString("providerId", "provider_id")
            val explicitId = selectExplicitCatalogueId(explicitFieldId, altProviderId, id)
            val taxonomyName = obj.optString("provider", "Provider")
            val displayName = firstNonBlank(obj.optString("name", "providerName"), taxonomyName, id) ?: id
            val image = normalizeImageUrl(obj.optString("image", "logo"))
            val matches = listOfNotNull(taxonomyName, displayName).distinct()
            out.add(
                OttProvider(
                    entitlementId = id,
                    contentProviderId = null,
                    name = displayName,
                    imageUrl = image,
                    matchNames = matches,
                    entitlementStatus = status,
                    explicitProviderId = explicitId,
                    isLiveTvMetadata = isLiveTvProviderMetadata(obj, pkgLiveOnlyHint),
                )
            )
        }
    }

    @Suppress("UNCHECKED_CAST")
    internal fun extractProvidersFromJwtToken(jwt: String): List<OttProvider> {
        val parts = jwt.split(".")
        if (parts.size < 2) return emptyList()
        return runCatching {
            val payloadBytes = decodeBase64Url(parts[1])
            val claims = parseJsonObject(String(payloadBytes, Charsets.UTF_8)) ?: return emptyList()
            val data = claims.optObject("data", "Data") ?: return emptyList()
            val extraEl = data["extra"] ?: data["Extra"] ?: return emptyList()
            val extraObj = when (extraEl) {
                is Map<*, *> -> extraEl as? Map<String, Any?> ?: return emptyList()
                is String -> parseJsonObject(extraEl) ?: return emptyList()
                else -> return emptyList()
            }
            val planDetails = extraObj.optObject("plandetails") ?: return emptyList()
            val pkgArr = planDetails.optArray("PackageInfo") ?: return emptyList()
            val out = ArrayList<OttProvider>()
            for (elem in pkgArr) {
                val pkg = elem as? Map<String, Any?> ?: continue
                val planId = pkg.optString("planid", "planId") ?: continue
                val name = firstNonBlank(pkg.optString("planname", "planName"), planId) ?: planId
                out.add(
                    OttProvider(
                        entitlementId = planId,
                        contentProviderId = null,
                        name = name,
                        imageUrl = null,
                        matchNames = listOf(name),
                        entitlementStatus = OttEntitlementStatus.TOKEN_INFERRED,
                    )
                )
            }
            out
        }.getOrDefault(emptyList())
    }

    @Suppress("UNCHECKED_CAST")
    internal fun parseProviderDirectory(rawJson: String): List<OttDirectoryEntry> {
        val root = parseJsonObject(rawJson) ?: return emptyList()
        val data = root.optObject("data", "Data") ?: root
        val providers = data.optArray("provider", "Provider") ?: return emptyList()
        val out = ArrayList<OttDirectoryEntry>(providers.size)
        for (elem in providers) {
            val obj = elem as? Map<String, Any?> ?: continue
            val id = obj.optString("providerId", "provider_id", "id") ?: continue
            val pName = obj.optString("provider", "name") ?: ""
            val dName = firstNonBlank(obj.optString("providerName", "displayName"), pName, id) ?: id
            val img = normalizeImageUrl(obj.optString("image", "logo"))
            val isActive = obj.optNullableBool("isactive", "isActive", "is_active", "status", "enabled")
            val hasFilters = !obj.optArray("filters").isNullOrEmpty()
            out.add(OttDirectoryEntry(id, pName, dName, img, isActive = isActive, hasFilters = hasFilters))
        }
        return out
    }

    internal fun resolveAndDeduplicateProviders(
        rawProviders: List<OttProvider>,
        directory: List<OttDirectoryEntry>,
    ): List<OttProvider> {
        val resolved = rawProviders.map { provider ->
            when (val match = findDirectoryMatch(provider, directory)) {
                is DirectoryMatch.Resolved -> provider.copy(
                    contentProviderId = match.entry.providerId,
                    name = match.entry.displayName.takeIf { it.isNotBlank() } ?: provider.name,
                    imageUrl = provider.imageUrl ?: match.entry.imageUrl,
                    isAmbiguous = false,
                )
                is DirectoryMatch.Ambiguous -> {
                    logDiag(
                        "stage=dir_lookup entId=${provider.entitlementId} name='${provider.name}' " +
                            "reason=ambiguous_${match.stage} candidate=${match.candidate} " +
                            "collisions=${match.entries.joinToString("|") { "${it.providerId}:${it.providerName}/${it.displayName}" }}"
                    )
                    provider.copy(contentProviderId = null, isAmbiguous = true)
                }
                is DirectoryMatch.Unmatched -> {
                    if (directory.isNotEmpty() && !isLiveTvBundle(provider)) {
                        logDiag(
                            "stage=dir_lookup entId=${provider.entitlementId} name='${provider.name}' " +
                                "reason=no_match candidates=${match.candidates} dirCount=${directory.size}"
                        )
                    }
                    provider.copy(contentProviderId = null, isAmbiguous = false)
                }
            }
        }
        return deduplicateProviders(resolved)
    }

    private fun deduplicateProviders(resolved: List<OttProvider>): List<OttProvider> {
        val deduped = LinkedHashMap<String, OttProvider>()
        for (p in resolved) {
            val key = p.contentProviderId ?: "unresolved:${p.entitlementId}"
            val existing = deduped[key]
            if (existing == null || entitlementRank(p.entitlementStatus) > entitlementRank(existing.entitlementStatus)) {
                deduped[key] = p
            }
        }
        return deduped.values.toList()
    }

    private fun mergeDiscoveredProvider(into: MutableMap<String, OttProvider>, candidate: OttProvider) {
        val existing = into[candidate.entitlementId]
        if (existing == null || entitlementRank(candidate.entitlementStatus) > entitlementRank(existing.entitlementStatus)) {
            into[candidate.entitlementId] = candidate
        }
    }

    private fun entitlementRank(status: OttEntitlementStatus): Int = when (status) {
        OttEntitlementStatus.CONFIRMED_ACTIVE -> 4
        OttEntitlementStatus.ACCOUNT_PLAN_DETECTED -> 3
        OttEntitlementStatus.TOKEN_INFERRED -> 2
        OttEntitlementStatus.PURCHASABLE_OR_LEGACY -> 1
        OttEntitlementStatus.UNKNOWN -> 0
    }

    private sealed class DirectoryMatch {
        data class Resolved(val entry: OttDirectoryEntry) : DirectoryMatch()
        data class Ambiguous(
            val stage: String,
            val candidate: String,
            val entries: List<OttDirectoryEntry>,
        ) : DirectoryMatch()
        data class Unmatched(val candidates: List<String>) : DirectoryMatch()
    }

    private fun narrowByActiveMetadata(hits: List<OttDirectoryEntry>): List<OttDirectoryEntry> {
        val distinct = hits.distinctBy { it.providerId.trim() }
        if (distinct.size <= 1) return distinct
        val activeOnly = distinct.filter { it.isActive == true }
        return if (activeOnly.isNotEmpty() && distinct.any { it.isActive == false }) activeOnly else distinct
    }

    private fun findDirectoryMatch(
        provider: OttProvider,
        directory: List<OttDirectoryEntry>,
    ): DirectoryMatch {
        if (directory.isEmpty()) return DirectoryMatch.Unmatched(emptyList())

        // Never treat Z-prefixed entitlement IDs as catalogue directory IDs
        val explicitIds = buildList {
            provider.explicitProviderId?.trim()
                ?.takeIf { it.isNotEmpty() && !Z_ENTITLEMENT_ID_REGEX.matches(it) }
                ?.let(::add)
            val entId = provider.entitlementId.trim()
            if (entId.isNotEmpty() && entId.all(Char::isDigit)) add(entId)
        }.distinct()
        if (explicitIds.isNotEmpty()) {
            val idMatches = narrowByActiveMetadata(directory.filter { it.providerId.trim() in explicitIds })
            if (idMatches.size == 1) return DirectoryMatch.Resolved(idMatches.first())
            if (idMatches.size > 1) return DirectoryMatch.Ambiguous("explicit_id", explicitIds.joinToString(","), idMatches)
        }

        val primaryCandidates = providerNameCandidates(provider.name).distinct()
        val allCandidates = (listOf(provider.name) + provider.matchNames)
            .flatMap { providerNameCandidates(it) }
            .distinct()
        if (allCandidates.isEmpty()) return DirectoryMatch.Unmatched(emptyList())

        val exactByCandidate = allCandidates.mapNotNull { c ->
            val hits = narrowByActiveMetadata(
                directory.filter { entry ->
                    providerNameCandidates(entry.providerName).contains(c) ||
                        providerNameCandidates(entry.displayName).contains(c)
                }
            )
            if (hits.isEmpty()) null else c to hits
        }
        if (exactByCandidate.isNotEmpty()) {
            for ((c, hits) in exactByCandidate) {
                if (c in primaryCandidates && hits.size > 1) {
                    return DirectoryMatch.Ambiguous("exact_primary", c, hits)
                }
            }
            val uniqueHits = exactByCandidate.mapNotNull { (_, hits) -> if (hits.size == 1) hits.first() else null }
            val resolvedUnique = uniqueHits.distinctBy { it.providerId.trim() }
            if (resolvedUnique.size == 1) return DirectoryMatch.Resolved(resolvedUnique.first())
            val combinedHits = exactByCandidate.flatMap { it.second }.distinctBy { it.providerId.trim() }
            return DirectoryMatch.Ambiguous("exact", exactByCandidate.joinToString(",") { it.first }, combinedHits)
        }

        // Skip containment for unresolved Live TV bundles so e.g. "Sony Live Channels" cannot match "SonyLIV"
        if (isLiveTvBundle(provider)) return DirectoryMatch.Unmatched(allCandidates)

        for (c in allCandidates) {
            if (c.length < 4) continue
            var bestOverlap = 0
            val bestEntries = ArrayList<OttDirectoryEntry>()
            val bestIds = LinkedHashSet<String>()
            for (entry in directory) {
                val dirNames = providerNameCandidates(entry.providerName) + providerNameCandidates(entry.displayName)
                for (dirNorm in dirNames) {
                    if (dirNorm.length < 4) continue
                    if (!dirNorm.contains(c) && !c.contains(dirNorm)) continue
                    val overlap = minOf(c.length, dirNorm.length)
                    val entryId = entry.providerId.trim()
                    if (overlap > bestOverlap) {
                        bestOverlap = overlap
                        bestIds.clear()
                        bestEntries.clear()
                        bestIds.add(entryId)
                        bestEntries.add(entry)
                    } else if (overlap == bestOverlap) {
                        bestIds.add(entryId)
                        bestEntries.add(entry)
                    }
                }
            }
            val narrowed = narrowByActiveMetadata(bestEntries)
            if (narrowed.size > 1) return DirectoryMatch.Ambiguous("containment", c, narrowed)
            if (narrowed.size == 1) return DirectoryMatch.Resolved(narrowed.first())
        }
        return DirectoryMatch.Unmatched(allCandidates)
    }

    private fun lookupDirectoryEntry(
        provider: OttProvider,
        directory: List<OttDirectoryEntry>,
    ): OttDirectoryEntry? = when (val match = findDirectoryMatch(provider, directory)) {
        is DirectoryMatch.Resolved -> match.entry
        is DirectoryMatch.Ambiguous -> {
            logDiag(
                "stage=dir_lookup entId=${provider.entitlementId} name='${provider.name}' " +
                    "reason=ambiguous_${match.stage} candidate=${match.candidate} " +
                    "collisions=${match.entries.joinToString("|") { "${it.providerId}:${it.providerName}/${it.displayName}" }}"
            )
            null
        }
        is DirectoryMatch.Unmatched -> {
            if (directory.isNotEmpty() && !isLiveTvBundle(provider)) {
                logDiag(
                    "stage=dir_lookup entId=${provider.entitlementId} name='${provider.name}' " +
                        "reason=no_match candidates=${match.candidates} dirCount=${directory.size}"
                )
            }
            null
        }
    }

    private suspend fun disambiguateAmbiguousProviders(
        authCoordinator: AuthCoordinator,
        transport: HttpTransport,
        providers: List<OttProvider>,
        directory: List<OttDirectoryEntry>,
        nowMs: Long,
        cacheDir: File?,
    ): OttResult<List<OttProvider>> {
        var changed = false
        val updated = ArrayList<OttProvider>(providers.size)
        for (p in providers) {
            if (p.isResolved || p.isBrowsable || isNonContentEntitlement(p) || isLiveTvBundle(p)) {
                updated.add(p)
                continue
            }
            val match = findDirectoryMatch(p, directory)
            if (match !is DirectoryMatch.Ambiguous || match.entries.size !in 2..MAX_AMBIGUOUS_CANDIDATES) {
                updated.add(p)
                continue
            }
            data class ProbeResult(
                val entry: OttDirectoryEntry,
                val items: List<OttCatalogItem>,
                val playableCount: Int,
                val itemCount: Int,
                val hasFilters: Boolean,
                val transientError: Boolean,
            )
            val probes = ArrayList<ProbeResult>(match.entries.size)
            for (cand in match.entries) {
                val res = fetchCatalogPage(
                    authCoordinator = authCoordinator,
                    transport = transport,
                    contentProviderId = cand.providerId,
                    page = 0,
                    limit = 10,
                    nowMs = nowMs,
                    cacheDir = cacheDir,
                )
                when (res) {
                    is OttResult.Failure -> {
                        if (res.error is OttError.AuthExpired) return res
                        val transient = res.error is OttError.NetworkFailure ||
                            res.error is OttError.RateLimited ||
                            (res.error is OttError.UpstreamUnavailable && res.error.httpCode >= 500)
                        probes.add(ProbeResult(cand, emptyList(), playableCount = 0, itemCount = 0, hasFilters = cand.hasFilters, transientError = transient))
                    }
                    is OttResult.Success -> {
                        val items = res.data.items
                        val filterCount = if (cand.hasFilters) 1 else {
                            (fetchProviderFilters(authCoordinator, transport, cand.providerId, nowMs, cacheDir) as? OttResult.Success)?.data?.size ?: 0
                        }
                        probes.add(
                            ProbeResult(
                                entry = cand,
                                items = items,
                                playableCount = items.count { it.isDirectlyPlayable },
                                itemCount = items.size,
                                hasFilters = filterCount > 0,
                                transientError = false,
                            )
                        )
                    }
                }
            }
            val hasTransient = probes.any { it.transientError }
            val playable = probes.filter { it.playableCount > 0 }
            val nonEmpty = probes.filter { it.itemCount > 0 }
            val viable = if (playable.isNotEmpty()) playable else nonEmpty

            var resolvedPrimary: OttDirectoryEntry? = null
            var resolvedAdditional: List<OttDirectoryEntry> = emptyList()
            var candidateBrowsable: List<OttDirectoryEntry> = emptyList()
            var resolutionKind = "none"

            if (!hasTransient) {
                when {
                    viable.size == 1 -> {
                        resolvedPrimary = viable.single().entry
                        resolutionKind = "unique_viable"
                    }
                    viable.size >= 2 -> {
                        val allEquivalent = viable.drop(1).all { other ->
                            areEquivalentCatalogueSamples(viable.first().items, other.items)
                        }
                        if (allEquivalent) {
                            val best = viable.maxWithOrNull(
                                compareBy<ProbeResult> { it.hasFilters }
                                    .thenBy { it.playableCount }
                                    .thenBy { it.itemCount }
                            )!!.entry
                            resolvedPrimary = best
                            resolutionKind = "equivalent_alias"
                        } else if (match.stage == "explicit_id") {
                            resolvedPrimary = viable.first().entry
                            resolvedAdditional = viable.drop(1).map { it.entry }
                            resolutionKind = "verified_multi_catalogue"
                        } else {
                            candidateBrowsable = viable.map { it.entry }
                            resolutionKind = "ambiguous_browsable_candidates"
                        }
                    }
                }
            }
            logDiag(
                "stage=dir_disambiguate entId=${p.entitlementId} name='${p.name}' kind=$resolutionKind " +
                    "probes=[${probes.joinToString(",") { "${it.entry.providerId}:items=${it.itemCount}/playable=${it.playableCount}/filters=${it.hasFilters}/transient=${it.transientError}" }}] " +
                    "winner=${resolvedPrimary?.providerId ?: "none"} additional=${resolvedAdditional.map { it.providerId }} candidates=${candidateBrowsable.map { it.providerId }}"
            )
            if (resolvedPrimary != null) {
                changed = true
                updated.add(
                    p.copy(
                        contentProviderId = resolvedPrimary.providerId,
                        name = resolvedPrimary.displayName.takeIf { it.isNotBlank() } ?: p.name,
                        imageUrl = p.imageUrl ?: resolvedPrimary.imageUrl,
                        additionalContentProviderIds = resolvedAdditional.map { it.providerId },
                        candidateContentProviderIds = emptyList(),
                        isAmbiguous = false,
                    )
                )
            } else {
                if (candidateBrowsable.isNotEmpty()) changed = true
                updated.add(
                    p.copy(
                        candidateContentProviderIds = candidateBrowsable.map { it.providerId },
                        isAmbiguous = true,
                    )
                )
            }
        }
        return OttResult.Success(if (changed) deduplicateProviders(updated) else updated)
    }

    internal fun areEquivalentCatalogueSamples(
        first: List<OttCatalogItem>,
        second: List<OttCatalogItem>,
    ): Boolean {
        if (first.isEmpty() || second.isEmpty()) return false
        val firstIds = first.flatMapTo(HashSet()) { item ->
            listOfNotNull(item.externalId, item.contentId, item.channelId, item.id)
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }
        }
        val secondIds = second.flatMapTo(HashSet()) { item ->
            listOfNotNull(item.externalId, item.contentId, item.channelId, item.id)
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }
        }
        val minItemCount = minOf(first.size, second.size)
        if (firstIds.isNotEmpty() && secondIds.isNotEmpty()) {
            val idOverlap = firstIds.count { it in secondIds }
            if (idOverlap * 2 >= minItemCount) return true
        }
        val firstTitles = first.mapTo(HashSet()) { "${it.streamType.wireValue}:${it.title.trim().lowercase()}" }
        val secondTitles = second.mapTo(HashSet()) { "${it.streamType.wireValue}:${it.title.trim().lowercase()}" }
        val titleOverlap = firstTitles.count { it in secondTitles }
        return titleOverlap * 5 >= minOf(firstTitles.size, secondTitles.size) * 4
    }

    private fun topLevelKeys(rawJson: String): String =
        parseJsonObject(rawJson)?.keys?.take(8)?.joinToString(",") ?: "non-object"

    internal fun providerNameCandidates(raw: String): List<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        val withoutParens = trimmed.replace(Regex("\\([^)]*\\)"), " ")
        return listOf(normalizeProviderName(trimmed), normalizeProviderName(withoutParens))
            .filter { it.isNotEmpty() }
            .distinct()
    }

    internal fun normalizeProviderName(raw: String): String {
        val replaced = raw.lowercase().replace("+", "plus")
        return replaced.replace(Regex("[^a-z0-9]"), "")
    }

    @Suppress("UNCHECKED_CAST")
    internal fun parseFilterGroups(rawJson: String, targetProviderId: String): List<OttFilterGroup> {
        val root = parseJsonObject(rawJson) ?: return emptyList()
        val data = root.optObject("data", "Data") ?: root
        val providers = data.optArray("provider", "Provider") ?: return emptyList()

        for (elem in providers) {
            val p = elem as? Map<String, Any?> ?: continue
            val pid = p.optString("providerId", "provider_id")
            if (pid != null && !pid.equals(targetProviderId, ignoreCase = true)) continue
            val filtersArr = p.optArray("filters", "Filters") ?: continue
            val groups = ArrayList<OttFilterGroup>(filtersArr.size)
            for (fElem in filtersArr) {
                val f = fElem as? Map<String, Any?> ?: continue
                val name = f.optString("filterName", "filter_name") ?: continue
                val valsArr = f.optArray("values", "Values") ?: continue
                val vals = ArrayList<OttFilterValue>(valsArr.size)
                for (vElem in valsArr) {
                    val v = vElem as? Map<String, Any?> ?: continue
                    val key = v.optString("key", "Key") ?: continue
                    val label = firstNonBlank(v.optString("value", "Value"), key) ?: key
                    vals.add(OttFilterValue(key, label))
                }
                if (vals.isNotEmpty()) {
                    groups.add(OttFilterGroup(name, vals))
                }
            }
            return groups
        }
        return emptyList()
    }

    internal fun buildDefaultFallbackFilters(groups: List<OttFilterGroup>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (g in groups) {
            val lower = g.filterName.lowercase()
            if (lower.contains("genre") || lower.contains("type") || lower.contains("language")) {
                val first = g.values.firstOrNull { !it.key.equals("all", ignoreCase = true) }
                if (first != null) {
                    out[g.filterName] = first.key
                }
            }
        }
        return out
    }

    @Suppress("UNCHECKED_CAST")
    internal fun parseCatalogResponse(
        rawJson: String,
        providerId: String,
        page: Int,
        limit: Int,
    ): OttResult<OttCatalogPage> {
        val root = parseJsonObject(rawJson)
            ?: return OttResult.Failure(OttError.InvalidResponse("Malformed catalogue JSON"))

        val code = root.optIntVal("code", "Code", default = 200)
        val message = root.optString("message", "Message") ?: ""
        if (code == 204 || message.contains("page out of bounds", ignoreCase = true)) {
            return OttResult.Success(OttCatalogPage(providerId, page, limit, emptyList(), 0, hasMore = false))
        }

        val dataArray = root.optArray("data", "Data", "result")
            ?: root.optObject("data", "Data")?.optArray("items")
            ?: emptyList()

        val items = ArrayList<OttCatalogItem>(dataArray.size)
        val seen = HashSet<String>()
        var unsupportedCount = 0
        val normalizedProviderId = providerId.uppercase()

        for (elem in dataArray) {
            val obj = elem as? Map<String, Any?> ?: continue
            val mapped = mapCatalogItem(obj, normalizedProviderId) ?: continue
            if (!mapped.isSupported) {
                unsupportedCount++
                continue
            }
            val dedupeKey = "${mapped.streamType.wireValue}:${mapped.id}"
            if (seen.add(dedupeKey)) {
                items.add(mapped)
            }
        }

        val hasMore = dataArray.size >= limit
        return OttResult.Success(
            OttCatalogPage(
                providerId = normalizedProviderId,
                page = page,
                limit = limit,
                items = items,
                unsupportedCount = unsupportedCount,
                hasMore = hasMore,
            )
        )
    }

    private val globalSearchCache = object : LinkedHashMap<String, List<OttCatalogItem>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<OttCatalogItem>>?): Boolean =
            size > 16
    }

    private val globalSuggestCache = object : LinkedHashMap<String, List<String>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<String>>?): Boolean =
            size > 16
    }

    /** Tracks latest in-flight search/suggestion request so out-of-order responses are ignored. */
    internal class LatestToken {
        private val current = java.util.concurrent.atomic.AtomicLong(0L)
        fun next(): Long = current.incrementAndGet()
        fun isLatest(token: Long): Boolean = current.get() == token
    }

    /** Separates typing autocomplete from explicit global-search submission and invalidates stale replies. */
    internal class SearchFlow(
        private val fetchSuggestions: suspend (String) -> OttResult<List<String>> = { q -> searchSuggestions(q) },
        private val fetchGlobal: suspend (String, List<OttProvider>) -> OttResult<List<OttCatalogItem>> = { q, s -> searchGlobalCatalog(q, s) },
    ) {
        private val suggestToken = LatestToken()
        private val globalToken = LatestToken()

        fun cancelSuggestions() { suggestToken.next() }
        fun cancelGlobal() { globalToken.next() }

        suspend fun onTyping(query: String): OttResult<List<String>>? {
            val token = suggestToken.next()
            val result = fetchSuggestions(query)
            return if (suggestToken.isLatest(token)) result else null
        }

        suspend fun onSubmit(query: String, services: List<OttProvider>): OttResult<List<OttCatalogItem>>? {
            suggestToken.next()
            val token = globalToken.next()
            val result = fetchGlobal(query, services)
            return if (globalToken.isLatest(token)) result else null
        }
    }

    private val SEARCH_STRIP = Regex("[^\\p{L}\\p{M}\\p{N}]")

    /** Unicode-aware punctuation-insensitive normalizer for search queries and titles (preserves Indic scripts and combining marks). */
    internal fun normalizeSearchText(raw: String): String =
        java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFC)
            .lowercase(java.util.Locale.ROOT)
            .replace(SEARCH_STRIP, "")

    private fun searchTokens(query: String): List<String> =
        query.trim().split(Regex("\\s+")).map(::normalizeSearchText).filter { it.isNotEmpty() }

    private fun encodeQueryPart(raw: String): String =
        URLEncoder.encode(raw.trim(), "UTF-8").replace("+", "%20")

    private fun resolveOttBusinessType(raw: Map<String, Any?>): String {
        // API returns "bussinessType" (double 's'); also accept standard spellings and is_svod=1.
        val biz = firstNonBlank(
            raw.optString("bussinessType", "businessType"),
            raw.optString("business_type"),
        )?.lowercase().orEmpty()
        val isSvod = raw["is_svod"]?.toString()?.trim() == "1" || raw["is_svod"] == true
        return biz.ifEmpty { if (isSvod) "svod" else "" }
    }

    private fun searchErrorForCode(code: Int, retryAfterSeconds: Int?, label: String): OttError? = when {
        code == 429 -> OttError.RateLimited(retryAfterSeconds, "Rate limited")
        code >= 500 -> OttError.UpstreamUnavailable(code, "$label unavailable ($code)")
        else -> null
    }

    private fun searchHttpFailure(response: HttpResponse, label: String): OttResult.Failure =
        OttResult.Failure(
            searchErrorForCode(response.code, response.retryAfterSeconds, label)
                ?: OttError.UpstreamUnavailable(response.code, "$label unavailable (${response.code})")
        )

    private fun isAccountGenerationCurrent(gen: Long): Boolean =
        synchronized(cacheLock) { accountGeneration == gen }

    internal fun buildGlobalSearchUrl(query: String): String =
        "$GLOBAL_SEARCH_URL?query=${encodeQueryPart(query)}"

    internal fun buildSearchAutoUrl(query: String): String =
        "$GLOBAL_SEARCH_AUTO_URL?query=${encodeQueryPart(query)}"

    internal fun buildGlobalSearchHeaders(maturityRating: String = GLOBAL_SEARCH_MATURITY_RATING): Map<String, String> = mapOf(
        "Accept" to "application/json",
        "devicetype" to "web",
        "os" to "web",
        "m-rating" to maturityRating,
        "usergroup" to GLOBAL_SEARCH_USERGROUP,
    )

    internal fun matchProviderByName(rawProviderName: String?, services: List<OttProvider>): OttProvider? {
        val targets = rawProviderName?.let(::providerNameCandidates)?.toSet().orEmpty()
        if (targets.isEmpty()) return null
        return services.firstOrNull { p ->
            p.isBrowsable && (p.matchNames + p.name).flatMap(::providerNameCandidates).any { it in targets }
        }
    }

    internal fun parseGlobalSearchResponse(
        rawJson: String,
        query: String,
        services: List<OttProvider>,
        maxResults: Int = 100,
    ): OttResult<List<OttCatalogItem>> {
        val words = searchTokens(query)
        if (words.isEmpty()) return OttResult.Success(emptyList())
        val root = parseJsonObject(rawJson)
            ?: return OttResult.Failure(OttError.InvalidResponse("Malformed search JSON"))
        searchErrorForCode(root.optIntVal("code", "Code", default = 200), null, "Search service")
            ?.let { return OttResult.Failure(it) }
        val data = root.optObject("data", "Data") ?: return OttResult.Success(emptyList())

        val seen = HashSet<String>()
        val mapped = ArrayList<OttCatalogItem>()
        for ((sectionKey, defaultType) in listOf("movies" to "Movie", "shows" to "Show")) {
            val arr = data.optArray(sectionKey) ?: continue
            for (elem in arr) {
                val raw = elem as? Map<*, *> ?: continue
                @Suppress("UNCHECKED_CAST")
                val obj = raw as Map<String, Any?>
                val item = mapGlobalSearchItem(obj, defaultType, services) ?: continue
                val key = "${item.providerId.lowercase()}:${(item.contentId ?: item.id).lowercase()}"
                if (seen.add(key)) mapped.add(item)
            }
        }
        // Jio's search returns noisy fuzzy hits; require every query token in title/meta (punctuation-insensitive).
        val serviceNames = services.associate { (it.primaryBrowsableId ?: "").lowercase() to it.name }
        val (inTitle, others) = mapped.filter { i ->
            val hay = normalizeSearchText(
                (listOf(i.title, i.subtitle, i.description, i.language, serviceNames[i.providerId.lowercase()]) + i.genres + i.tags)
                    .filterNotNull().joinToString(" ")
            )
            words.all { it in hay }
        }.partition { i ->
            val t = normalizeSearchText(i.title)
            words.all { it in t }
        }
        return OttResult.Success((inTitle + others).take(maxResults))
    }

    private fun mapGlobalSearchItem(
        raw: Map<String, Any?>,
        defaultContentType: String,
        services: List<OttProvider>,
    ): OttCatalogItem? {
        val contentId = firstNonBlank(raw.optString("contentId", "content_id"), raw.optString("showId")) ?: return null
        val matched = matchProviderByName(raw.optString("provider"), services) ?: return null
        val providerId = matched.primaryBrowsableId ?: return null
        val title = plainText(firstNonBlank(raw.optString("clip_name", "showname", "name", "title")) ?: return null)
        val subCategoryId = firstNonBlank(raw.optString("sub_category_id", "subCategoryId"))
        val businessType = resolveOttBusinessType(raw)
        val streamType: OttStreamType
        val channelId: String?
        if (subCategoryId == null && (businessType == "svod" || businessType == "avod" || businessType.isEmpty())) {
            channelId = contentId
            streamType = OttStreamType.PROVIDER
        } else {
            channelId = null
            streamType = OttStreamType.VOD
        }

        val subtitle = raw.optString("subtitle")
        val subtitleParts = subtitle?.split("|")?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        val rawGenres = raw.optArray("genres")?.mapNotNull { (it as? String)?.trim()?.takeIf(String::isNotEmpty) }.orEmpty()
        val genres = rawGenres.ifEmpty {
            subtitleParts.firstOrNull()?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        }
        val yearFromDate = raw.optString("showdate")?.take(4)?.takeIf { it.length == 4 && it.all(Char::isDigit) }
        val yearFromSub = subtitleParts.lastOrNull()?.takeIf { it.length == 4 && it.all(Char::isDigit) }
        val durationSec = raw.optIntVal("duration", default = 0)
        val durationText = if (durationSec > 0) "${(durationSec / 60).coerceAtLeast(1)} min" else null
        val tags = raw.optArray("keywords")?.mapNotNull { (it as? String)?.trim()?.takeIf(String::isNotEmpty) }.orEmpty()

        return OttCatalogItem(
            id = contentId,
            title = title,
            subtitle = subtitle,
            description = firstNonBlank(raw.optString("description", "episode_desc")),
            imageUrl = normalizeImageUrl(firstNonBlank(raw.optString("clip_thumbnail", "image", "thumbnail"))),
            streamType = streamType,
            providerId = providerId,
            channelId = channelId,
            contentId = contentId,
            subCategoryId = subCategoryId,
            releaseYear = yearFromDate ?: yearFromSub,
            durationText = durationText,
            language = firstNonBlank(raw.optString("clip_language", "language")),
            genres = genres,
            contentRating = raw.optString("rating"),
            contentType = firstNonBlank(raw.optString("contentType")) ?: defaultContentType,
            tags = tags,
        )
    }

    internal suspend fun searchGlobalCatalog(
        query: String,
        services: List<OttProvider>,
        transport: HttpTransport = defaultTransport,
        maturityRating: String = GLOBAL_SEARCH_MATURITY_RATING,
    ): OttResult<List<OttCatalogItem>> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isEmpty() || services.isEmpty()) return@withContext OttResult.Success(emptyList())
        val gen = synchronized(cacheLock) { accountGeneration }
        val serviceKey = services.mapNotNull { it.primaryBrowsableId?.lowercase() }.sorted().joinToString(",")
        val cacheKey = "${normalizeSearchText(trimmed)}|$maturityRating|$serviceKey"
        synchronized(cacheLock) { globalSearchCache[cacheKey] }?.let { return@withContext OttResult.Success(it, fromCache = true) }
        val response = try {
            transport.get(buildGlobalSearchUrl(trimmed), buildGlobalSearchHeaders(maturityRating))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            return@withContext OttResult.Failure(OttError.NetworkFailure(t.message ?: "Search request failed"))
        }
        if (!isAccountGenerationCurrent(gen)) {
            return@withContext OttResult.Failure(OttError.AuthExpired("Account changed"))
        }
        if (response.code !in 200..299) return@withContext searchHttpFailure(response, "Search")
        val parsed = parseGlobalSearchResponse(response.body, trimmed, services)
        if (parsed is OttResult.Success) {
            synchronized(cacheLock) {
                if (accountGeneration != gen) return@withContext OttResult.Failure(OttError.AuthExpired("Account changed"))
                globalSearchCache[cacheKey] = parsed.data
            }
        }
        parsed
    }

    internal fun parseSearchSuggestionsResponse(
        rawJson: String,
        query: String,
        maxSuggestions: Int = 8,
    ): OttResult<List<String>> {
        val normQuery = normalizeSearchText(query)
        if (normQuery.isEmpty()) return OttResult.Success(emptyList())
        val words = searchTokens(query)
        val root = parseJsonObject(rawJson)
            ?: return OttResult.Failure(OttError.InvalidResponse("Malformed suggestion JSON"))
        searchErrorForCode(root.optIntVal("code", "Code", default = 200), null, "Suggestion service")
            ?.let { return OttResult.Failure(it) }
        val items = root.optObject("data", "Data")?.optArray("items") ?: return OttResult.Success(emptyList())

        val seen = HashSet<String>()
        val candidates = ArrayList<String>()
        for (elem in items) {
            val raw = elem as? Map<*, *> ?: continue
            @Suppress("UNCHECKED_CAST")
            val obj = raw as Map<String, Any?>
            // Keep only OTT entries; drop live TV channels and EPG programme hits.
            val biz = resolveOttBusinessType(obj)
            if (biz != "svod" && biz != "avod") continue
            val name = plainText(obj.optString("name")?.trim().orEmpty())
            if (name.isEmpty()) continue
            val norm = normalizeSearchText(name)
            if (norm.isEmpty() || !seen.add(norm)) continue
            candidates.add(name)
        }
        val (prefix, rest) = candidates.partition { normalizeSearchText(it).startsWith(normQuery) }
        val (tokenMatch, tail) = rest.partition { c ->
            val n = normalizeSearchText(c)
            words.all { it in n }
        }
        return OttResult.Success((prefix + tokenMatch + tail).take(maxSuggestions))
    }

    internal suspend fun searchSuggestions(
        query: String,
        transport: HttpTransport = defaultTransport,
        maturityRating: String = GLOBAL_SEARCH_MATURITY_RATING,
    ): OttResult<List<String>> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        // Single-character queries return hundreds of noisy channel/title hits from searchauto.
        if (trimmed.length < 2) return@withContext OttResult.Success(emptyList())
        val gen = synchronized(cacheLock) { accountGeneration }
        val cacheKey = "${normalizeSearchText(trimmed)}|$maturityRating"
        synchronized(cacheLock) { globalSuggestCache[cacheKey] }?.let { return@withContext OttResult.Success(it, fromCache = true) }
        val response = try {
            transport.get(buildSearchAutoUrl(trimmed), buildGlobalSearchHeaders(maturityRating))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            return@withContext OttResult.Failure(OttError.NetworkFailure(t.message ?: "Suggestion request failed"))
        }
        if (!isAccountGenerationCurrent(gen)) {
            return@withContext OttResult.Failure(OttError.AuthExpired("Account changed"))
        }
        if (response.code !in 200..299) return@withContext searchHttpFailure(response, "Suggestions")
        val parsed = parseSearchSuggestionsResponse(response.body, trimmed)
        if (parsed is OttResult.Success) {
            synchronized(cacheLock) {
                if (accountGeneration != gen) return@withContext OttResult.Failure(OttError.AuthExpired("Account changed"))
                globalSuggestCache[cacheKey] = parsed.data
            }
        }
        parsed
    }

    /** Lazy metadata enrichment for a single selected search result (never called per search row). */
    internal suspend fun enrichItemMetadata(
        item: OttCatalogItem,
        transport: HttpTransport = defaultTransport,
    ): OttCatalogItem = withContext(Dispatchers.IO) {
        val cid = item.contentId?.takeIf { it.isNotBlank() } ?: return@withContext item
        val response = try {
            transport.get("$METADATA_BASE_URL${encodeQueryPart(cid)}", buildGlobalSearchHeaders() + ("versioncode" to "296"))
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            return@withContext item
        }
        if (response.code !in 200..299) return@withContext item
        val root = parseJsonObject(response.body) ?: return@withContext item
        val durSec = root.optIntVal("totalDuration", default = 0)
        val genres = root.optArray("genres")?.mapNotNull { (it as? String)?.trim()?.takeIf(String::isNotEmpty) }.orEmpty()
        item.copy(
            description = firstNonBlank(root.optString("description"), item.description),
            releaseYear = firstNonBlank(root.optString("year"), item.releaseYear),
            durationText = if (durSec > 0) "${(durSec / 60).coerceAtLeast(1)} min" else item.durationText,
            contentRating = firstNonBlank(root.optString("maturityRating"), item.contentRating),
            language = firstNonBlank(root.optString("language"), item.language),
            genres = genres.ifEmpty { item.genres },
            landscapeImageUrl = normalizeImageUrl(root.optString("banner")) ?: item.landscapeImageUrl,
            imageUrl = item.imageUrl ?: normalizeImageUrl(root.optString("image")),
        )
    }

    /** Some services send "&apos;" for an apostrophe. */
    internal fun plainText(s: String): String = if ('&' !in s) s else ENTITY.replace(s) { m ->
        when (val e = m.groupValues[1].lowercase()) {
            "amp" -> "&"; "apos" -> "'"; "quot" -> "\""; "lt" -> "<"; "gt" -> ">"; "nbsp" -> " "
            else -> (if (e.startsWith("#x")) e.drop(2).toIntOrNull(16) else e.drop(1).toIntOrNull())?.takeIf { it in 1..0x10FFFF }
                ?.let { String(Character.toChars(it)) } ?: m.value
        }
    }
    private val ENTITY = Regex("&(amp|apos|quot|lt|gt|nbsp|#x[0-9a-f]{1,6}|#[0-9]{1,7});", RegexOption.IGNORE_CASE)

    private fun mapCatalogItem(raw: Map<String, Any?>, normalizedProviderId: String): OttCatalogItem? {
        val metadata = raw.optObject("metadata")
        val metaChannel = metadata?.optObject("channel")
        val metaContent = metadata?.optObject("content")
        val metaParent = metadata?.optObject("parent")

        var channelId = firstNonBlank(
            raw.optString("channel_id", "channelId"),
            metaChannel?.optString("channel_id", "channelId")
        )
        val contentId = firstNonBlank(
            raw.optString("content_id", "contentId"),
            metaContent?.optString("content_id", "contentId")
        )
        val subCategoryId = firstNonBlank(
            raw.optString("sub_category_id", "subCategoryId"),
            metaContent?.optString("sub_category_id", "subCategoryId")
        )
        var streamTypeRaw = raw.optString("stream_type", "streamType")?.lowercase() ?: ""
        val businessType = raw.optString("business_type", "businessType")?.lowercase() ?: ""

        val isProviderScopedChannel = channelId != null && channelId.equals(normalizedProviderId, ignoreCase = true)
        if (contentId != null && subCategoryId == null &&
            (businessType == "svod" || businessType == "avod" || isProviderScopedChannel)
        ) {
            channelId = contentId
            streamTypeRaw = "provider"
        }

        if (streamTypeRaw.isEmpty()) {
            streamTypeRaw = when {
                channelId != null -> "provider"
                contentId != null -> "vod"
                else -> ""
            }
        }

        val streamType = when {
            channelId == null && contentId == null -> return null
            streamTypeRaw == "provider" -> OttStreamType.PROVIDER
            streamTypeRaw == "vod" -> OttStreamType.VOD
            else -> OttStreamType.UNSUPPORTED
        }

        val itemId = firstNonBlank(raw.optString("id", "ID"), contentId, channelId) ?: return null

        val title = firstNonBlank(
            raw.optString("content_title", "name", "title", "display_name", "show_name"),
            metaParent?.optString("show_name"),
            metaContent?.optString("name", "title"),
            raw.optString("channel_name"),
            metaChannel?.optString("channel_name")
        ) ?: "Premium stream"

        val subtitle = firstNonBlank(
            raw.optString("genre", "category", "language", "type"),
            metaContent?.optString("genre"),
            metaChannel?.optString("language")
        )
        val description = firstNonBlank(
            raw.optString("content_description", "description", "short_description"),
            metaContent?.optString("description")
        )

        val rawImage = firstNonBlank(
            raw.optString("logoUrl"),
            raw.optObject("image")?.optString("portrait", "list", "square", "cover"),
            raw.optString("logo", "thumbnail", "poster", "poster_url"),
            metaChannel?.optObject("logo")?.optString("portrait"),
            metaChannel?.optString("logoUrl"),
            metaContent?.optString("thumbnail", "poster")
        )

        val rawLandscape = firstNonBlank(
            raw.optObject("image")?.optString("landscape", "cover", "banner", "backdrop"),
            raw.optString("landscape", "backdrop", "cover", "banner"),
            metaChannel?.optObject("logo")?.optString("landscape"),
            metaContent?.optString("landscape", "backdrop", "banner")
        )
        val rawYear = firstNonBlank(
            raw.optString("release_year", "releaseYear", "year"),
            metaContent?.optString("release_year", "releaseYear", "year"),
            raw.optString("release_date", "releaseDate")?.take(4)?.takeIf { it.length == 4 && it.all(Char::isDigit) }
        )
        val rawDuration = firstNonBlank(
            raw.optString("duration", "duration_min", "runtime"),
            metaContent?.optString("duration", "duration_min", "runtime", "content_duration")
        )
        val parsedAudioLanguages = parseOttAudioLanguages(raw, metaContent, metaChannel)
        val rawLanguage = firstNonBlank(
            raw.optString("language", "languages", "audio_language"),
            metaContent?.optString("language", "languages"),
            metaChannel?.optString("language"),
            parsedAudioLanguages.firstOrNull()?.label,
        )
        val rawGenres = firstNonBlank(
            raw.optString("genre", "genres", "sub_genre", "category"),
            metaContent?.optString("genre", "genres", "category")
        )
        val parsedGenres = rawGenres
            ?.split(',', '|', '/')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.distinct()
            ?: emptyList()
        val rawRating = firstNonBlank(
            raw.optString("maturity_rating", "maturityRating", "age_rating", "censor_rating", "certificate", "rating"),
            metaContent?.optString("maturity_rating", "age_rating", "rating")
        )
        val rawContentType = firstNonBlank(
            raw.optString("content_type", "contentType", "asset_type", "type"),
            metaContent?.optString("content_type", "contentType", "type"),
            if (firstNonBlank(raw.optString("show_name", "episode_no", "episode_number", "season_no"), metaParent?.optString("show_name")) != null) "show" else null
        )

        val rawExternalId = firstNonBlank(
            raw.optString("extId", "ext_id", "externalId", "external_id"),
            metaContent?.optString("extId", "ext_id", "externalId", "external_id"),
        )

        return OttCatalogItem(
            id = itemId,
            title = plainText(title),
            subtitle = subtitle,
            description = description?.let(::plainText),
            imageUrl = normalizeImageUrl(rawImage),
            streamType = streamType,
            providerId = normalizedProviderId,
            channelId = channelId,
            contentId = contentId,
            subCategoryId = subCategoryId,
            landscapeImageUrl = normalizeImageUrl(rawLandscape),
            releaseYear = rawYear,
            durationText = formatDurationText(rawDuration),
            language = rawLanguage,
            genres = parsedGenres,
            contentRating = rawRating,
            contentType = rawContentType,
            externalId = rawExternalId,
            audioLanguages = parsedAudioLanguages,
            tags = metaContent?.optArray("tag")?.mapNotNull { (it as? String)?.trim()?.takeIf(String::isNotEmpty) }?.take(6).orEmpty(),
        )
    }

    private val languageAliases = mapOf(
        "hi" to ("hi" to "Hindi"), "hin" to ("hi" to "Hindi"), "hindi" to ("hi" to "Hindi"),
        "en" to ("en" to "English"), "eng" to ("en" to "English"), "english" to ("en" to "English"),
        "ta" to ("ta" to "Tamil"), "tam" to ("ta" to "Tamil"), "tamil" to ("ta" to "Tamil"),
        "te" to ("te" to "Telugu"), "tel" to ("te" to "Telugu"), "telugu" to ("te" to "Telugu"),
        "bn" to ("bn" to "Bengali"), "ben" to ("bn" to "Bengali"), "bengali" to ("bn" to "Bengali"), "bangla" to ("bn" to "Bengali"),
        "mr" to ("mr" to "Marathi"), "mar" to ("mr" to "Marathi"), "marathi" to ("mr" to "Marathi"),
        "kn" to ("kn" to "Kannada"), "kan" to ("kn" to "Kannada"), "kannada" to ("kn" to "Kannada"),
        "ml" to ("ml" to "Malayalam"), "mal" to ("ml" to "Malayalam"), "malayalam" to ("ml" to "Malayalam"),
        "gu" to ("gu" to "Gujarati"), "guj" to ("gu" to "Gujarati"), "gujarati" to ("gu" to "Gujarati"),
        "pa" to ("pa" to "Punjabi"), "pan" to ("pa" to "Punjabi"), "punjabi" to ("pa" to "Punjabi"),
        "ur" to ("ur" to "Urdu"), "urd" to ("ur" to "Urdu"), "urdu" to ("ur" to "Urdu"),
        "or" to ("or" to "Odia"), "ori" to ("or" to "Odia"), "odia" to ("or" to "Odia"), "oriya" to ("or" to "Odia"),
        "as" to ("as" to "Assamese"), "asm" to ("as" to "Assamese"), "assamese" to ("as" to "Assamese"),
        "bho" to ("bho" to "Bhojpuri"), "bhojpuri" to ("bho" to "Bhojpuri"),
    )

    internal fun normalizeOttLanguage(rawValue: String): Pair<String, String>? {
        val cleaned = rawValue.replace(Regex("""\(.*?\)"""), "").trim()
        if (cleaned.isEmpty()) return null
        val key = cleaned.lowercase(java.util.Locale.ROOT).substringBefore('-').substringBefore('_')
        languageAliases[key]?.let { return it }
        val display = if (cleaned.length <= 3) cleaned.uppercase(java.util.Locale.ROOT)
        else cleaned.replaceFirstChar { it.titlecase(java.util.Locale.ROOT) }
        return key to display
    }

    internal fun parseOttAudioLanguages(
        raw: Map<String, Any?>?,
        metaContent: Map<String, Any?>?,
        metaChannel: Map<String, Any?>?,
    ): List<OttAudioLanguage> {
        val byCode = linkedMapOf<String, OttAudioLanguage>()
        fun record(value: String, isOriginal: Boolean) {
            val markedOriginal = isOriginal || value.contains("original", ignoreCase = true)
            val norm = normalizeOttLanguage(value) ?: return
            val existing = byCode[norm.first]
            if (existing == null) {
                byCode[norm.first] = OttAudioLanguage(norm.first, norm.second, markedOriginal, 1)
            } else {
                byCode[norm.first] = existing.copy(
                    isOriginal = existing.isOriginal || markedOriginal,
                    trackCount = existing.trackCount + 1,
                )
            }
        }
        fun collectFrom(obj: Map<String, Any?>?, keys: List<String>) {
            if (obj == null) return
            for (k in keys) {
                val arr = obj.optArray(k)
                if (arr != null) {
                    for (entry in arr) {
                        when (entry) {
                            is String -> entry.split(',', '|', '/').forEach { record(it, false) }
                            is Map<*, *> -> {
                                @Suppress("UNCHECKED_CAST")
                                val m = entry as Map<String, Any?>
                                val name = firstNonBlank(
                                    m.optString("name", "label", "display_name", "language", "code", "lang")
                                ) ?: continue
                                val orig = m.optString("isOriginal", "is_original", "original")
                                    ?.equals("true", ignoreCase = true) == true ||
                                    m.optString("role", "type")?.equals("original", ignoreCase = true) == true
                                record(name, orig)
                            }
                        }
                    }
                    continue
                }
                obj.optString(k)?.split(',', '|', '/')?.forEach { record(it, false) }
            }
        }
        val audioKeys = listOf("audio_languages", "audioLanguages", "languages", "audio_language", "audioLanguage", "language")
        collectFrom(raw, audioKeys)
        if (byCode.isEmpty()) collectFrom(metaContent, audioKeys)
        if (byCode.isEmpty()) collectFrom(metaChannel, listOf("language"))
        return byCode.values.toList()
    }

    fun normalizeMedia3AudioLanguages(codes: List<String>): List<OttAudioLanguage> =
        codes.mapNotNull { normalizeOttLanguage(it) }
            .groupBy { it.first }
            .map { (code, pairs) -> OttAudioLanguage(code, pairs.first().second, isOriginal = false, trackCount = pairs.size) }

    internal data class MetadataLanguageInfo(
        val language: String?,
        val isPartnerDeepLink: Boolean,
    )

    private val metadataLangCache = object : LinkedHashMap<String, MetadataLanguageInfo>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MetadataLanguageInfo>?): Boolean = size > 64
    }

    internal fun cachedMetadataLanguage(contentId: String?): MetadataLanguageInfo? {
        val cid = contentId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return synchronized(cacheLock) { metadataLangCache[cid] }
    }

    /** Lazy, cached, in-flight-deduplicated fetch of public title metadata for scalar primary language and partner-deeplink classification. */
    internal suspend fun fetchMetadataLanguage(
        contentId: String?,
        transport: HttpTransport = defaultTransport,
    ): MetadataLanguageInfo? = withContext(Dispatchers.IO) {
        val cid = contentId?.trim()?.takeIf { it.isNotEmpty() } ?: return@withContext null
        synchronized(cacheLock) { metadataLangCache[cid] }?.let { return@withContext it }
        val gen = synchronized(cacheLock) { accountGeneration }
        val res = deduplicateInFlight(gen, "meta_lang:$cid") {
            val encoded = URLEncoder.encode(cid, "UTF-8").replace("+", "%20")
            val headers = mapOf(
                "Accept" to "application/json",
                "devicetype" to "web",
                "os" to "web",
                "versioncode" to "296",
            )
            val response = try {
                transport.get("$METADATA_BASE_URL$encoded", headers)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                return@deduplicateInFlight OttResult.Failure(OttError.NetworkFailure("Metadata request failed"))
            }
            if (response.code !in 200..299) {
                return@deduplicateInFlight OttResult.Failure(OttError.UpstreamUnavailable(response.code, "Metadata unavailable"))
            }
            val root = parseJsonObject(response.body)
                ?: return@deduplicateInFlight OttResult.Failure(OttError.InvalidResponse("Malformed metadata JSON"))
            val rawLang = root.optString("language")?.trim()?.takeIf { it.isNotEmpty() }
            val info = MetadataLanguageInfo(
                language = rawLang?.let { normalizeOttLanguage(it)?.second ?: it },
                isPartnerDeepLink = root.optString("playbackType").equals("deeplink", ignoreCase = true),
            )
            synchronized(cacheLock) {
                if (accountGeneration == gen) metadataLangCache[cid] = info
            }
            OttResult.Success(info)
        }
        (res as? OttResult.Success)?.data
    }

    internal fun buildCatalogUrl(
        providerId: String,
        page: Int,
        limit: Int,
        filters: Map<String, String>,
    ): String {
        val sb = StringBuilder()
            .append(CATALOG_BASE_URL)
            .append("/")
            .append(URLEncoder.encode(providerId, "UTF-8"))
            .append("?page=").append(page)
            .append("&limit=").append(limit)
        filters.entries.sortedBy { it.key }.forEach { (k, v) ->
            if (v.isNotBlank() && !v.equals("all", ignoreCase = true)) {
                sb.append("&")
                    .append(URLEncoder.encode(k, "UTF-8"))
                    .append("=")
                    .append(URLEncoder.encode(v, "UTF-8"))
            }
        }
        return sb.toString()
    }

    /** Jio's stand-in for a missing picture, a red JioTV logo (all its free news videos). The title says more. */
    private const val NO_PICTURE = "119b60d39e71be3757f102ed93370edd"

    internal fun normalizeImageUrl(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || NO_PICTURE in trimmed) return null
        val absolute = when {
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            else -> IMAGE_BASE_URL + trimmed.trimStart('/')
        }
        return if (absolute.contains("?")) absolute else "$absolute?width=480&optimize=high"
    }

    internal fun isNonContentEntitlement(provider: OttProvider): Boolean {
        val candidates = (provider.matchNames + provider.name).map { normalizeProviderName(it) }
        return candidates.any { it in NON_CONTENT_ENTITLEMENTS }
    }

    internal fun isLiveTvBundle(provider: OttProvider): Boolean {
        if (provider.isLiveTvMetadata) return true
        val normalized = (provider.matchNames + provider.name).flatMap { providerNameCandidates(it) }.distinct()
        return normalized.any { norm ->
            norm in LIVE_TV_BUNDLE_EXACT || LIVE_TV_BUNDLE_SUFFIXES.any { norm.endsWith(it) }
        }
    }

    suspend fun resolvePlayback(
        context: Context,
        item: OttCatalogItem,
        timeoutMs: Long = RESOLUTION_ATTEMPT_TIMEOUT_MS,
    ): OttResult<OttPlaybackResult> {
        val end = safeElapsedMs() + timeoutMs
        // Some services may be on another of the user's Jio numbers: the login chosen for it, else each that has it.
        return OttLogins.playWithLogins(OttLogins.orderFor(context, item.providerId), item.providerId) { login ->
            val left = (end - safeElapsedMs()).coerceIn(1L, timeoutMs)
            if (login == OttLogins.MAIN) resolvePlayback(androidAuthCoordinator(context), defaultTransport, item, timeoutMs = left)
            else resolvePlayback(OttLogins.coordinator(context, login), defaultTransport, item, timeoutMs = left, isMain = false)
        }
    }

    /** The services on another login's plan. Jio's directory and catalogues are the same for all: read with the main login. */
    internal suspend fun servicesOf(context: Context, login: AuthCoordinator): OttResult<List<OttProvider>> =
        servicesOf(login, androidAuthCoordinator(context), defaultTransport, cacheDir = diskCacheDir(context))

    internal suspend fun servicesOf(
        login: AuthCoordinator, main: AuthCoordinator, transport: HttpTransport,
        nowMs: Long = JioClock.nowMs(), cacheDir: File? = null,
    ): OttResult<List<OttProvider>> {
        val found = LinkedHashMap<String, OttProvider>()
        val active = executeGetWithAuth(login, transport, ACTIVE_PLANS_URL, ::buildActivePlansHeaders)
        if (active is OttResult.Failure) return active
        extractProvidersFromPlansJson((active as OttResult.Success).data.body, OttEntitlementStatus.CONFIRMED_ACTIVE).forEach { mergeDiscoveredProvider(found, it) }
        (executeGetWithAuth(login, transport, LEGACY_PLANS_URL, ::buildLegacyPlansHeaders) as? OttResult.Success)
            ?.let { extractProvidersFromPlansJson(it.data.body, OttEntitlementStatus.PURCHASABLE_OR_LEGACY) }?.forEach { mergeDiscoveredProvider(found, it) }
        if (found.isEmpty()) login.currentAuth()?.let { extractProvidersFromJwtToken(it.authToken) }?.forEach { mergeDiscoveredProvider(found, it) }
        if (found.isEmpty()) return OttResult.Success(emptyList())
        val mainAuth = main.currentAuth() ?: return OttResult.Failure(OttError.AuthExpired("Authentication required"))
        val key = accountKeyFor(mainAuth)
        ensureAccountScope(key, cacheDir)
        val directory = when (val d = fetchProviderDirectory(main, transport, key, nowMs, cacheDir)) {
            is OttResult.Failure -> return d
            is OttResult.Success -> d.data
        }
        val resolved = resolveAndDeduplicateProviders(found.values.toList(), directory)
        val all = (disambiguateAmbiguousProviders(main, transport, resolved, directory, nowMs, cacheDir) as? OttResult.Success)?.data ?: resolved
        return OttResult.Success(all.filter { it.isBrowsable })
    }

    internal suspend fun resolvePlayback(
        authCoordinator: AuthCoordinator,
        transport: HttpTransport,
        item: OttCatalogItem,
        nowMillis: Long = JioClock.nowMs(),
        timeoutMs: Long = RESOLUTION_ATTEMPT_TIMEOUT_MS,
        /** False for an extra OTT login: the caches belong to the main one and stay as they are. */
        isMain: Boolean = true,
    ): OttResult<OttPlaybackResult> {
        val reqId = "ott-${playbackReqSeq.incrementAndGet()}"
        val startMs = safeElapsedMs()
        logPerf(reqId, "resolve_enter", startMs, "type=${item.streamType.wireValue}")

        if (!item.isDirectlyPlayable) {
            logPerf(reqId, "resolve_failure", startMs, "error=UnsupportedContent")
            return OttResult.Failure(
                OttError.UnsupportedContent("This item cannot be played directly because required playback identifiers are missing.")
            )
        }

        return try {
            val timed: OttResult<OttPlaybackResult>? = kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
                logPerf(reqId, "auth_start", startMs)
                val auth = authCoordinator.currentAuth()
                logPerf(reqId, "auth_done", startMs, "ok=${auth != null}")
                if (auth == null) {
                    logPerf(reqId, "resolve_failure", startMs, "error=AuthExpired")
                    return@withTimeoutOrNull OttResult.Failure(OttError.AuthExpired("Authentication required"))
                }

                logPerf(reqId, "account_scope_start", startMs)
                val accountKey = accountKeyFor(auth)
                val gen = if (isMain) ensureAccountScope(accountKey) else 0L
                logPerf(reqId, "account_scope_done", startMs, "gen=$gen")

                val opKey = (if (isMain) "" else "$accountKey:") + "playback:${item.streamType.wireValue}:${item.id}:${item.channelId}:${item.contentId}"
                deduplicateInFlight(gen, opKey, reqId = reqId, startMs = startMs) {
                    val sdfTime = java.text.SimpleDateFormat("yyyyMMdd'T'HHmmss", java.util.Locale.US).apply {
                        timeZone = java.util.TimeZone.getTimeZone("UTC")
                    }
                    val sdfDate = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).apply {
                        timeZone = java.util.TimeZone.getTimeZone("UTC")
                    }
                    val nowDate = java.util.Date(nowMillis)
                    val formBody = buildPlaybackFormBody(item, sdfTime.format(nowDate), sdfDate.format(nowDate))

                    logPerf(reqId, "http_request_start", startMs)
                    val res = executeWithAuth(authCoordinator, { a -> buildPlaybackHeaders(a, item) }) { headers ->
                        transport.postForm(PLAYBACK_URL, headers, formBody)
                    }
                    when (res) {
                        is OttResult.Failure -> {
                            logPerf(reqId, "http_response_received", startMs, "ok=false provider=${item.providerId} error=${res.error::class.simpleName}")
                            val mapped = when {
                                res.error is OttError.UpstreamUnavailable && res.error.httpCode == 403 ->
                                    OttError.SubscriptionDenied("Active subscription required for this content", 403)
                                res.error is OttError.UpstreamUnavailable && (res.error.httpCode == 404 || res.error.httpCode == 410) ->
                                    OttError.ContentUnavailable("Content is unavailable", res.error.httpCode)
                                else -> res.error
                            }
                            val errHttp = when (mapped) {
                                is OttError.SubscriptionDenied -> mapped.httpCode
                                is OttError.ContentUnavailable -> mapped.httpCode ?: -1
                                is OttError.UpstreamUnavailable -> mapped.httpCode
                                is OttError.RateLimited -> 429
                                else -> -1
                            }
                            val elapsed = (safeElapsedMs() - startMs).coerceAtLeast(0L)
                            logDiag(
                                "stage=playback_resolve providerId=${item.providerId} itemId=${item.id} " +
                                    "contentId=${item.contentId.orEmpty()} channelId=${item.channelId.orEmpty()} " +
                                    "streamType=${item.streamType.wireValue} http=$errHttp outcome=http_error " +
                                    "error=${mapped::class.simpleName} elapsedMs=$elapsed"
                            )
                            logPerf(reqId, "resolve_failure", startMs, "provider=${item.providerId} http=$errHttp error=${mapped::class.simpleName}")
                            OttResult.Failure(mapped)
                        }
                        is OttResult.Success -> {
                            if (isMain && !isGenerationCurrent(accountKey, gen)) {
                                return@deduplicateInFlight OttResult.Failure(OttError.AuthExpired("Account changed"))
                            }
                            logPerf(reqId, "http_response_received", startMs, "ok=true provider=${item.providerId} code=${res.data.code}")
                            val outcome = parsePlaybackOutcome(res.data.body, auth, item.streamType == OttStreamType.VOD)
                            val parsed = outcomeToResult(outcome)
                            logPerf(reqId, "response_parse_done", startMs, "ok=${parsed is OttResult.Success}")
                            val elapsed = (safeElapsedMs() - startMs).coerceAtLeast(0L)
                            when (parsed) {
                                is OttResult.Success -> {
                                    val sd = parsed.data.streamData
                                    val schema = describePlaybackSchema(res.data.body)
                                    val streamQKeys = describeQueryParamNames(sd.streamUrl)
                                    val licQKeys = describeQueryParamNames(sd.licenseUrl)
                                    val partnerFields = parsed.data.partnerAuthFields.joinToString(",").ifEmpty { "none" }
                                    val drmCfgType = if (parsed.data.hasDrm) "widevine_custom" else "none"
                                    val licHdrKeys = sd.licenseHeaders.keys.sorted().joinToString(",").ifEmpty { "none" }
                                    val extraDiag = describeExtraPlaybackMetadata(res.data.body)
                                    logDiag(
                                        "stage=playback_resolve providerId=${item.providerId} itemId=${item.id} " +
                                            "contentId=${item.contentId.orEmpty()} channelId=${item.channelId.orEmpty()} " +
                                            "streamType=${item.streamType.wireValue} http=${res.data.code} outcome=direct_media " +
                                            "format=${parsed.data.formatLabel} hasDrm=${parsed.data.hasDrm} " +
                                            "drmScheme=${parsed.data.drmScheme.orEmpty()} drmConfig=$drmCfgType " +
                                            "tokenExp=${parsed.data.tokenExpiryEpochSec} " +
                                            "streamHost=${safeHost(sd.streamUrl)} licenseHost=${safeHost(sd.licenseUrl)} " +
                                            "streamQKeys=[$streamQKeys] licQKeys=[$licQKeys] " +
                                            "streamUrlMod=${parsed.data.streamUrlModified} licUrlMod=${parsed.data.licenseUrlModified} " +
                                            "partnerAuthFields=[$partnerFields] licHeaderKeys=[$licHdrKeys] " +
                                            "licCreds=${sd.licenseHeaders.containsKey("accesstoken")} elapsedMs=$elapsed $extraDiag $schema"
                                    )
                                    logPerf(
                                        reqId,
                                        "resolve_success",
                                        startMs,
                                        "provider=${item.providerId} format=${parsed.data.formatLabel} hasDrm=${parsed.data.hasDrm} " +
                                            "drmConfig=$drmCfgType streamHost=${safeHost(sd.streamUrl)} licenseHost=${safeHost(sd.licenseUrl)} " +
                                            "streamQKeys=[$streamQKeys] licQKeys=[$licQKeys] " +
                                            "streamUrlMod=${parsed.data.streamUrlModified} licUrlMod=${parsed.data.licenseUrlModified}",
                                    )
                                }
                                is OttResult.Failure -> {
                                    val schema = describePlaybackSchema(res.data.body)
                                    val extraDiag = describeExtraPlaybackMetadata(res.data.body)
                                    val deepMeta = if (outcome is OttPlaybackResolution.PartnerDeepLink) {
                                        " deepScheme=${outcome.scheme.orEmpty()} deepHost=${outcome.host.orEmpty()} hasNative=${outcome.hasNativeDeepLink}"
                                    } else ""
                                    logDiag(
                                        "stage=playback_resolve providerId=${item.providerId} itemId=${item.id} " +
                                            "contentId=${item.contentId.orEmpty()} channelId=${item.channelId.orEmpty()} " +
                                            "streamType=${item.streamType.wireValue} http=${res.data.code} outcome=${outcome::class.simpleName} " +
                                            "error=${parsed.error::class.simpleName} elapsedMs=$elapsed$deepMeta $extraDiag $schema"
                                    )
                                    logPerf(
                                        reqId,
                                        "resolve_failure",
                                        startMs,
                                        "provider=${item.providerId} http=${res.data.code} outcome=${outcome::class.simpleName} error=${parsed.error::class.simpleName}$deepMeta $schema",
                                    )
                                }
                            }
                            parsed
                        }
                    }
                }
            }
            if (timed == null) {
                logPerf(reqId, "resolve_timeout", startMs, "timeoutMs=$timeoutMs")
                logPerf(reqId, "resolve_failure", startMs, "error=Timeout")
                OttResult.Failure(OttError.NetworkFailure("Playback URL resolution timed out"))
            } else {
                timed
            }
        } catch (ce: CancellationException) {
            logPerf(reqId, "resolve_cancelled", startMs)
            throw ce
        }
    }

    internal fun buildPlaybackFormBody(
        item: OttCatalogItem,
        beginUtc: String,
        srnoDate: String,
    ): String {
        val params = LinkedHashMap<String, String>()
        params["stream_type"] = item.streamType.wireValue
        params["begin"] = beginUtc
        params["srno"] = srnoDate
        if (item.streamType == OttStreamType.PROVIDER) {
            // Provider streams expect channel_id only; adding provider_id fails upstream.
            params["channel_id"] = item.channelId.orEmpty()
        } else {
            params["provider_id"] = item.providerId
            params["sub_category_id"] = item.subCategoryId.orEmpty()
            params["content_id"] = item.contentId.orEmpty()
        }
        return params.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
    }

    private fun outcomeToResult(outcome: OttPlaybackResolution): OttResult<OttPlaybackResult> = when (outcome) {
        is OttPlaybackResolution.DirectMedia -> OttResult.Success(outcome.playback)
        is OttPlaybackResolution.PartnerDeepLink -> OttResult.Failure(
            OttError.PartnerAppRequired(
                scheme = outcome.scheme,
                host = outcome.host,
                hasNativeDeepLink = outcome.hasNativeDeepLink,
                message = outcome.message,
                nativeDeepLinkUrl = outcome.nativeDeepLinkUrl,
                deepLinkUrl = outcome.deepLinkUrl,
            )
        )
        is OttPlaybackResolution.EntitlementDenied -> OttResult.Failure(
            OttError.SubscriptionDenied(outcome.message, outcome.httpCode)
        )
        is OttPlaybackResolution.ContentUnavailable -> OttResult.Failure(
            OttError.ContentUnavailable(outcome.message, outcome.httpCode)
        )
        is OttPlaybackResolution.UnsupportedFormat -> OttResult.Failure(
            OttError.UnsupportedContent(outcome.message, isUnrecognizedResponse = false)
        )
        is OttPlaybackResolution.UnknownSchema -> OttResult.Failure(
            OttError.UnsupportedContent(outcome.message, isUnrecognizedResponse = true)
        )
        is OttPlaybackResolution.TransientFailure -> OttResult.Failure(
            OttError.UpstreamUnavailable(outcome.httpCode ?: 503, outcome.message)
        )
    }

    internal fun parsePlaybackOutcome(
        rawJson: String,
        auth: JioApiClient.AuthData,
        isVod: Boolean,
    ): OttPlaybackResolution {
        val root = parseJsonObject(rawJson)
            ?: return OttPlaybackResolution.UnknownSchema("Malformed playback JSON", "schema=non_object")

        val code = root.optIntVal("code", "Code", default = 200)
        if (code == 403 || code == 401) {
            return OttPlaybackResolution.EntitlementDenied(
                "Active subscription required for this content",
                if (code == 401) 401 else 403,
            )
        }

        val bitratesObj = root.optObject("bitrates")
        val m3u8Obj = root.optObject("m3u8")
        val mpdObj = root.optObject("mpd")
        val mpdBitratesObj = mpdObj?.optObject("bitrates")

        val bitratesAuto = bitratesObj?.optString("auto")
        val topResult = root.optString("result")
        val m3u8Auto = m3u8Obj?.optString("auto")
        val mpdResult = mpdObj?.optString("result")
        val mpdAuto = firstNonBlank(mpdBitratesObj?.optString("auto"), mpdObj?.optString("auto"), mpdResult)
        val licenseRaw = firstNonBlank(root.optString("keyUrl"), mpdObj?.optString("key"))
        val deepLinkRaw = root.optString("deepLinkUrl")
        val nativeDeepLinkRaw = root.optString("nativeDeepLinkUrl")

        val hasDrmStream = !mpdAuto.isNullOrBlank() && !licenseRaw.isNullOrBlank()
        val chosenRawUrl = if (hasDrmStream) {
            mpdAuto
        } else {
            firstNonBlank(bitratesAuto, topResult, m3u8Auto, mpdAuto)
        }

        // Only without a stream: a reply that has one may still mention the subscription it belongs to.
        if (chosenRawUrl == null && isSubscriptionDenialBody(rawJson)) {
            return OttPlaybackResolution.EntitlementDenied("Active subscription required for this content", 403)
        }

        if (chosenRawUrl != null) {
            val isSameAsNonStreamField = chosenRawUrl == deepLinkRaw || chosenRawUrl == nativeDeepLinkRaw || chosenRawUrl == licenseRaw
            if (isSameAsNonStreamField || !isHttpOrHttpsUrl(chosenRawUrl)) {
                return OttPlaybackResolution.UnsupportedFormat("Returned stream URL is not a supported HTTP media format")
            }

            val hdneaSourceUrl = listOfNotNull(bitratesAuto, topResult, m3u8Auto, mpdAuto)
                .firstOrNull { extractHdneaParam(it) != null }
            val hdnea = hdneaSourceUrl?.let { extractHdneaParam(it) } ?: ""

            val (_, chosenHost) = extractSafeSchemeAndHost(chosenRawUrl)
            val (_, hdneaSourceHost) = hdneaSourceUrl?.let { extractSafeSchemeAndHost(it) } ?: (null to null)
            val canAppendStreamHdnea = hdnea.isNotEmpty() && (
                isTrustedJioCredentialHost(chosenRawUrl) ||
                    (chosenHost != null && chosenHost == hdneaSourceHost)
                )
            val finalUrl = if (canAppendStreamHdnea) appendHdneaIfMissing(chosenRawUrl, hdnea) else chosenRawUrl

            val (_, streamHost) = extractSafeSchemeAndHost(finalUrl)
            val (_, rawLicenseHost) = if (!licenseRaw.isNullOrBlank()) extractSafeSchemeAndHost(licenseRaw) else (null to null)
            val canAppendLicenseHdnea = hdnea.isNotEmpty() && !licenseRaw.isNullOrBlank() && (
                isTrustedJioCredentialHost(licenseRaw) ||
                    (rawLicenseHost != null && rawLicenseHost == streamHost)
                )
            val finalLicense = when {
                licenseRaw.isNullOrBlank() -> ""
                canAppendLicenseHdnea -> appendHdneaIfMissing(licenseRaw, hdnea)
                else -> licenseRaw
            }
            val isMpd = hasDrmStream || finalUrl.contains(".mpd", ignoreCase = true)
            val tokenExpirySec = if (hdnea.isNotEmpty()) JioApiClient.extractTokenExpiryEpochSec(hdnea) else 0L

            val apiStreamHeaders = extractApiHeaderMap(root, "streamHeaders", "headers")
            val apiLicenseHeaders = extractApiHeaderMap(root, "drmHeaders", "licenseHeaders", "keyHeaders")
                .ifEmpty { mpdObj?.let { extractApiHeaderMap(it, "drmHeaders", "licenseHeaders", "keyHeaders") } ?: emptyMap() }
            val nvAuth = firstNonBlank(
                root.optString("nvAuthorizations", "nv-authorizations"),
                mpdObj?.optString("nvAuthorizations", "nv-authorizations"),
            )
            val nagraLicenseHeaders = if (!nvAuth.isNullOrBlank() && finalLicense.isNotBlank()) {
                mapOf("nv-authorizations" to nvAuth)
            } else {
                emptyMap()
            }
            val partnerAuthFields = detectPartnerAuthFieldNames(root, mpdObj)

            val streamHeaders = filterScopedRequestHeaders(finalUrl, apiStreamHeaders, hdneaSourceHost) +
                buildScopedStreamHeaders(finalUrl, hdnea, hdneaSourceHost)
            val licenseSourceHost = extractHost(finalUrl)
            val licenseHeaders = filterScopedRequestHeaders(finalLicense, apiLicenseHeaders + nagraLicenseHeaders, licenseSourceHost) +
                buildScopedLicenseHeaders(finalLicense, auth, hdnea, finalUrl)

            val streamData = JioApiClient.StreamData(
                streamUrl = finalUrl,
                licenseUrl = finalLicense,
                isMpd = isMpd,
                headers = streamHeaders,
                licenseHeaders = licenseHeaders,
            )
            return OttPlaybackResolution.DirectMedia(
                OttPlaybackResult(
                    streamData = streamData,
                    isVod = isVod,
                    formatLabel = if (isMpd) "DASH" else "HLS",
                    hasDrm = hasDrmStream,
                    tokenExpiryEpochSec = tokenExpirySec,
                    drmScheme = if (hasDrmStream) "widevine" else null,
                    streamUrlModified = finalUrl != chosenRawUrl,
                    licenseUrlModified = !licenseRaw.isNullOrBlank() && finalLicense != licenseRaw,
                    partnerAuthFields = partnerAuthFields,
                )
            )
        }

        val primaryDeepLink = firstNonBlank(nativeDeepLinkRaw, deepLinkRaw)
        if (primaryDeepLink != null) {
            val (scheme, host) = extractSafeSchemeAndHost(primaryDeepLink)
            // Jio uses algorithm 10 for ZEE5. Other partner errors keep no launch URI.
            val zee5 = root.optIntVal("algoNumber") == 10
            val safeNative = nativeDeepLinkRaw?.trim()?.takeIf { zee5 && isValidZee5DeepLink(it) }
            val safeDeep = deepLinkRaw?.trim()?.takeIf { zee5 && isValidZee5DeepLink(it) }
            return OttPlaybackResolution.PartnerDeepLink(
                scheme = scheme,
                host = host,
                hasNativeDeepLink = !nativeDeepLinkRaw.isNullOrBlank(),
                message = "This title requires its official partner app",
                nativeDeepLinkUrl = safeNative,
                deepLinkUrl = safeDeep,
            )
        }

        return when {
            code == 404 || code == 410 -> OttPlaybackResolution.ContentUnavailable("Content is unavailable", code)
            code == 415 -> OttPlaybackResolution.UnsupportedFormat("Unsupported media format")
            code >= 500 -> OttPlaybackResolution.TransientFailure("Playback service unavailable", httpCode = code)
            else -> OttPlaybackResolution.UnknownSchema("No playable stream URL returned", describePlaybackSchema(rawJson))
        }
    }

    internal fun parsePlaybackResponse(
        rawJson: String,
        auth: JioApiClient.AuthData,
        isVod: Boolean,
    ): OttResult<OttPlaybackResult> = outcomeToResult(parsePlaybackOutcome(rawJson, auth, isVod))

    internal fun isValidZee5DeepLink(rawUrl: String?): Boolean {
        val trimmed = rawUrl?.trim().takeIf { !it.isNullOrEmpty() } ?: return false
        val uri = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        val host = uri.host?.lowercase()?.trimEnd('.')
        return when (scheme) {
            "zee5" -> host.isNullOrBlank() || host == "www.zee5.com" || host == "zee5.com"
            "https", "http" -> host == "www.zee5.com" || host == "zee5.com" || host == "zee5.onelink.me"
            else -> false
        }
    }

    internal fun isTrustedJioCredentialHost(rawUrl: String): Boolean {
        val uri = runCatching { java.net.URI(rawUrl.trim()) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return false
        return host == "jio.com" || host.endsWith(".jio.com")
    }

    private fun isHttpOrHttpsUrl(rawUrl: String): Boolean {
        val scheme = runCatching { java.net.URI(rawUrl.trim()).scheme?.lowercase() }.getOrNull() ?: return false
        return scheme == "http" || scheme == "https"
    }

    private val SCHEME_FALLBACK_REGEX = Regex("^([A-Za-z][A-Za-z0-9+.-]*):")
    private val AUTHORITY_HOST_REGEX = Regex("^[A-Za-z][A-Za-z0-9+.-]*://([^/?#]+)")
    private val INTENT_KV_REGEX = Regex(";([A-Za-z0-9_.]+)=([^;]*)")
    private val NESTED_URL_REGEX = Regex("(https?|intent)://|[a-z][a-z0-9+.-]{1,20}://", RegexOption.IGNORE_CASE)
    private val AUTH_KEY_HINTS = setOf(
        "token", "auth", "jwt", "ticket", "session", "sig", "hmac", "key",
        "hdnea", "sso", "code", "otp", "cred", "pass", "user", "partner",
    )

    internal fun extractSafeSchemeAndHost(rawUrl: String): Pair<String?, String?> {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null to null
        val decoded = decodeUrlIfEncoded(trimmed)
        val uri = runCatching { java.net.URI(decoded) }.getOrNull()
        val uriScheme = uri?.scheme?.takeIf { it.isNotBlank() }?.lowercase()
        val uriHost = uri?.host?.takeIf { it.isNotBlank() }?.lowercase()
        if (uriScheme != null && uriHost != null && uriScheme != "intent") return uriScheme to uriHost

        val fallbackScheme = uriScheme ?: SCHEME_FALLBACK_REGEX.find(decoded)?.groupValues?.getOrNull(1)?.lowercase()
        val rawAuthority = uriHost ?: AUTHORITY_HOST_REGEX.find(decoded)?.groupValues?.getOrNull(1)
            ?.substringAfter('@')
            ?.substringBefore(':')
            ?.takeIf { it.isNotBlank() }
            ?.lowercase()
        val intentScheme = if (fallbackScheme == "intent" || decoded.contains("#Intent;")) {
            INTENT_KV_REGEX.findAll(";" + decoded.substringAfter("#Intent;", ""))
                .firstOrNull { it.groupValues[1] == "scheme" }
                ?.groupValues?.getOrNull(2)
                ?.takeIf { it.isNotBlank() }
                ?.lowercase()
        } else null
        return (intentScheme ?: fallbackScheme) to rawAuthority
    }

    private fun isUrlEncodedUri(raw: String): Boolean =
        raw.contains("%3A", ignoreCase = true) ||
            raw.contains("%2F", ignoreCase = true) ||
            raw.contains("%3F", ignoreCase = true) ||
            raw.contains("%3D", ignoreCase = true) ||
            raw.contains("%26", ignoreCase = true)

    private fun decodeUrlIfEncoded(raw: String): String {
        if (!isUrlEncodedUri(raw)) return raw
        val hasDirectPrefix = raw.startsWith("http://", ignoreCase = true) ||
            raw.startsWith("https://", ignoreCase = true) ||
            raw.startsWith("intent://", ignoreCase = true)
        if (hasDirectPrefix) return raw
        return runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
    }

    internal val SCOPED_AUTH_HEADERS: Set<String> = setOf(
        "accesstoken", "ssotoken", "crmid", "subscriberid",
        "uniqueid", "deviceid", "userid",
    )

    // Includes partner DRM auth headers so they are stripped on cross-host HTTP redirects too,
    // while keeping explicit partner license requests (e.g. Nagra nv-authorizations) working.
    internal val SCOPED_SENSITIVE_HEADERS: Set<String> = SCOPED_AUTH_HEADERS + setOf("cookie", "nv-authorizations")

    internal fun extractHost(rawUrl: String?): String? =
        rawUrl?.let { extractSafeSchemeAndHost(it).second }

    /** True when a scoped `__hdnea__` CDN cookie may be sent to [targetUrl] (trusted Jio or exact source host). */
    internal fun shouldSendScopedHdnea(targetUrl: String, sourceHost: String?): Boolean {
        if (!isHttpOrHttpsUrl(targetUrl)) return false
        if (isTrustedJioCredentialHost(targetUrl)) return true
        val targetHost = extractSafeSchemeAndHost(targetUrl).second ?: return false
        return !sourceHost.isNullOrBlank() && targetHost.equals(sourceHost, ignoreCase = true)
    }

    /** Strips auth/cookie headers whenever [targetUrl] is outside the trusted Jio or exact source-host scope. */
    internal fun filterScopedRequestHeaders(
        targetUrl: String,
        headers: Map<String, String>,
        sourceHost: String?,
    ): Map<String, String> {
        if (headers.isEmpty()) return emptyMap()
        val trustedJio = isTrustedJioCredentialHost(targetUrl)
        val allowCookie = shouldSendScopedHdnea(targetUrl, sourceHost)
        return headers.filterKeys { key ->
            val lower = key.lowercase(java.util.Locale.ROOT)
            when {
                lower in SCOPED_AUTH_HEADERS -> trustedJio
                lower == "cookie" -> allowCookie
                else -> true
            }
        }
    }

    /** Removes sensitive headers on cross-host HTTP redirects to non-Jio hosts. */
    internal fun filterCrossHostRedirectHeaders(
        originalHost: String,
        hopUrl: String,
        headers: Map<String, String>,
    ): Map<String, String> {
        val hopHost = extractSafeSchemeAndHost(hopUrl).second ?: return headers.filterKeys { it.lowercase(java.util.Locale.ROOT) !in SCOPED_SENSITIVE_HEADERS }
        if (hopHost.equals(originalHost, ignoreCase = true) || isTrustedJioCredentialHost(hopUrl)) return headers
        return headers.filterKeys { it.lowercase(java.util.Locale.ROOT) !in SCOPED_SENSITIVE_HEADERS }
    }

    internal fun buildScopedStreamHeaders(
        streamUrl: String,
        hdnea: String,
        hdneaSourceHost: String? = null,
    ): Map<String, String> = buildMap {
        put("User-Agent", "plaYtv/7.1.8 (Linux;Android 8.1.0) ExoPlayerLib/2.11.7")
        put("os", "B2G")
        put("osversion", "2.5")
        put("versioncode", "353")
        if (hdnea.isNotEmpty() && shouldSendScopedHdnea(streamUrl, hdneaSourceHost)) {
            put("Cookie", "__hdnea__=$hdnea")
        }
    }

    internal fun buildScopedLicenseHeaders(
        licenseUrl: String,
        auth: JioApiClient.AuthData,
        hdnea: String,
        streamUrl: String = "",
    ): Map<String, String> {
        if (licenseUrl.isBlank()) return emptyMap()
        val trustedJio = isTrustedJioCredentialHost(licenseUrl)
        val (_, licHost) = extractSafeSchemeAndHost(licenseUrl)
        val (_, streamHost) = extractSafeSchemeAndHost(streamUrl)
        val sameHostAsStream = licHost != null && licHost == streamHost
        val carryCookie = hdnea.isNotEmpty() && (trustedJio || sameHostAsStream)
        if (!trustedJio) {
            return if (carryCookie) mapOf("Cookie" to "__hdnea__=$hdnea") else emptyMap()
        }
        return buildMap {
            put("User-Agent", "PlayTV/1.0")
            put("accesstoken", auth.authToken)
            put("ssotoken", auth.ssoToken)
            put("crmid", auth.crmid)
            put("subscriberId", auth.crmid)
            put("uniqueId", auth.uniqueId)
            put("deviceId", auth.deviceId)
            put("os", "android")
            put("devicetype", "phone")
            put("versioncode", "422")
            put("appName", "RJIL_JioTV")
            if (carryCookie) put("Cookie", "__hdnea__=$hdnea")
        }
    }

    private fun safeHost(rawUrl: String?): String {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return "none"
        return runCatching { java.net.URI(trimmed).host?.takeIf { it.isNotBlank() } }.getOrNull() ?: "invalid"
    }

    internal fun describeQueryParamNames(rawUrl: String?): String {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return "none"
        val query = runCatching { java.net.URI(trimmed).rawQuery }.getOrNull()
            ?: trimmed.substringAfter('?', "").substringBefore('#')
        if (query.isBlank()) return "none"
        val keys = query.split('&')
            .mapNotNull { part -> part.substringBefore('=').trim().takeIf { it.isNotEmpty() } }
            .distinct()
        return if (keys.isEmpty()) "none" else keys.joinToString(",")
    }

    private fun extractApiHeaderMap(obj: Map<String, Any?>, vararg keys: String): Map<String, String> {
        for (k in keys) {
            val sub = obj.optObject(k) ?: continue
            val out = LinkedHashMap<String, String>()
            for ((hk, hv) in sub) {
                val cleanKey = hk.trim()
                val cleanVal = hv?.toString()?.trim()
                if (cleanKey.isNotEmpty() && !cleanVal.isNullOrEmpty() && !isJioCredentialHeaderName(cleanKey)) {
                    out[cleanKey] = cleanVal
                }
            }
            if (out.isNotEmpty()) return out
        }
        return emptyMap()
    }

    private fun isJioCredentialHeaderName(name: String): Boolean = name.lowercase() in setOf(
        "accesstoken", "ssotoken", "crmid", "subscriberid", "uniqueid", "deviceid", "cookie",
    )

    private fun detectPartnerAuthFieldNames(root: Map<String, Any?>, mpdObj: Map<String, Any?>?): List<String> {
        val interesting = setOf(
            "drmheaders", "licenseheaders", "keyheaders", "streamheaders", "headers",
            "nvauthorizations", "nv-authorizations", "playbacktoken", "certificateurl", "certurl",
            "drmtoken", "licensetoken", "customdata", "authtoken", "token", "algoname", "extid",
        )
        fun isNonBlankValue(v: Any?): Boolean = when (v) {
            null -> false
            is String -> v.isNotBlank()
            is Map<*, *> -> v.isNotEmpty()
            is Collection<*> -> v.isNotEmpty()
            else -> true
        }
        val found = LinkedHashSet<String>()
        for ((k, v) in root) {
            if (isNonBlankValue(v) && k.lowercase() in interesting) found.add(k)
        }
        if (mpdObj != null) {
            for ((k, v) in mpdObj) {
                if (isNonBlankValue(v) && k.lowercase() in interesting) found.add("mpd.$k")
            }
        }
        return found.toList()
    }

    internal fun extractJwtExpiryEpochSec(jwt: String?): Long {
        val t = jwt?.trim().orEmpty()
        val parts = t.split('.')
        if (parts.size < 2) return 0L
        return runCatching {
            val payload = String(decodeBase64Url(parts[1]), Charsets.UTF_8)
            val obj = parseJsonObject(payload) ?: return 0L
            (obj["exp"] as? Number)?.toLong()
                ?: (obj["exp"] as? String)?.trim()?.toLongOrNull()
                ?: 0L
        }.getOrDefault(0L)
    }

    internal fun describeTokenShape(token: String?): String {
        val t = token?.trim().orEmpty()
        if (t.isEmpty()) return "none"
        val parts = t.split('.')
        if (parts.size == 3 && parts.all { it.isNotEmpty() }) {
            val claimKeys = runCatching {
                val payload = String(decodeBase64Url(parts[1]), Charsets.UTF_8)
                parseJsonObject(payload)?.keys?.take(10)?.sorted()?.joinToString(",")
            }.getOrNull()
            if (!claimKeys.isNullOrEmpty()) return "jwt(claims=[$claimKeys])"
            return "jwt(parts=3,len=${t.length})"
        }
        if (t.startsWith("{")) {
            val keys = parseJsonObject(t)?.keys?.take(10)?.sorted()?.joinToString(",")
            if (!keys.isNullOrEmpty()) return "json(keys=[$keys])"
        }
        return "opaque(len=${t.length})"
    }

    internal fun describeDeepLinkField(rawValue: Any?): String {
        if (rawValue == null) return "{type=null len=0}"
        if (rawValue !is String) {
            val len = when (rawValue) {
                is Map<*, *> -> rawValue.size
                is Collection<*> -> rawValue.size
                else -> rawValue.toString().length
            }
            return "{type=${describeValueType(rawValue, depth = 1)} len=$len}"
        }
        val trimmed = rawValue.trim()
        if (trimmed.isEmpty()) return "{type=str(blank) len=${rawValue.length}}"

        val encoded = isUrlEncodedUri(trimmed)
        val inspected = decodeUrlIfEncoded(trimmed)
        val isIntent = inspected.startsWith("intent:", ignoreCase = true) || inspected.contains("#Intent;")
        val (scheme, host) = extractSafeSchemeAndHost(trimmed)
        val outerScheme = SCHEME_FALLBACK_REGEX.find(inspected)?.groupValues?.getOrNull(1)?.lowercase() ?: scheme
        val hasFragment = inspected.contains('#')

        val beforeFragment = inspected.substringBefore('#')
        val query = beforeFragment.substringAfter('?', "")
        val queryPairs = if (query.isNotBlank()) {
            query.split('&').mapNotNull { part ->
                val k = part.substringBefore('=').trim()
                if (k.isEmpty()) null else k to part.substringAfter('=', "")
            }
        } else emptyList()
        val qKeys = queryPairs.map { it.first }.distinct().take(12).joinToString(",").ifEmpty { "none" }

        val intentSection = inspected.substringAfter("#Intent;", "")
        var targetPkg = "none"
        val intentExtraKeys = ArrayList<String>()
        if (intentSection.isNotEmpty()) {
            for (m in INTENT_KV_REGEX.findAll(";$intentSection")) {
                val k = m.groupValues[1]
                val v = m.groupValues[2]
                if (k == "package" && v.matches(Regex("^[A-Za-z0-9_.]+$"))) {
                    targetPkg = v
                } else if (k.startsWith("S.") || k.startsWith("B.") || k.startsWith("i.") || k.startsWith("l.")) {
                    intentExtraKeys.add(k.substringAfter('.'))
                }
            }
        }

        val hasNestedUrl = queryPairs.any { (_, v) ->
            val decV = runCatching { java.net.URLDecoder.decode(v, "UTF-8") }.getOrDefault(v)
            NESTED_URL_REGEX.containsMatchIn(decV)
        } || (intentSection.isNotEmpty() && NESTED_URL_REGEX.containsMatchIn(intentSection))

        val authKeys = (queryPairs.map { it.first } + intentExtraKeys)
            .filter { key -> val lk = key.lowercase(); AUTH_KEY_HINTS.any { lk.contains(it) } }
            .distinct()
            .take(10)
            .joinToString(",")
            .ifEmpty { "none" }

        return "{type=str len=${rawValue.length} scheme=${outerScheme ?: "none"} " +
            (if (scheme != null && scheme != outerScheme) "intentScheme=$scheme " else "") +
            "host=${host ?: "none"} qKeys=[$qKeys] encoded=$encoded isIntent=$isIntent " +
            "pkg=$targetPkg hasFragment=$hasFragment hasNestedUrl=$hasNestedUrl authKeys=[$authKeys]}"
    }

    internal fun describeExtraPlaybackMetadata(
        rawJson: String,
        nowEpochSec: Long = JioClock.nowMs() / 1000L,
    ): String {
        val root = parseJsonObject(rawJson) ?: return ""
        val fpsAuto = root.optObject("fps")?.optString("auto")
        val playbackToken = root.optString("playbackToken")
        val certUrl = root.optString("certificateUrl", "certUrl")
        val isDrmVal = root["isDRM"] as? Boolean
        val hasExtId = !root.optString("extId").isNullOrBlank()
        val hasDeepLink = root.containsKey("deepLinkUrl")
        val hasNativeDeepLink = root.containsKey("nativeDeepLinkUrl")
        val authFields = detectPartnerAuthFieldNames(root, root.optObject("mpd"))
        return buildList {
            if (!fpsAuto.isNullOrBlank()) {
                add("fpsHost=${safeHost(fpsAuto)}")
                add("fpsQKeys=[${describeQueryParamNames(fpsAuto)}]")
            }
            if (!playbackToken.isNullOrBlank()) {
                add("playbackTokenShape=${describeTokenShape(playbackToken)}")
                val exp = extractJwtExpiryEpochSec(playbackToken)
                if (exp > 0L) {
                    val rem = exp - nowEpochSec
                    val status = if (rem > 0L) "valid" else "expired"
                    add("playbackTokenExp=$exp")
                    add("playbackTokenTimeStatus=$status")
                    add("playbackTokenRemSec=$rem")
                } else {
                    add("playbackTokenTimeStatus=no_exp")
                }
            }
            if (!certUrl.isNullOrBlank()) {
                add("certHost=${safeHost(certUrl)}")
            }
            if (isDrmVal != null) add("isDrm=$isDrmVal")
            if (hasExtId) add("hasExtId=true")
            if (hasDeepLink) add("deepLink=${describeDeepLinkField(root["deepLinkUrl"])}")
            if (hasNativeDeepLink) add("nativeDeepLink=${describeDeepLinkField(root["nativeDeepLinkUrl"])}")
            if (authFields.isNotEmpty()) add("authFields=[${authFields.joinToString(",")}]")
        }.joinToString(" ")
    }

    internal fun describePlaybackSchema(rawJson: String): String {
        val root = parseJsonObject(rawJson) ?: return "jsonCode=none msgCat=malformed schema=non_object"
        val jsonCode = root.optString("code", "Code") ?: "none"
        val msg = root.optString("message", "Message", "msg")
        val msgCat = classifyMessageHint(msg)
        return "jsonCode=$jsonCode msgCat=$msgCat schema=${describeValueType(root, depth = 0)}"
    }

    private fun classifyMessageHint(msg: String?): String {
        val lower = msg?.trim()?.lowercase().orEmpty()
        if (lower.isEmpty()) return "empty"
        return when {
            lower.contains("plan") || lower.contains("subscri") || lower.contains("entitl") -> "entitlement"
            lower.contains("unavail") || lower.contains("not found") || lower.contains("expired") -> "unavailable"
            lower.contains("app") || lower.contains("partner") || lower.contains("redirect") -> "partner_app"
            lower.contains("region") || lower.contains("geo") || lower.contains("device") -> "device_or_geo"
            else -> "other(len=${lower.length})"
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun describeValueType(v: Any?, depth: Int): String = when (v) {
        null -> "null"
        is Boolean -> "bool"
        is Number -> "num"
        is String -> if (v.isBlank()) "str(blank)" else "str(nonblank)"
        is List<*> -> "arr(len=${v.size})"
        is Map<*, *> -> if (depth >= 2) {
            "obj(keys=${v.keys.take(6).joinToString(",")})"
        } else {
            val entries = (v as Map<String, Any?>).entries.take(8).joinToString(",") { (k, child) ->
                "$k:${describeValueType(child, depth + 1)}"
            }
            "{$entries}"
        }
        else -> "other"
    }

    private val OTT_HDNEA_PARAM_REGEX = Regex("(?:^|[?&])(__hdnea__|hdnea)=([^&#]*)")

    /**
     * Returns the value of the `__hdnea__` or `hdnea` query parameter (Akamai CDN token) from an
     * OTT stream URL, or "" if absent. Stops at `&` or `#` so trailing parameters are never swallowed.
     */
    internal fun extractOttHdneaToken(url: String): String {
        val m = OTT_HDNEA_PARAM_REGEX.find(url) ?: return ""
        return m.groupValues[2].takeIf { it.isNotBlank() } ?: ""
    }

    /** Rewrites an existing `__hdnea__=` or `hdnea=` query parameter value without altering other params. */
    internal fun rewriteOttHdneaQueryParam(url: String, newToken: String): String {
        if (newToken.isBlank()) return url
        val m = OTT_HDNEA_PARAM_REGEX.find(url) ?: return url
        val valueStart = m.groups[2]?.range?.first ?: return url
        val valueEnd = m.groups[2]?.range?.last?.plus(1) ?: return url
        return url.substring(0, valueStart) + newToken + url.substring(valueEnd)
    }

    private fun extractHdneaParam(url: String): String? =
        extractOttHdneaToken(url).takeIf { it.isNotBlank() }

    private fun appendHdneaIfMissing(url: String, hdnea: String): String {
        if (hdnea.isEmpty() || url.contains("hdnea=") || url.contains("__hdnea__=")) return url
        val sep = if (url.contains('?')) '&' else '?'
        return "$url${sep}hdnea=$hdnea"
    }

    private fun buildPlaybackHeaders(auth: JioApiClient.AuthData, item: OttCatalogItem): Map<String, String> = mapOf(
        "Accept" to "application/json",
        "accesstoken" to auth.authToken,
        "ssotoken" to auth.ssoToken,
        "crmid" to auth.crmid,
        "subscriberId" to auth.crmid,
        "uniqueId" to auth.uniqueId,
        "deviceId" to auth.deviceId,
        "userId" to auth.userId,
        "channel_id" to (item.channelId ?: item.contentId ?: ""),
        "os" to "android",
        "devicetype" to "phone",
        "versionCode" to "422",
        "User-Agent" to "okhttp/4.12.0",
    )

    private fun buildActivePlansHeaders(auth: JioApiClient.AuthData): Map<String, String> = mapOf(
        "Accept" to "application/json",
        "accesstoken" to auth.authToken,
        "ssotoken" to auth.ssoToken,
        "crmid" to auth.crmid,
        "uniqueId" to auth.uniqueId,
        "deviceId" to auth.deviceId,
        "userId" to auth.userId,
        "os" to "android",
        "devicetype" to "phone",
        "versionCode" to "422",
        "User-Agent" to "okhttp/4.12.0",
    )

    private fun buildLegacyPlansHeaders(auth: JioApiClient.AuthData): Map<String, String> =
        buildActivePlansHeaders(auth) + ("X-Platform" to "android_mobile")

    private fun buildProviderConfigHeaders(auth: JioApiClient.AuthData): Map<String, String> = mapOf(
        "Accept" to "application/json",
        "X-AccessToken" to auth.authToken,
        "accesstoken" to auth.authToken,
        "ssotoken" to auth.ssoToken,
        "crmid" to auth.crmid,
        "uniqueId" to auth.uniqueId,
        "deviceId" to auth.deviceId,
        "os" to "android",
        "devicetype" to "phone",
        "X-VersionCode" to "4.0",
        "X-Platform" to "android",
        "User-Agent" to "okhttp/4.12.0",
    )

    // Catalog browse endpoint must NOT receive X-AccessToken.
    internal fun buildCatalogHeaders(auth: JioApiClient.AuthData): Map<String, String> = mapOf(
        "Accept" to "application/json",
        "accesstoken" to auth.authToken,
        "ssotoken" to auth.ssoToken,
        "crmid" to auth.crmid,
        "uniqueId" to auth.uniqueId,
        "deviceId" to auth.deviceId,
        "os" to "android",
        "devicetype" to "phone",
        "User-Agent" to "okhttp/4.12.0",
    )

    private fun decodeBase64Url(segment: String): ByteArray = try {
        Base64.decode(segment, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    } catch (_: Throwable) {
        decodeBase64UrlPure(segment)
    }

    private fun decodeBase64UrlPure(input: String): ByteArray {
        val out = ArrayList<Byte>(input.length * 3 / 4)
        var acc = 0
        var bits = 0
        for (ch in input) {
            val v = when (ch) {
                in 'A'..'Z' -> ch - 'A'
                in 'a'..'z' -> ch - 'a' + 26
                in '0'..'9' -> ch - '0' + 52
                '-', '+' -> 62
                '_', '/' -> 63
                '=' -> break
                else -> continue
            }
            acc = (acc shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.add(((acc ushr bits) and 0xFF).toByte())
            }
        }
        return out.toByteArray()
    }

    private fun firstNonBlank(vararg values: String?): String? =
        values.firstOrNull { !it.isNullOrBlank() }?.trim()

    internal fun formatDurationText(raw: String?): String? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val numeric = text.toLongOrNull() ?: return text
        if (numeric <= 0L) return null
        val totalMinutes = if (numeric >= 600L) (numeric / 60L) else numeric
        val hours = totalMinutes / 60L
        val mins = totalMinutes % 60L
        return when {
            hours > 0 && mins > 0 -> "${hours}h ${mins}m"
            hours > 0 -> "${hours}h"
            else -> "${mins}m"
        }
    }

    private fun sha256Short(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }

    private fun accountCacheDir(cacheDir: File?, accountKey: String): File? =
        cacheDir?.let { File(it, "acct_${sha256Short(accountKey)}") }

    internal fun appendJsonEscapedString(sb: StringBuilder, s: String) {
        sb.appendJsonStr(s)
    }

    private fun StringBuilder.appendJsonStr(s: String): StringBuilder {
        append('"')
        for (ch in s) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch < ' ') append("\\u%04x".format(ch.code)) else append(ch)
            }
        }
        return append('"')
    }

    private fun StringBuilder.appendJsonField(key: String, value: String?, first: Boolean): Boolean {
        if (value == null) return first
        if (!first) append(',')
        appendJsonStr(key).append(':').appendJsonStr(value)
        return false
    }

    private fun StringBuilder.appendJsonStrArray(values: List<String>) {
        append('[')
        values.forEachIndexed { idx, v ->
            if (idx > 0) append(',')
            appendJsonStr(v)
        }
        append(']')
    }

    private fun writeAtomicText(target: File, content: String, rootCacheDir: File?) {
        runCatching {
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeText(content, Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            pruneDiskCache(rootCacheDir)
        }
    }

    private fun pruneDiskCache(rootCacheDir: File?) {
        if (rootCacheDir == null || !rootCacheDir.exists()) return
        val files = rootCacheDir.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".json") }
            .sortedBy { it.lastModified() }
            .toList()
        val excess = files.size - MAX_DISK_CACHE_FILES
        if (excess > 0) {
            files.take(excess).forEach { runCatching { it.delete() } }
        }
    }

    private fun readEnvelope(file: File): Pair<Long, Map<String, Any?>>? {
        if (!file.exists()) return null
        return try {
            val root = parseJsonObject(file.readText(Charsets.UTF_8)) ?: error("Invalid JSON")
            val ts = (root["savedAt"] as? Number)?.toLong() ?: error("Missing savedAt")
            if (ts <= 0L) error("Invalid timestamp")
            ts to root
        } catch (_: Throwable) {
            runCatching { file.delete() }
            null
        }
    }

    private fun readDirectoryDisk(cacheDir: File?): CacheEntry<List<OttDirectoryEntry>>? {
        val file = cacheDir?.let { File(it, "directory_v1.json") } ?: return null
        val (ts, root) = readEnvelope(file) ?: return null
        val arr = root.optArray("entries") ?: return null
        val entries = arr.mapNotNull { elem ->
            @Suppress("UNCHECKED_CAST")
            val obj = elem as? Map<String, Any?> ?: return@mapNotNull null
            val id = obj.optString("providerId") ?: return@mapNotNull null
            val name = obj.optString("providerName") ?: return@mapNotNull null
            OttDirectoryEntry(
                providerId = id,
                providerName = name,
                displayName = obj.optString("displayName") ?: name,
                imageUrl = obj.optString("imageUrl"),
            )
        }
        return CacheEntry("", ts, entries)
    }

    private fun writeDirectoryDisk(cacheDir: File?, entry: CacheEntry<List<OttDirectoryEntry>>) {
        val file = cacheDir?.let { File(it, "directory_v1.json") } ?: return
        val json = buildString {
            append("{\"savedAt\":").append(entry.timestampMs).append(",\"entries\":[")
            entry.value.forEachIndexed { idx, e ->
                if (idx > 0) append(',')
                append('{')
                var first = true
                first = appendJsonField("providerId", e.providerId, first)
                first = appendJsonField("providerName", e.providerName, first)
                first = appendJsonField("displayName", e.displayName, first)
                appendJsonField("imageUrl", e.imageUrl, first)
                append('}')
            }
            append("]}")
        }
        writeAtomicText(file, json, cacheDir)
    }

    private fun readProvidersDisk(cacheDir: File?, accountKey: String): CacheEntry<List<OttProvider>>? {
        val dir = accountCacheDir(cacheDir, accountKey) ?: return null
        val file = File(dir, "providers_v1.json")
        val (ts, root) = readEnvelope(file) ?: return null
        val arr = root.optArray("providers") ?: return null
        val list = arr.mapNotNull { elem ->
            @Suppress("UNCHECKED_CAST")
            val obj = elem as? Map<String, Any?> ?: return@mapNotNull null
            val entId = obj.optString("entitlementId") ?: return@mapNotNull null
            val name = obj.optString("name") ?: return@mapNotNull null
            val statusName = obj.optString("entitlementStatus") ?: OttEntitlementStatus.UNKNOWN.name
            val status = OttEntitlementStatus.entries.firstOrNull { it.name == statusName } ?: OttEntitlementStatus.UNKNOWN
            val matchNames = obj.optArray("matchNames")?.mapNotNull { it as? String } ?: emptyList()
            val additionalIds = obj.optArray("additionalContentProviderIds")?.mapNotNull { it as? String } ?: emptyList()
            val candidateIds = obj.optArray("candidateContentProviderIds")?.mapNotNull { it as? String } ?: emptyList()
            val isAmbiguous = (obj["isAmbiguous"] as? Boolean) ?: false
            OttProvider(
                entitlementId = entId,
                contentProviderId = obj.optString("contentProviderId"),
                name = name,
                imageUrl = obj.optString("imageUrl"),
                matchNames = matchNames,
                entitlementStatus = status,
                additionalContentProviderIds = additionalIds,
                candidateContentProviderIds = candidateIds,
                isAmbiguous = isAmbiguous,
            )
        }
        return CacheEntry(accountKey, ts, list)
    }

    private fun writeProvidersDisk(cacheDir: File?, accountKey: String, entry: CacheEntry<List<OttProvider>>) {
        val dir = accountCacheDir(cacheDir, accountKey) ?: return
        val json = buildString {
            append("{\"savedAt\":").append(entry.timestampMs).append(",\"providers\":[")
            entry.value.forEachIndexed { idx, p ->
                if (idx > 0) append(',')
                append('{')
                var first = true
                first = appendJsonField("entitlementId", p.entitlementId, first)
                first = appendJsonField("contentProviderId", p.contentProviderId, first)
                first = appendJsonField("name", p.name, first)
                first = appendJsonField("imageUrl", p.imageUrl, first)
                first = appendJsonField("entitlementStatus", p.entitlementStatus.name, first)
                if (p.isAmbiguous) {
                    if (!first) append(',')
                    append("\"isAmbiguous\":true")
                    first = false
                }
                if (p.additionalContentProviderIds.isNotEmpty()) {
                    if (!first) append(',')
                    appendJsonStr("additionalContentProviderIds").append(':')
                    appendJsonStrArray(p.additionalContentProviderIds)
                    first = false
                }
                if (p.candidateContentProviderIds.isNotEmpty()) {
                    if (!first) append(',')
                    appendJsonStr("candidateContentProviderIds").append(':')
                    appendJsonStrArray(p.candidateContentProviderIds)
                    first = false
                }
                if (!first) append(',')
                appendJsonStr("matchNames").append(':')
                appendJsonStrArray(p.matchNames)
                append('}')
            }
            append("]}")
        }
        writeAtomicText(File(dir, "providers_v1.json"), json, cacheDir)
    }

    private fun readFiltersDisk(cacheDir: File?, accountKey: String, providerId: String): CacheEntry<List<OttFilterGroup>>? {
        val dir = accountCacheDir(cacheDir, accountKey) ?: return null
        val file = File(dir, "filters_${sha256Short(providerId)}.json")
        val (ts, root) = readEnvelope(file) ?: return null
        val arr = root.optArray("groups") ?: return null
        val list = arr.mapNotNull { elem ->
            @Suppress("UNCHECKED_CAST")
            val obj = elem as? Map<String, Any?> ?: return@mapNotNull null
            val name = obj.optString("filterName") ?: return@mapNotNull null
            val values = obj.optArray("values")?.mapNotNull { v ->
                @Suppress("UNCHECKED_CAST")
                val vm = v as? Map<String, Any?> ?: return@mapNotNull null
                val k = vm.optString("key") ?: return@mapNotNull null
                val l = vm.optString("label") ?: k
                OttFilterValue(k, l)
            } ?: emptyList()
            OttFilterGroup(name, values)
        }
        return CacheEntry(accountKey, ts, list)
    }

    private fun writeFiltersDisk(cacheDir: File?, accountKey: String, providerId: String, entry: CacheEntry<List<OttFilterGroup>>) {
        val dir = accountCacheDir(cacheDir, accountKey) ?: return
        val json = buildString {
            append("{\"savedAt\":").append(entry.timestampMs).append(",\"groups\":[")
            entry.value.forEachIndexed { idx, g ->
                if (idx > 0) append(',')
                append("{\"filterName\":")
                appendJsonStr(g.filterName)
                append(",\"values\":[")
                g.values.forEachIndexed { vIdx, v ->
                    if (vIdx > 0) append(',')
                    append("{\"key\":")
                    appendJsonStr(v.key)
                    append(",\"label\":")
                    appendJsonStr(v.label)
                    append('}')
                }
                append("]}")
            }
            append("]}")
        }
        writeAtomicText(File(dir, "filters_${sha256Short(providerId)}.json"), json, cacheDir)
    }

    private fun readCatalogDisk(cacheDir: File?, accountKey: String, cacheKey: String): CacheEntry<OttCatalogPage>? {
        val dir = accountCacheDir(cacheDir, accountKey) ?: return null
        val file = File(dir, "catalog_${sha256Short(cacheKey)}.json")
        val (ts, root) = readEnvelope(file) ?: return null
        val page = parseCatalogCacheRoot(root) ?: return null
        return CacheEntry(accountKey, ts, page)
    }

    private fun readCatalogPageFromFile(file: File): OttCatalogPage? {
        val (_, root) = readEnvelope(file) ?: return null
        return parseCatalogCacheRoot(root)
    }

    private fun parseCatalogCacheRoot(root: Map<String, Any?>): OttCatalogPage? {
        val providerId = root.optString("providerId") ?: return null
        val arr = root.optArray("items") ?: return null
        val items = arr.mapNotNull { elem ->
            @Suppress("UNCHECKED_CAST")
            val obj = elem as? Map<String, Any?> ?: return@mapNotNull null
            val id = obj.optString("id") ?: return@mapNotNull null
            val title = obj.optString("title") ?: return@mapNotNull null
            val stWire = obj.optString("streamType") ?: OttStreamType.UNSUPPORTED.wireValue
            val st = OttStreamType.entries.firstOrNull { it.wireValue == stWire } ?: OttStreamType.UNSUPPORTED
            val genres = obj.optArray("genres")?.mapNotNull { it as? String } ?: emptyList()
            val cachedAudio = obj.optArray("audioLanguages")?.mapNotNull { a ->
                @Suppress("UNCHECKED_CAST")
                val m = a as? Map<String, Any?> ?: return@mapNotNull null
                val code = m.optString("code") ?: return@mapNotNull null
                val label = m.optString("label") ?: code
                OttAudioLanguage(
                    code = code,
                    label = label,
                    isOriginal = m.optNullableBool("isOriginal") ?: false,
                    trackCount = m.optIntVal("trackCount", default = 1),
                )
            } ?: emptyList()
            OttCatalogItem(
                id = id,
                title = title,
                subtitle = obj.optString("subtitle"),
                description = obj.optString("description"),
                imageUrl = obj.optString("imageUrl"),
                streamType = st,
                providerId = obj.optString("providerId") ?: providerId,
                channelId = obj.optString("channelId"),
                contentId = obj.optString("contentId"),
                subCategoryId = obj.optString("subCategoryId"),
                landscapeImageUrl = obj.optString("landscapeImageUrl"),
                releaseYear = obj.optString("releaseYear"),
                durationText = obj.optString("durationText"),
                language = obj.optString("language"),
                genres = genres,
                contentRating = obj.optString("contentRating"),
                contentType = obj.optString("contentType"),
                audioLanguages = cachedAudio,
                tags = obj.optArray("tags")?.mapNotNull { it as? String }.orEmpty(),
            )
        }
        return OttCatalogPage(
            providerId = providerId,
            page = root.optIntVal("page", default = 0),
            limit = root.optIntVal("limit", default = DEFAULT_LIMIT),
            items = items,
            unsupportedCount = root.optIntVal("unsupportedCount", default = 0),
            hasMore = root.optNullableBool("hasMore") ?: false,
            usedFallbackFilter = root.optNullableBool("usedFallbackFilter") ?: false,
        )
    }

    private fun writeCatalogDisk(cacheDir: File?, accountKey: String, cacheKey: String, entry: CacheEntry<OttCatalogPage>) {
        val dir = accountCacheDir(cacheDir, accountKey) ?: return
        val p = entry.value
        val json = buildString {
            append("{\"savedAt\":").append(entry.timestampMs)
            append(",\"providerId\":"); appendJsonStr(p.providerId)
            append(",\"page\":").append(p.page)
            append(",\"limit\":").append(p.limit)
            append(",\"unsupportedCount\":").append(p.unsupportedCount)
            append(",\"hasMore\":").append(p.hasMore)
            append(",\"usedFallbackFilter\":").append(p.usedFallbackFilter)
            append(",\"items\":[")
            p.items.forEachIndexed { idx, item ->
                if (idx > 0) append(',')
                append('{')
                var first = true
                first = appendJsonField("id", item.id, first)
                first = appendJsonField("title", item.title, first)
                first = appendJsonField("subtitle", item.subtitle, first)
                first = appendJsonField("description", item.description, first)
                first = appendJsonField("imageUrl", item.imageUrl, first)
                first = appendJsonField("streamType", item.streamType.wireValue, first)
                first = appendJsonField("providerId", item.providerId, first)
                first = appendJsonField("channelId", item.channelId, first)
                first = appendJsonField("contentId", item.contentId, first)
                first = appendJsonField("subCategoryId", item.subCategoryId, first)
                first = appendJsonField("landscapeImageUrl", item.landscapeImageUrl, first)
                first = appendJsonField("releaseYear", item.releaseYear, first)
                first = appendJsonField("durationText", item.durationText, first)
                first = appendJsonField("language", item.language, first)
                first = appendJsonField("contentRating", item.contentRating, first)
                first = appendJsonField("contentType", item.contentType, first)
                if (item.genres.isNotEmpty()) {
                    if (!first) append(',')
                    appendJsonStr("genres").append(':')
                    appendJsonStrArray(item.genres)
                    first = false
                }
                if (item.tags.isNotEmpty()) {
                    if (!first) append(',')
                    appendJsonStr("tags").append(':')
                    appendJsonStrArray(item.tags)
                    first = false
                }
                if (item.audioLanguages.isNotEmpty()) {
                    if (!first) append(',')
                    appendJsonStr("audioLanguages").append(":[")
                    item.audioLanguages.forEachIndexed { li, l ->
                        if (li > 0) append(',')
                        append("{\"code\":"); appendJsonStr(l.code)
                        append(",\"label\":"); appendJsonStr(l.label)
                        append(",\"isOriginal\":").append(l.isOriginal)
                        append(",\"trackCount\":").append(l.trackCount)
                        append('}')
                    }
                    append(']')
                }
                append('}')
            }
            append("]}")
        }
        writeAtomicText(File(dir, "catalog_${sha256Short(cacheKey)}.json"), json, cacheDir)
    }
}
