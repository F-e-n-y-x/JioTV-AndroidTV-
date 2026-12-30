package com.fenyx.jtv.ui.player

import com.fenyx.jtv.ui.main.MainViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

/** A channel that has shown nothing this long after the zap (or Retry) stops loading and says so. */
internal const val ZapDeadlineMs = 25_000L

/** One stream-address request (outside link + Jio's geturl) may take this long, then it counts as failed. */
internal const val StreamFetchTimeoutMs = 12_000L

class StreamFetchTimeoutException(ms: Long) : Exception("No stream address after ${ms / 1000} s")

/** Where [fetchWithin] runs the request, so a thread stuck in a blocking read can't hold the caller. */
private val fetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/**
 * Runs [block] (a stream-address request) for at most [ms]. A timeout, or an exception, comes back as a
 * failed Result, so the player treats it like any other failed load. The request runs apart from the
 * caller: Jio's requests block their thread (HttpURLConnection) and would otherwise hold the caller
 * past the timeout. Cancelling the caller (a zap) still cancels the request.
 */
internal suspend fun <T> fetchWithin(ms: Long, block: suspend () -> Result<T>): Result<T> {
    val job = fetchScope.async { block() }
    return try {
        withTimeoutOrNull(ms) { job.await() } ?: run {
            job.cancel()
            Result.failure(StreamFetchTimeoutException(ms))
        }
    } catch (e: CancellationException) {
        job.cancel()
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}

/**
 * #60: a retry is under way and the stream it replaces was the outside (third-party) link, which never
 * played this zap: that link is dead, so the retry must not go back to it.
 */
internal fun outsideLinkFailed(retrying: Boolean, via: String, reachedReady: Boolean): Boolean =
    retrying && !reachedReady && via.contains("third-party")

/**
 * Jio's own stream failed for a channel a third-party feed carries: ask the outside link instead? Only
 * while that link isn't known dead this zap ([outsideFailed]); otherwise Jio's answer (e.g. "not in
 * your plan") is shown straight away instead of cycling between the two. [forgetOwnMemory] drops the
 * 15-minute "use Jio's own" memory; it is called only when that memory is why Jio was asked.
 */
internal fun retryOutsideLink(
    thirdPartyChannel: Boolean,
    outsideFailed: Boolean,
    ownOnly: Boolean,
    forgetOwnMemory: () -> Boolean,
): Boolean = thirdPartyChannel && !outsideFailed && (ownOnly || forgetOwnMemory())

/** Failed (5xx) tries for a channel's playlist before it is called offline: about 4 s with the player's backoff. */
internal const val JioDownTries = 4

/** Whether [code], seen [failures] times for a channel that hasn't started, means Jio's server is down for it. */
internal fun downAtJio(code: Int, failures: Int): Boolean = code in 500..599 && failures >= JioDownTries

/**
 * #97: a channel whose server at times goes quiet ([quietServer]: playlist channels, and the 9X and B4U ones Jio
 * passes on) was playing and has run out of video. The link has to be opened again, as changing channel and back
 * does. Audio kicks only help while there is video to play.
 */
internal fun stallNeedsReload(quietServer: Boolean, bufferedMs: Long): Boolean = quietServer && bufferedMs < 1_000

/**
 * The player's categories, in order. A channel opened from Search plays from the "nothing hidden" list, which
 * has the same name as "All channels", so it takes that place instead of standing beside it.
 */
internal fun playerGroups(groups: List<String>, current: String?): List<String> = buildList {
    if (MainViewModel.GROUP_FAVORITES in groups) add(MainViewModel.GROUP_FAVORITES)
    add(if (current == MainViewModel.GROUP_ALL_GLOBAL) current else MainViewModel.GROUP_ALL)
    groups.forEach { if (it != MainViewModel.GROUP_FAVORITES && it != MainViewModel.GROUP_ALL) add(it) }
    current?.let { if (it !in this && it != MainViewModel.GROUP_ALL) add(0, it) }
}

/** #97: a playlist channel that was playing is opened again for this long before the error is shown. */
internal const val ReopenForMs = 90_000L

/** Seconds before each new try; the last one repeats. The first is at once: many servers simply end the stream. */
private val REOPEN_WAITS_S = longArrayOf(0, 1, 2, 3, 5, 8, 10)

/**
 * #97: a playlist channel's stream ended, failed or went quiet. How long to wait before opening its link again,
 * or null to stop and show the error. [tries] and [troubleMs] (since the first of them) count from the last
 * steady playback. A server that cuts the stream often refuses new connections for several seconds, so five
 * quick tries were used up before it answered again. A channel that never [played] is most likely dead:
 * five tries, as for any other channel, and only two when its server says the link is [gone].
 */
internal fun reopenWaitMs(tries: Int, troubleMs: Long, played: Boolean, gone: Boolean = false): Long? = when {
    !played && gone && tries >= 1 -> null
    !played -> if (tries < 5) 800L * (tries + 1) else null
    troubleMs >= ReopenForMs -> null
    else -> REOPEN_WAITS_S[tries.coerceIn(0, REOPEN_WAITS_S.lastIndex)] * 1_000
}

/** The player could not read the stream as the type it was opened as (Media3's PARSING errors). */
internal fun isWrongFormat(errorCode: Int): Boolean = errorCode in 3001..3004

/** How long an empty player may load before it counts as stuck: longer while it is still starting (or opening again). */
internal fun stuckAfterMs(started: Boolean, opening: Boolean): Long = if (started && !opening) 6_000 else 12_000

/**
 * Playback this long counts as recovered, so the next drop gets all its tries again. Short for playlist
 * channels: some sources drop every minute (#97), and each of those drops can be recovered.
 */
internal fun steadyMs(playlistChannel: Boolean): Long = if (playlistChannel) 15_000 else 60_000

/** Errors a missing internet connection can cause: named as that, and the channel loads again when the internet is back. */
private val INTERNET_ERRORS = setOf(
    com.fenyx.jtv.R.string.player_err_picture_stopped, com.fenyx.jtv.R.string.player_err_did_not_load, com.fenyx.jtv.R.string.player_err_offline,
    com.fenyx.jtv.R.string.player_err_no_replay, com.fenyx.jtv.R.string.player_err_source_down,
    com.fenyx.jtv.R.string.player_err_ott_did_not_load, com.fenyx.jtv.R.string.player_err_ott_timeout,
)
internal fun endsWithInternet(@androidx.annotation.StringRes message: Int): Boolean = message in INTERNET_ERRORS

/**
 * #97: may a neighbour be opened ahead while this channel plays? Not one of the same own playlist: many
 * providers allow one stream per login, and cut the channel being watched when a second one is opened.
 * [playing] and [neighbour] are channel sources ("" = JioTV); a [public] link has no login, so no such limit.
 */
internal fun mayOpenNeighbour(playing: String, neighbour: String, public: Boolean = false): Boolean = public || neighbour.isEmpty() || neighbour != playing

/** A playlist stream that plays this long without showing a picture is opened again. */
internal const val NoPictureMs = 10_000L

/** What to say on a black screen: [video] = the stream has a picture, [playable] = it can be shown, [locked] = its key is missing. */
@androidx.annotation.StringRes
internal fun noPictureNote(video: Boolean, playable: Boolean, locked: Boolean = false): Int? = when {
    !video -> com.fenyx.jtv.R.string.player_sound_only
    !playable && locked -> com.fenyx.jtv.R.string.player_locked
    !playable -> com.fenyx.jtv.R.string.player_no_picture_here
    else -> null
}

/** Did the server say this link doesn't exist (404, 410)? Refusals such as 403 can pass: another viewer, a slow login. */
internal fun linkGone(error: Throwable?): Boolean = generateSequence(error) { it.cause }.take(8)
    .any { (it as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode in setOf(404, 410) }
