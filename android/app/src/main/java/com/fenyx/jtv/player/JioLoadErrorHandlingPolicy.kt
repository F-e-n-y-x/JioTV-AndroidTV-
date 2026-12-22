package com.fenyx.jtv.player

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy

/**
 * Jio's live stream URLs carry a short-lived Akamai token (`__hdnea__`) that expires ~120s after it
 * is issued. When it expires the CDN returns HTTP 403/404 on segments, which the default policy
 * treats as NON-retryable -> a fatal player error -> the whole stream reloads ("loading" flash).
 *
 * This policy makes 403/404/410 retryable for a few attempts with a short backoff. Combined with the
 * ResolvingDataSource that rewrites every request with the latest refreshed token, the retried
 * request goes out with a valid token and succeeds — so playback continues without a visible reload.
 *
 * Outside (third-party) hosts are different: a relay answering 404/5xx is down, not waiting on a token,
 * and the default 6 retries (~15 s) only delayed the fallback to Jio's own stream (Sony channels, #55).
 * Their manifests fail at once; their segments get one quick retry for a passing blip.
 */
@UnstableApi
class JioLoadErrorHandlingPolicy(
    private val tokenRetryLimit: Int = 4
) : DefaultLoadErrorHandlingPolicy(/* minimumLoadableRetryCount = */ 6) {

    // Media3 asks for a fallback BEFORE a retry, and the default excludes the failing rendition for 60 s
    // on 403/404/410. For an expired token that only drops the picture quality, so retry instead.
    override fun getFallbackSelectionFor(
        fallbackOptions: LoadErrorHandlingPolicy.FallbackOptions,
        loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo
    ): LoadErrorHandlingPolicy.FallbackSelection? {
        val ex = loadErrorInfo.exception
        if (ex is HttpDataSource.InvalidResponseCodeException &&
            retryInsteadOfFallback(ex.responseCode, loadErrorInfo.errorCount, tokenRetryLimit, isJioHost(ex.dataSpec.uri.host))
        ) return null
        return super.getFallbackSelectionFor(fallbackOptions, loadErrorInfo)
    }

    internal companion object {
        fun retryInsteadOfFallback(code: Int, errorCount: Int, limit: Int, jioHost: Boolean = true): Boolean =
            jioHost && (code == 403 || code == 404 || code == 410) && errorCount <= limit

        /** Jio's own API/CDN hosts; an unknown (null) host keeps the Jio behaviour. */
        fun isJioHost(host: String?): Boolean {
            val h = host?.lowercase() ?: return true
            return h == "jio.com" || h.endsWith(".jio.com")
        }

        /**
         * Retry delay for a 404/410/5xx from an outside host, null for any other code (default handling).
         * Manifest: no retry, so the player falls back to Jio's own stream right away. Segment: one
         * quick retry.
         */
        fun outsideRetryDelayMs(code: Int, errorCount: Int, isManifest: Boolean): Long? {
            if (code != 404 && code != 410 && code !in 500..599) return null
            return if (!isManifest && errorCount <= 1) 500L else C.TIME_UNSET
        }
    }

    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val ex = loadErrorInfo.exception
        if (ex is HttpDataSource.InvalidResponseCodeException) {
            val code = ex.responseCode
            if (!isJioHost(ex.dataSpec.uri.host)) {
                val isManifest = loadErrorInfo.mediaLoadData.dataType == C.DATA_TYPE_MANIFEST
                outsideRetryDelayMs(code, loadErrorInfo.errorCount, isManifest)?.let { return it }
            }
            // The request already carried the newest token and that token is past its exp: retrying
            // can't help, so fail now and let the app fetch a new URL (or show why there is none).
            if (code == 403 && com.fenyx.jtv.data.JioApiClient.isStreamTokenExpired(ex.dataSpec.uri.toString())) {
                return C.TIME_UNSET
            }
            if (code == 403 || code == 404 || code == 410) {
                return if (loadErrorInfo.errorCount <= tokenRetryLimit) {
                    // Quick backoff; gives the token-refresh loop a beat to publish a fresh token.
                    500L * loadErrorInfo.errorCount
                } else {
                    C.TIME_UNSET // give up -> falls through to a fatal error (then app re-fetches)
                }
            }
        }
        return super.getRetryDelayMsFor(loadErrorInfo)
    }
}
