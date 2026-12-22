package com.fenyx.jtv.player

import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager
import androidx.media3.exoplayer.source.preload.PreloadException
import androidx.media3.exoplayer.source.preload.PreloadManagerListener
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import com.fenyx.jtv.data.FastZap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Fast channel switching (Settings → Fast channel switching, [FastZap]): keeps the channels a zap
 * up/down would land on preloaded in Media3's [DefaultPreloadManager] — manifest read, tracks picked,
 * DRM keys fetched and [FastZap.PRELOAD_MS] of media loaded — so the zap hands that source to the
 * player instead of starting from nothing. Network and memory only: no second player or decoder.
 *
 * Each preloaded source carries its own stream token until a zap plays it: [take] then flips the
 * source's hand-over flag, so its requests use the screen's live token holder from then on (the zap has
 * just put this same stream's token there, and the refresh loop keeps it fresh).
 *
 * Main thread only, except [currentIndex] (read by the preload manager's status control).
 */
@UnstableApi
class ZapPreloader internal constructor(
    private val manager: DefaultPreloadManager,
    private val trackSelectors: List<DefaultTrackSelector>,
) {
    private class Entry(val url: String, val item: MediaItem, val handedOver: AtomicBoolean)

    private val entries = HashMap<String, Entry>()
    // Media items whose preload finished. Only those are handed to the player: a source whose preload
    // hasn't run yet started slower than a fresh one in testing (and Media3 1.11 has hand-off races
    // for still-preparing periods), so an unfinished preload is skipped and the zap loads normally.
    private val completed = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<MediaItem, Boolean>())
    private val handedItems = mutableListOf<MediaItem>()

    /** List index of the channel playing; neighbours have other indices. */
    @Volatile var currentIndex = -1
        private set

    init {
        manager.addListener(object : PreloadManagerListener {
            override fun onCompleted(mediaItem: MediaItem) {
                completed.add(mediaItem)
                android.util.Log.d(TAG, "Preloaded ${mediaItem.mediaId}")
            }
            override fun onError(error: PreloadException) {
                android.util.Log.w(TAG, "Preload failed: ${error.message}")
            }
        })
    }

    /** Whether [channelId] is already preloaded from [url]. */
    fun has(channelId: String, url: String): Boolean = entries[channelId]?.url == url

    /**
     * Preloads [channelId] from [url] (at list index [rank]) with the source [build] makes, replacing an
     * older preload of it. [player]'s track parameters (quality, language) are copied first, so the
     * preloaded tracks are the ones the player would pick. [build] gets the source's hand-over flag.
     */
    fun preload(channelId: String, url: String, rank: Int, playingIndex: Int, player: ExoPlayer, build: (handedOver: AtomicBoolean) -> MediaSource) {
        if (has(channelId, url)) return
        entries.remove(channelId)?.let { completed.remove(it.item); manager.remove(it.item) }
        val params = player.trackSelectionParameters
        trackSelectors.filter { it !== player.trackSelector }.forEach { it.setParameters(params) }
        val handedOver = AtomicBoolean(false)
        val source = build(handedOver)
        manager.add(source, rank)
        entries[channelId] = Entry(url, source.mediaItem, handedOver)
        // add() only registers the source: invalidate() is what starts (or re-ranks) the preloading.
        currentIndex = playingIndex
        manager.setCurrentPlayingIndex(playingIndex)
        manager.invalidate()
    }

    /**
     * The preloaded source for [channelId] if its preload finished from exactly [url] (the zap's own
     * URL), else null. Call it right after the live token holder got this stream's token.
     */
    fun take(channelId: String, url: String): MediaSource? {
        val e = entries[channelId]?.takeIf { it.url == url && it.item in completed } ?: return null
        val source = manager.getMediaSource(e.item) ?: return null
        entries.remove(channelId)
        completed.remove(e.item)
        e.handedOver.set(true)
        handedItems.add(e.item)
        return source
    }

    fun setPlaying(index: Int) {
        if (index == currentIndex) return
        currentIndex = index
        manager.setCurrentPlayingIndex(index)
        manager.invalidate()
    }

    /**
     * Drops the sources a zap took. Call it once the player has let go of them (after `stop()` or
     * `clearMediaItems()`): a source preloaded before stays prepared after the player releases it until
     * the manager removes it, and would otherwise keep refreshing its live manifest with the next
     * channel's token.
     */
    fun dropHanded() {
        handedItems.forEach { manager.remove(it) }
        handedItems.clear()
    }

    /** Drops preloads not in [keep] and sources a zap took that are no longer playing. */
    fun prune(keep: Set<String>, playing: MediaItem?) {
        entries.keys.filter { it !in keep }.forEach { k -> entries.remove(k)?.let { completed.remove(it.item); manager.remove(it.item) } }
        handedItems.filter { it != playing }.forEach { manager.remove(it) }
        handedItems.retainAll { it == playing }
    }

    fun release() {
        entries.clear()
        handedItems.clear()
        completed.clear()
        manager.release()
    }

    companion object {
        private const val TAG = "ZapPreloader"

        /** [FastZap.deviceAllows] with this device's readings. */
        fun deviceAllows(context: android.content.Context, mode: String): Boolean {
            val am = context.getSystemService(android.app.ActivityManager::class.java)
            val mem = android.app.ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
            return FastZap.deviceAllows(mode, lowRam = am?.isLowRamDevice ?: true, totalMemBytes = mem.totalMem)
        }

        /** True on mobile data, a hotspot or any network Android calls metered (or when unknown). */
        fun meteredNow(context: android.content.Context): Boolean =
            context.getSystemService(android.net.ConnectivityManager::class.java)?.isActiveNetworkMetered ?: true
    }
}
