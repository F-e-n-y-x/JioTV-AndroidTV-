package com.fenyx.jtv.data

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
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
 *
 * OTT API endpoints and request shapes were informed by JioTV Go
 * (https://github.com/jiotv-go/jiotv_go, CC-BY-4.0); all Kotlin code here is original.
 */
object OttRepository {

    private const val ACTIVE_PLANS_URL = "https://jiotvapi.media.jio.com/userservice/apis/v1/plans"
    private const val LEGACY_PLANS_URL = "https://tv.media.jio.com/apis/v2.1/plans/get?langId=6"
    private const val PROVIDER_DIR_URL = "https://api-jiotv.media.jio.com/cnf/provider"
    private const val CATALOG_BASE_URL = "https://content-jiotv.media.jio.com/apis/browse/provider"
    private const val PLAYBACK_URL = "https://jiotvapi.media.jio.com/playback/apis/v1.1/geturl?langId=6"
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

    internal const val DIRECTORY_TTL_MS = 24 * 60 * 60 * 1000L
    internal const val PROVIDERS_TTL_MS = 5 * 60 * 1000L
    internal const val FILTER_TTL_MS = 60 * 60 * 1000L
    internal const val CATALOG_TTL_MS = 30 * 60 * 1000L
    private const val MAX_FILTER_CACHE = 16
    private const val MAX_CATALOG_CACHE = 24
    internal const val MAX_DISK_CACHE_FILES = 48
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
        runCatching { android.util.Log.d("TvPlayerPerf", "req=$reqId $stage elapsedMs=$elapsed$suffix") }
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

    private fun androidAuthCoordinator(context: Context): AuthCoordinator {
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
        val created = CompletableDeferred<OttResult<Any?>>()
        val existing = inFlightRequests.putIfAbsent(fullKey, created)
        if (reqId != null) logPerf(reqId, "inflight_lookup", startMs, "hit=${existing != null}")
        if (existing != null) {
            if (reqId != null) logPerf(reqId, "inflight_waiter", startMs)
            return existing.await() as OttResult<T>
        }
        if (reqId != null) logPerf(reqId, "inflight_owner", startMs)
        return try {
            val result = block()
            created.complete(result as OttResult<Any?>)
            result
        } catch (t: Throwable) {
            created.completeExceptionally(t)
            throw t
        } finally {
            inFlightRequests.remove(fullKey, created)
            if (reqId != null) logPerf(reqId, "inflight_cleanup", startMs)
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
        nowMs: Long = System.currentTimeMillis(),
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
        nowMs: Long = System.currentTimeMillis(),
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
                    return OttResult.Success(cached.value)
                }
            }
            readProvidersDisk(cacheDir, accountKey)?.let { disk ->
                if (nowMs - disk.timestampMs < PROVIDERS_TTL_MS) {
                    synchronized(cacheLock) {
                        if (isGenerationCurrent(accountKey, gen)) providersCache = disk
                    }
                    return OttResult.Success(disk.value)
                }
            }
        }

        return deduplicateInFlight(gen, "providers") {
            val discovered = LinkedHashMap<String, OttProvider>()

            val activeRes = executeGetWithAuth(authCoordinator, transport, ACTIVE_PLANS_URL) { a ->
                buildActivePlansHeaders(a)
            }
            when (activeRes) {
                is OttResult.Failure -> {
                    logDiag("stage=active_plans error=${activeRes.error::class.simpleName}")
                    if (activeRes.error is OttError.AuthExpired) return@deduplicateInFlight activeRes
                }
                is OttResult.Success -> {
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
                logDiag("stage=provider_discovery totalDiscovered=0")
                return@deduplicateInFlight OttResult.Success(emptyList())
            }

            val dirResult = fetchProviderDirectory(authCoordinator, transport, accountKey, nowMs, cacheDir, forceRefresh)
            val directory = when (dirResult) {
                is OttResult.Success -> {
                    logDiag("stage=provider_directory entries=${dirResult.data.size}")
                    dirResult.data
                }
                is OttResult.Failure -> {
                    logDiag("stage=provider_directory error=${dirResult.error::class.simpleName}")
                    if (dirResult.error is OttError.AuthExpired) return@deduplicateInFlight dirResult
                    emptyList()
                }
            }

            val resolvedList = resolveAndDeduplicateProviders(discovered.values.toList(), directory)
                .filterNot { !it.isResolved && isNonContentEntitlement(it) }
            resolvedList.forEach { p ->
                val reason = when {
                    p.isResolved -> "matched"
                    directory.isEmpty() -> "directory_empty"
                    else -> "no_name_match"
                }
                logDiag("provider entId=${p.entitlementId} name='${p.name}' matchNames=${p.matchNames} status=${p.entitlementStatus} contentId=${p.contentProviderId} outcome=$reason")
            }
            if (!isGenerationCurrent(accountKey, gen)) {
                return@deduplicateInFlight OttResult.Failure(OttError.AuthExpired("Account changed"))
            }
            val entry = CacheEntry(accountKey, nowMs, resolvedList)
            synchronized(cacheLock) {
                if (!isGenerationCurrent(accountKey, gen)) {
                    return@deduplicateInFlight OttResult.Failure(OttError.AuthExpired("Account changed"))
                }
                providersCache = entry
            }
            writeProvidersDisk(cacheDir, accountKey, entry)
            OttResult.Success(resolvedList)
        }
    }

    suspend fun peekCachedProviderFilters(context: Context, contentProviderId: String): CachedSnapshot<List<OttFilterGroup>>? =
        peekCachedProviderFilters(localAuthCoordinator(context), contentProviderId, diskCacheDir(context))

    internal suspend fun peekCachedProviderFilters(
        authCoordinator: AuthCoordinator,
        contentProviderId: String,
        cacheDir: File?,
        nowMs: Long = System.currentTimeMillis(),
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
        nowMs: Long = System.currentTimeMillis(),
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
        nowMs: Long = System.currentTimeMillis(),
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
        nowMs: Long = System.currentTimeMillis(),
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
            withContext(Dispatchers.IO) { readCatalogDisk(cacheDir, accountKey, cacheKey) }?.let { disk ->
                if (nowMs - disk.timestampMs < CATALOG_TTL_MS) {
                    synchronized(cacheLock) {
                        if (isGenerationCurrent(accountKey, gen)) catalogCache[cacheKey] = disk
                    }
                    logDiag("stage=catalog_cache hit=disk providerId=$cleanId page=$safePage")
                    return OttResult.Success(disk.value)
                }
            }
        }

        return deduplicateInFlight(gen, "catalog:$cacheKey") {
            val active = activeRequestCount.incrementAndGet()
            maxConcurrentRequests.updateAndGet { prev -> maxOf(prev, active) }
            val startMs = System.currentTimeMillis()
            val filterSummary = cleanFilters.entries.sortedBy { it.key }.joinToString(",") { "${it.key}=${it.value}" }.ifEmpty { "none" }
            logDiag("stage=catalog_start providerId=$cleanId page=$safePage limit=$safeLimit filters=[$filterSummary] activeRequests=$active maxConcurrent=${maxConcurrentRequests.get()}")
            try {
                val firstAttempt = fetchRawCatalogPage(authCoordinator, transport, cleanId, safePage, safeLimit, cleanFilters)
                if (firstAttempt is OttResult.Failure) {
                    val elapsed = System.currentTimeMillis() - startMs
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
                withContext(Dispatchers.IO) { writeCatalogDisk(cacheDir, accountKey, cacheKey, entry) }
                val elapsed = System.currentTimeMillis() - startMs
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

    @Suppress("UNCHECKED_CAST")
    private fun parseJsonObject(rawJson: String): Map<String, Any?>? =
        runCatching { JsonReaderLite(rawJson).parseRoot() as? Map<String, Any?> }.getOrNull()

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
                    collectPlanProviders(providersArr, status, out)
                }
            }
        }

        val plansArr = resultObj?.optArray("plans", "Plans")
        if (plansArr != null) {
            for (elem in plansArr) {
                val plan = elem as? Map<String, Any?> ?: continue
                plan.optArray("providers", "Providers")?.let { collectPlanProviders(it, defaultStatus, out) }
            }
        }
        return out
    }

    @Suppress("UNCHECKED_CAST")
    private fun collectPlanProviders(
        providersArr: List<Any?>,
        status: OttEntitlementStatus,
        out: MutableList<OttProvider>,
    ) {
        for (elem in providersArr) {
            val obj = elem as? Map<String, Any?> ?: continue
            val id = obj.optString("id", "providerId", "ID") ?: continue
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
            out.add(OttDirectoryEntry(id, pName, dName, img))
        }
        return out
    }

    internal fun resolveAndDeduplicateProviders(
        rawProviders: List<OttProvider>,
        directory: List<OttDirectoryEntry>,
    ): List<OttProvider> {
        val resolved = rawProviders.map { provider ->
            val dirEntry = lookupDirectoryEntry(provider, directory)
            provider.copy(
                contentProviderId = dirEntry?.providerId,
                name = dirEntry?.displayName?.takeIf { it.isNotBlank() } ?: provider.name,
                imageUrl = provider.imageUrl ?: dirEntry?.imageUrl,
            )
        }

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

    private fun lookupDirectoryEntry(
        provider: OttProvider,
        directory: List<OttDirectoryEntry>,
    ): OttDirectoryEntry? {
        if (directory.isEmpty()) return null
        val candidates = (provider.matchNames + provider.name).flatMap { providerNameCandidates(it) }.distinct()
        if (candidates.isEmpty()) return null

        for (c in candidates) {
            directory.firstOrNull { entry ->
                providerNameCandidates(entry.providerName).contains(c) ||
                    providerNameCandidates(entry.displayName).contains(c)
            }?.let { return it }
        }
        for (c in candidates) {
            if (c.length < 4) continue
            var bestLen = 0
            var bestName = ""
            var bestEntry: OttDirectoryEntry? = null
            for (entry in directory) {
                val dirNames = providerNameCandidates(entry.providerName) + providerNameCandidates(entry.displayName)
                for (dirNorm in dirNames) {
                    if (dirNorm.length < 4) continue
                    if (!dirNorm.contains(c) && !c.contains(dirNorm)) continue
                    if (dirNorm.length > bestLen || (dirNorm.length == bestLen && dirNorm < bestName)) {
                        bestLen = dirNorm.length
                        bestName = dirNorm
                        bestEntry = entry
                    }
                }
            }
            if (bestEntry != null) return bestEntry
        }
        return null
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
            metaContent?.optString("duration", "duration_min", "runtime")
        )
        val rawLanguage = firstNonBlank(
            raw.optString("language", "languages", "audio_language"),
            metaContent?.optString("language", "languages"),
            metaChannel?.optString("language")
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

        return OttCatalogItem(
            id = itemId,
            title = title,
            subtitle = subtitle,
            description = description,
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
        )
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

    internal fun normalizeImageUrl(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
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

    suspend fun resolvePlayback(
        context: Context,
        item: OttCatalogItem,
    ): OttResult<OttPlaybackResult> =
        resolvePlayback(androidAuthCoordinator(context), defaultTransport, item)

    internal suspend fun resolvePlayback(
        authCoordinator: AuthCoordinator,
        transport: HttpTransport,
        item: OttCatalogItem,
        nowMillis: Long = System.currentTimeMillis(),
        timeoutMs: Long = RESOLUTION_ATTEMPT_TIMEOUT_MS,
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
                val gen = ensureAccountScope(accountKeyFor(auth))
                logPerf(reqId, "account_scope_done", startMs, "gen=$gen")

                val opKey = "playback:${item.streamType.wireValue}:${item.id}:${item.channelId}:${item.contentId}"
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
                            logPerf(reqId, "http_response_received", startMs, "ok=false error=${res.error::class.simpleName}")
                            val mapped = if (res.error is OttError.UpstreamUnavailable && res.error.httpCode == 403) {
                                OttError.SubscriptionDenied("Active subscription required for this content", 403)
                            } else {
                                res.error
                            }
                            logDiag("stage=playback streamType=${item.streamType.wireValue} outcome=error type=${mapped::class.simpleName}")
                            logPerf(reqId, "resolve_failure", startMs, "error=${mapped::class.simpleName}")
                            OttResult.Failure(mapped)
                        }
                        is OttResult.Success -> {
                            logPerf(reqId, "http_response_received", startMs, "ok=true code=${res.data.code}")
                            val parsed = parsePlaybackResponse(res.data.body, auth, item.streamType == OttStreamType.VOD)
                            logPerf(reqId, "response_parse_done", startMs, "ok=${parsed is OttResult.Success}")
                            when (parsed) {
                                is OttResult.Success -> {
                                    logDiag(
                                        "stage=playback streamType=${item.streamType.wireValue} outcome=ok format=${parsed.data.formatLabel} hasDrm=${parsed.data.hasDrm}"
                                    )
                                    logPerf(reqId, "resolve_success", startMs, "format=${parsed.data.formatLabel} hasDrm=${parsed.data.hasDrm}")
                                }
                                is OttResult.Failure -> {
                                    logDiag(
                                        "stage=playback streamType=${item.streamType.wireValue} outcome=parse_error type=${parsed.error::class.simpleName}"
                                    )
                                    logPerf(reqId, "resolve_failure", startMs, "error=${parsed.error::class.simpleName}")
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

    internal fun parsePlaybackResponse(
        rawJson: String,
        auth: JioApiClient.AuthData,
        isVod: Boolean,
    ): OttResult<OttPlaybackResult> {
        val root = parseJsonObject(rawJson)
            ?: return OttResult.Failure(OttError.InvalidResponse("Malformed playback JSON"))

        val code = root.optIntVal("code", "Code", default = 200)
        if (code == 403 || isSubscriptionDenialBody(rawJson)) {
            return OttResult.Failure(OttError.SubscriptionDenied("Active subscription required for this content", 403))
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

        val hasDrmStream = !mpdAuto.isNullOrBlank() && !licenseRaw.isNullOrBlank()
        val chosenRawUrl = if (hasDrmStream) {
            mpdAuto
        } else {
            firstNonBlank(bitratesAuto, topResult, m3u8Auto, mpdAuto)
        } ?: return OttResult.Failure(OttError.UnsupportedContent("No playable stream URL returned"))

        val hdnea = listOfNotNull(bitratesAuto, topResult, m3u8Auto, mpdAuto)
            .firstNotNullOfOrNull { extractHdneaParam(it) }
            ?: ""

        val finalUrl = appendHdneaIfMissing(chosenRawUrl, hdnea)
        val finalLicense = if (!licenseRaw.isNullOrBlank()) appendHdneaIfMissing(licenseRaw, hdnea) else ""
        val isMpd = hasDrmStream || finalUrl.contains(".mpd", ignoreCase = true)

        val streamHeaders = buildMap {
            put("User-Agent", "plaYtv/7.1.8 (Linux;Android 8.1.0) ExoPlayerLib/2.11.7")
            put("os", "B2G")
            put("osversion", "2.5")
            put("versioncode", "353")
            if (hdnea.isNotEmpty()) put("Cookie", "__hdnea__=$hdnea")
        }
        val licenseHeaders = buildMap {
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
            if (hdnea.isNotEmpty()) put("Cookie", "__hdnea__=$hdnea")
        }

        val streamData = JioApiClient.StreamData(
            streamUrl = finalUrl,
            licenseUrl = finalLicense,
            isMpd = isMpd,
            headers = streamHeaders,
            licenseHeaders = licenseHeaders,
        )
        return OttResult.Success(
            OttPlaybackResult(
                streamData = streamData,
                isVod = isVod,
                formatLabel = if (isMpd) "DASH" else "HLS",
                hasDrm = hasDrmStream,
            )
        )
    }

    private fun extractHdneaParam(url: String): String? {
        val idx = url.indexOf("hdnea=")
        if (idx < 0) return null
        val start = idx + 6
        val end = url.indexOf('&', start).let { if (it < 0) url.length else it }
        return url.substring(start, end).takeIf { it.isNotBlank() }
    }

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
            OttProvider(
                entitlementId = entId,
                contentProviderId = obj.optString("contentProviderId"),
                name = name,
                imageUrl = obj.optString("imageUrl"),
                matchNames = matchNames,
                entitlementStatus = status,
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
                }
                append('}')
            }
            append("]}")
        }
        writeAtomicText(File(dir, "catalog_${sha256Short(cacheKey)}.json"), json, cacheDir)
    }
}
