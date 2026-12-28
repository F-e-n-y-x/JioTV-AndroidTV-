package com.fenyx.jtv.player

import android.content.Context
import androidx.annotation.MainThread
import androidx.media3.common.util.UnstableApi
import com.fenyx.jtv.data.FastZap
import com.fenyx.jtv.data.JioApiClient
import com.fenyx.jtv.ui.player.applyTrackPrefs
import com.fenyx.jtv.ui.player.preloadSource

/**
 * Faster first play: while the user browses Home, the player is built ahead and the channel they rest
 * on is preloaded into it (manifest, DRM keys, first seconds). Opening the channel hands that player
 * over, so those steps no longer start only after the press. At most one player exists: nothing is
 * built while the player screen has one. Same device rules and setting as fast channel switching.
 */
@UnstableApi
@MainThread
object WarmPlayer {
    data class Config(val tunneling: Boolean, val hardwareOnly: Boolean, val bufferSec: Int, val fastZapMode: String)

    /** A rested-on channel is dropped after this long: a live preload keeps re-reading its manifest. */
    const val KEEP_MS = 60_000L

    private var built: JioExoPlayerFactory.Built? = null
    private var config: Config? = null
    private var playing: JioExoPlayerFactory.Built? = null

    /** The player for the player screen: the warm one when it fits [c], else a new one. */
    fun open(context: Context, c: Config, language: String): JioExoPlayerFactory.Built {
        val b = built?.takeIf { config == c }
        if (b != null) built = null else release()
        return (b ?: create(context, c, language)).also { playing = it }
    }

    /** Releases any idle warm player and records an externally created player (e.g. OTT) as active. */
    fun adopt(b: JioExoPlayerFactory.Built): JioExoPlayerFactory.Built {
        release()
        return b.also { playing = it }
    }

    /** The player screen released [b]. */
    fun closed(b: JioExoPlayerFactory.Built) { if (playing === b) playing = null }

    /** Builds the player if it is allowed here; false when there is nothing to preload into. */
    fun prepare(context: Context, c: Config, quality: String, language: String): Boolean {
        if (playing != null || !ZapPreloader.deviceAllows(context, c.fastZapMode)) return false
        if (built != null && config != c) release()
        val b = built ?: create(context.applicationContext, c, language).also { built = it; config = c }
        b.player.applyTrackPrefs(quality, language)
        return true
    }

    /** Preloads [id] from [sd] in place of the channel rested on before. */
    fun preload(context: Context, id: String, name: String, sd: JioApiClient.StreamData) {
        val b = built ?: return
        val pre = b.preloader ?: return
        if (!FastZap.canPreload(sd)) return
        pre.prune(setOf(id), null)
        pre.preload(id, sd.streamUrl, rank = 1, playingIndex = 0, b.player) { handedOver ->
            preloadSource(context.applicationContext, id, name, sd, handedOver, b.token, b.keyHeaders)
        }
    }

    /** Drops the preloaded channel, keeps the player. */
    fun dropPreload() { built?.preloader?.prune(emptySet(), null) }

    /** Frees the warm player (app in the background); the one on screen is not touched. */
    fun release() {
        built?.let { it.player.release(); it.preloader?.release() }
        built = null
        config = null
    }

    private fun create(context: Context, c: Config, language: String) = JioExoPlayerFactory.create(
        context, language, tunneling = c.tunneling, hardwareOnly = c.hardwareOnly, maxBufferSec = c.bufferSec,
        fastZap = ZapPreloader.deviceAllows(context, c.fastZapMode),
    )
}
