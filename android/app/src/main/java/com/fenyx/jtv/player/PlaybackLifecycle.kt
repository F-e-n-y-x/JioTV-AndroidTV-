package com.fenyx.jtv.player

import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.drm.MediaDrmCallbackException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * Explicit playback lifecycle states so UI/watchdogs distinguish stream URL resolution
 * from Media3 buffering and active playback.
 */
enum class PlaybackLifecycleState {
    IDLE,
    RESOLVING_URL,
    PREPARING_MEDIA_SOURCE,
    ACQUIRING_DRM,
    INITIAL_BUFFERING,
    PLAYING,
    REBUFFERING,
    PARTNER_APP_REQUIRED,
    FAILED,
}

// 25 s bounded initial playback deadline (Widevine provisioning + license + manifest + decoder +
// first frame); caps total automatic startup wait including 1 auto-retry so loading cannot hang.
const val OTT_INITIAL_DEADLINE_MS = 25_000L
const val OTT_MAX_AUTO_RETRIES = 1

enum class OttFailureCategory {
    AUTH_EXPIRED,
    ENTITLEMENT_DENIED,
    HTTP_ACCESS_REFUSED,
    CONTENT_UNAVAILABLE,
    UNSUPPORTED_RESPONSE,
    DRM_PERMANENT,
    DRM_RECOVERABLE,
    NETWORK_OR_TIMEOUT,
    NON_RECOVERABLE_OTHER,
}

data class OttErrorClassification(
    val category: OttFailureCategory,
    val isRecoverable: Boolean,
    val httpCode: Int?,
    val host: String?,
    val causeSummary: String,
)

/**
 * Pure OTT error classifier separating recoverable transport/5xx faults from permanent DRM,
 * entitlement, parser, and decoder failures.
 */
fun classifyOttErrorCode(
    errorCode: Int,
    httpCode: Int?,
    isTransientIoCause: Boolean,
    host: String? = null,
    causeSummary: String = "",
): OttErrorClassification {
    val (category, recoverable) = when (errorCode) {
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ->
            OttFailureCategory.UNSUPPORTED_RESPONSE to false

        PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED,
        PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR,
        PlaybackException.ERROR_CODE_DRM_CONTENT_ERROR,
        PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DRM_DEVICE_REVOKED,
        PlaybackException.ERROR_CODE_DRM_DISALLOWED_OPERATION ->
            OttFailureCategory.DRM_PERMANENT to false

        PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED -> when {
            httpCode != null && (httpCode in 400..404 || httpCode == 410 || httpCode == 451) ->
                OttFailureCategory.DRM_PERMANENT to false
            httpCode == 408 || httpCode == 429 || (httpCode != null && httpCode in 500..599) ->
                OttFailureCategory.DRM_RECOVERABLE to true
            httpCode == null && isTransientIoCause ->
                OttFailureCategory.DRM_RECOVERABLE to true
            else -> OttFailureCategory.DRM_PERMANENT to false
        }

        PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED,
        PlaybackException.ERROR_CODE_IO_NO_PERMISSION ->
            OttFailureCategory.UNSUPPORTED_RESPONSE to false

        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
            OttFailureCategory.CONTENT_UNAVAILABLE to false

        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> when {
            // CDN HTTP 401/403 is not proof of Jio subscription denial unless Jio's API returned denial.
            httpCode == 401 || httpCode == 403 -> OttFailureCategory.HTTP_ACCESS_REFUSED to false
            httpCode == 400 || httpCode == 404 || httpCode == 410 -> OttFailureCategory.CONTENT_UNAVAILABLE to false
            httpCode == 408 || httpCode == 429 || (httpCode != null && httpCode in 500..599) ->
                OttFailureCategory.NETWORK_OR_TIMEOUT to true
            else -> OttFailureCategory.CONTENT_UNAVAILABLE to false
        }

        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
        PlaybackException.ERROR_CODE_TIMEOUT ->
            OttFailureCategory.NETWORK_OR_TIMEOUT to true

        else -> OttFailureCategory.NON_RECOVERABLE_OTHER to false
    }
    return OttErrorClassification(
        category = category,
        isRecoverable = recoverable,
        httpCode = httpCode,
        host = host,
        causeSummary = causeSummary,
    )
}

internal data class ThrowableChainSummary(
    val httpCode: Int?,
    val host: String?,
    val isTransientIo: Boolean,
    val causes: String,
)

@UnstableApi
internal fun summarizeThrowableChain(root: Throwable, skipSelfInCauses: Boolean): ThrowableChainSummary {
    val chain = generateSequence<Throwable>(root) { it.cause }.take(7).toList()
    var httpCode: Int? = null
    var host: String? = null
    var transientIo = false
    for (t in chain) {
        when (t) {
            is HttpDataSource.InvalidResponseCodeException -> {
                if (httpCode == null) httpCode = t.responseCode
                if (host == null) host = runCatching { t.dataSpec.uri.host?.takeIf { it.isNotBlank() } }.getOrNull()
            }
            is HttpDataSource.HttpDataSourceException -> {
                if (host == null) host = runCatching { t.dataSpec.uri.host?.takeIf { it.isNotBlank() } }.getOrNull()
            }
            is MediaDrmCallbackException -> {
                if (host == null) {
                    host = runCatching {
                        (t.uriAfterRedirects.host ?: t.dataSpec.uri.host)?.takeIf { it.isNotBlank() }
                    }.getOrNull()
                }
            }
        }
        if (t is SocketTimeoutException || t is ConnectException || t is UnknownHostException ||
            (t is IOException && t !is HttpDataSource.InvalidResponseCodeException)
        ) {
            transientIo = true
        }
    }
    val causes = (if (skipSelfInCauses) chain.drop(1) else chain)
        .mapNotNull { it::class.simpleName }
        .joinToString("->")
    return ThrowableChainSummary(httpCode = httpCode, host = host, isTransientIo = transientIo, causes = causes)
}

@UnstableApi
fun describeHttpFailureDetails(root: Throwable?): String {
    if (root == null) return ""
    var cur: Throwable? = root
    val seen = HashSet<Throwable>()
    while (cur != null && seen.add(cur)) {
        if (cur is HttpDataSource.InvalidResponseCodeException) {
            val safePath = runCatching { cur.dataSpec.uri.path?.takeIf { it.isNotBlank() } }.getOrNull() ?: "/"
            val hdrKeys = cur.headerFields.keys
                .filterNotNull()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .sorted()
                .take(12)
                .joinToString(",")
                .ifEmpty { "none" }
            val wwwAuthScheme = cur.headerFields.entries
                .firstOrNull { it.key.equals("www-authenticate", ignoreCase = true) }
                ?.value?.firstOrNull()
                ?.trim()
                ?.substringBefore(' ')
                ?.takeIf { it.isNotBlank() }
                ?: "none"
            val bodySummary = classifySafeErrorBody(cur.responseBody)
            return "path=$safePath respHdrKeys=[$hdrKeys] wwwAuth=$wwwAuthScheme bodyBytes=${cur.responseBody.size} $bodySummary"
        }
        cur = cur.cause
    }
    return ""
}

private val ALLOWLISTED_STRING_ERROR_CODES = setOf(
    "unauthorized", "unauthenticated", "forbidden", "access_denied",
    "missing_token", "token_missing", "token_required", "invalid_token",
    "expired", "token_expired", "missing_header", "missing_auth",
    "invalid_signature", "signature_invalid", "bad_request", "not_found",
    "err_auth", "err_unauthorized", "auth_failed", "auth_error",
)

internal fun classifySafeErrorBody(bodyBytes: ByteArray): String {
    if (bodyBytes.isEmpty()) return "errType=empty errCode=none errCat=empty"
    val sample = String(bodyBytes.copyOf(minOf(bodyBytes.size, 512)), Charsets.UTF_8).trim()
    if (sample.isEmpty()) return "errType=blank errCode=none errCat=empty"
    val lower = sample.lowercase()
    val errType = when {
        sample.startsWith("{") -> "json"
        sample.startsWith("<") -> "xml_or_html"
        else -> "text"
    }
    val jsonKeys = if (sample.startsWith("{")) {
        Regex("\"([A-Za-z0-9_\\-]{1,32})\"\\s*:")
            .findAll(sample)
            .map { it.groupValues[1] }
            .distinct()
            .take(6)
            .joinToString(",")
            .ifEmpty { "none" }
    } else "none"
    val numericCode = Regex("\"code\"\\s*:\\s*\"?(-?\\d{1,6})\\b", RegexOption.IGNORE_CASE)
        .find(sample)
        ?.groupValues?.getOrNull(1)
    val stringCode = if (numericCode == null) {
        Regex("\"code\"\\s*:\\s*\"([A-Za-z0-9_.-]{1,32})\"", RegexOption.IGNORE_CASE)
            .find(sample)
            ?.groupValues?.getOrNull(1)
            ?.lowercase()
            ?.let { if (it in ALLOWLISTED_STRING_ERROR_CODES) it else "str_len_${it.length}" }
    } else null
    val errCode = numericCode ?: stringCode ?: "none"
    val combined = if (stringCode != null && stringCode !in setOf("none") && !stringCode.startsWith("str_len_")) {
        "$lower $stringCode"
    } else lower
    val errCat = when {
        combined.contains("missing") && combined.contains("token") -> "missing_token"
        combined.contains("missing") && combined.contains("cookie") -> "missing_cookie"
        combined.contains("missing") && (combined.contains("authorization") || combined.contains("header")) -> "missing_auth_header"
        combined.contains("missing") && (combined.contains("sig") || combined.contains("key-pair")) -> "missing_signature"
        combined.contains("missing") && (combined.contains("param") || combined.contains("key") || combined.contains("field")) -> "missing_param"
        combined.contains("token") && (combined.contains("required") || combined.contains("needed") || combined.contains("not found") || combined.contains("not provided") || combined.contains("absent")) -> "token_required"
        combined.contains("header") && (combined.contains("required") || combined.contains("needed") || combined.contains("not found") || combined.contains("not provided")) -> "header_required"
        (combined.contains("authentication") || combined.contains("authorization") || combined.contains("auth")) &&
            (combined.contains("required") || combined.contains("failed") || combined.contains("error") || combined.contains("invalid") || combined.contains("denied")) -> "auth_failed"
        combined.contains("not authorized") || combined.contains("not_authorized") -> "not_authorized"
        combined.contains("expir") -> "expired"
        combined.contains("invalid") && (combined.contains("token") || combined.contains("jwt") || combined.contains("bearer")) -> "invalid_token"
        combined.contains("invalid") && (combined.contains("sig") || combined.contains("hmac")) -> "invalid_signature"
        combined.contains("invalid") && combined.contains("header") -> "invalid_header"
        combined.contains("invalid") && (combined.contains("key") || combined.contains("param") || combined.contains("request")) -> "invalid_request"
        combined.contains("jwt") -> "jwt_error"
        combined.contains("unauthenticated") -> "unauthenticated"
        combined.contains("unauthoriz") -> "unauthorized"
        combined.contains("access denied") || combined.contains("not allowed") || combined.contains("not permitted") || combined.contains("denied") -> "access_denied"
        combined.contains("permission") -> "permission_denied"
        combined.contains("subscri") || combined.contains("entitl") -> "entitlement_denied"
        combined.contains("forbidden") -> "forbidden"
        (combined.contains("geo") || combined.contains("country") || combined.contains("region") || combined.contains("ip")) &&
            (combined.contains("block") || combined.contains("restrict") || combined.contains("allow")) -> "geo_or_ip_blocked"
        combined.contains("block") || combined.contains("reject") -> "blocked"
        combined.contains("malform") -> "malformed"
        combined.contains("not found") -> "not_found"
        combined.contains("bad request") -> "bad_request"
        else -> "other"
    }
    return "errType=$errType errJsonKeys=[$jsonKeys] errCode=$errCode errCat=$errCat"
}

@UnstableApi
fun classifyPlaybackException(error: PlaybackException): OttErrorClassification {
    val summary = summarizeThrowableChain(error, skipSelfInCauses = true)
    return classifyOttErrorCode(
        errorCode = error.errorCode,
        httpCode = summary.httpCode,
        isTransientIoCause = summary.isTransientIo,
        host = summary.host,
        causeSummary = summary.causes,
    )
}

fun canAutoRetryOtt(
    isRecoverable: Boolean,
    autoRetriesUsed: Int,
    hasRenderedFirstFrame: Boolean,
    elapsedMs: Long,
    deadlineMs: Long = OTT_INITIAL_DEADLINE_MS,
): Boolean {
    if (!isRecoverable || autoRetriesUsed >= OTT_MAX_AUTO_RETRIES) return false
    return hasRenderedFirstFrame || elapsedMs < deadlineMs
}

fun shouldRunOttWatchdogKick(
    manifestLoaded: Boolean,
    hasRenderedFirstFrame: Boolean,
    kickCount: Int,
): Boolean = manifestLoaded && !hasRenderedFirstFrame && kickCount < 1

fun ottDeadlineRemainingMs(
    startMs: Long,
    nowMs: Long,
    deadlineMs: Long = OTT_INITIAL_DEADLINE_MS,
): Long = (deadlineMs - (nowMs - startMs).coerceAtLeast(0L)).coerceAtLeast(0L)

/**
 * Returns the resolve timeout for an OTT load attempt, or null if the initial 25s startup
 * deadline has expired before the first frame rendered. Once the first frame has rendered,
 * post-start recovery always receives a fresh per-attempt timeout instead of reusing startup time.
 */
fun ottResolveTimeoutMs(
    firstFrameRendered: Boolean,
    startElapsedMs: Long,
    nowElapsedMs: Long,
    attemptTimeoutMs: Long = 12_000L,
    deadlineMs: Long = OTT_INITIAL_DEADLINE_MS,
): Long? {
    if (firstFrameRendered) return attemptTimeoutMs
    val remaining = ottDeadlineRemainingMs(startElapsedMs, nowElapsedMs, deadlineMs)
    return if (remaining < 400L) null else minOf(attemptTimeoutMs, remaining)
}

fun computeTokenRefreshDelayMs(expSec: Long, nowMs: Long): Long {
    val nowSec = nowMs / 1000L
    return if (expSec > 0L) ((expSec - nowSec - 15L) * 1000L).coerceIn(5_000L, 110_000L) else 60_000L
}

/**
 * Runs the OTT token refresh loop without exiting before async stream resolution delivers the
 * first token. Stops cleanly when the resolved stream carries no expiring token.
 */
suspend fun ottTokenRefreshLoop(
    waitForResolvedToken: suspend () -> Unit,
    currentToken: () -> String,
    extractExpiryEpochSec: (String) -> Long,
    nowMs: () -> Long,
    delayMs: suspend (Long) -> Unit,
    isPlaybackActive: () -> Boolean,
    refreshToken: suspend () -> String?,
    onTokenUpdated: (String) -> Unit,
) {
    waitForResolvedToken()
    while (currentCoroutineContext().isActive) {
        val expSec = extractExpiryEpochSec(currentToken())
        if (expSec <= 0L) return
        delayMs(computeTokenRefreshDelayMs(expSec, nowMs()))
        if (!currentCoroutineContext().isActive) return
        if (!isPlaybackActive()) continue
        val newToken = refreshToken() ?: continue
        if (!currentCoroutineContext().isActive) return
        if (newToken.isEmpty()) return
        onTokenUpdated(newToken)
    }
}

/**
 * Accepts a refreshed OTT token only when [newUrl] still targets [currentBaseUrl] (ignoring query).
 * Returning null lets [ottTokenRefreshLoop] preserve the current token and retry on the next cycle.
 */
fun acceptRefreshedOttToken(
    currentBaseUrl: String?,
    newUrl: String,
    extractToken: (String) -> String,
): String? {
    if (currentBaseUrl.isNullOrBlank() || newUrl.substringBefore('?') != currentBaseUrl) return null
    return extractToken(newUrl)
}

/**
 * One-time post-first-frame recovery allowance for CDN HTTP 401/403 during OTT playback.
 * Never retries pre-first-frame 401/403, subscription/entitlement denials, or DRM errors.
 * Tracks [inFlight] separately from [consumed] so a failed recovery resolve surfaces immediately
 * without cascading into ordinary network retries. Call [reset] only for a new attempt or title.
 */
class OttAuthRecoveryState(
    var consumed: Boolean = false,
    var inFlight: Boolean = false,
) {
    fun tryConsume(classified: OttErrorClassification, hasRenderedFirstFrame: Boolean): Boolean {
        if (consumed || inFlight || !hasRenderedFirstFrame) return false
        if (classified.category != OttFailureCategory.HTTP_ACCESS_REFUSED) return false
        if (classified.httpCode != 401 && classified.httpCode != 403) return false
        consumed = true
        inFlight = true
        return true
    }

    /** Clears [inFlight] after its resolve finishes (or cancels) while keeping [consumed]. */
    fun finishAttempt(): Boolean {
        val wasInFlight = inFlight
        inFlight = false
        return wasInFlight
    }

    /** Returns whether a post-first-frame resolve failure may schedule an ordinary retry. */
    fun shouldRetryPostStartFailure(recoverable: Boolean, retriesUsed: Int, maxRetries: Int = 3): Boolean {
        if (finishAttempt()) return false
        return recoverable && retriesUsed < maxRetries
    }

    fun reset() {
        consumed = false
        inFlight = false
    }
}

/** Scopes resume state by provider + item ID so identical IDs across providers never collide. */
fun ottResumeKey(providerId: String?, itemId: String?): String? =
    itemId?.let { "${providerId.orEmpty()}\u0000$it" }

/**
 * In-memory per-title playback position for OTT recovery and lifecycle restores.
 */
class OttResumeState(
    initialTitleId: String? = null,
    initialPositionMs: Long = C.TIME_UNSET,
) {
    var titleId: String? = initialTitleId
        private set
    var positionMs: Long = initialPositionMs
        private set

    fun resetForTitle(newTitleId: String?) {
        if (titleId != newTitleId) {
            titleId = newTitleId
            positionMs = C.TIME_UNSET
        }
    }

    fun clearPosition() {
        positionMs = C.TIME_UNSET
    }

    fun recordUserSeek(targetTitleId: String?, targetPositionMs: Long, isSeekable: Boolean) {
        if (targetTitleId == null || !isSeekable || targetPositionMs == C.TIME_UNSET) return
        titleId = targetTitleId
        positionMs = if (targetPositionMs <= 0L) C.TIME_UNSET else targetPositionMs
    }

    fun capture(currentTitleId: String?, currentPositionMs: Long, isSeekable: Boolean, hasEnded: Boolean): Boolean {
        if (currentTitleId == null) return false
        if (hasEnded) {
            if (titleId == currentTitleId) positionMs = C.TIME_UNSET
            return false
        }
        if (!isSeekable) return false
        if (currentPositionMs == C.TIME_UNSET || currentPositionMs <= 0L) return false
        titleId = currentTitleId
        positionMs = currentPositionMs
        return true
    }

    fun positionToRestore(targetTitleId: String?, isSeekable: Boolean): Long {
        if (targetTitleId == null || !isSeekable || titleId != targetTitleId) return C.TIME_UNSET
        return positionMs.takeIf { it != C.TIME_UNSET && it > 0L } ?: C.TIME_UNSET
    }
}
