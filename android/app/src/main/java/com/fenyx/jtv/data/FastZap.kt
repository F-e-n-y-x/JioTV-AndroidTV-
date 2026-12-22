package com.fenyx.jtv.data

/**
 * Settings → Fast channel switching: while a channel plays, the channels a zap up/down would land on
 * are preloaded (manifest, DRM keys and a few seconds of video) so the zap starts from there.
 *
 * - [MODE_AUTO] (default): only on a device that isn't marked low-RAM and has about 2 GB or more, and
 *   only while the network isn't metered (mobile data, hotspot).
 * - [MODE_ON]: always, also on weak devices and metered networks.
 * - [MODE_OFF]: never; the player is built exactly as without the feature.
 *
 * Pure Kotlin so the decisions are unit-tested; the Android readings come from the caller.
 */
object FastZap {
    const val MODE_AUTO = "auto"
    const val MODE_ON = "on"
    const val MODE_OFF = "off"
    val MODES = listOf(MODE_AUTO, MODE_ON, MODE_OFF)

    /** 1.8 GB, so boxes sold as "2 GB" (which report a little less) qualify. */
    const val MIN_TOTAL_MEM_BYTES = 1_800L * 1024 * 1024

    /** How much of each neighbour is loaded ahead. */
    const val PRELOAD_MS = 3_000L

    /** How often the neighbours are checked again (a renewed link needs a new preload). */
    const val RECHECK_MS = 30_000L

    fun mode(stored: String?): String = stored?.takeIf { it in MODES } ?: MODE_AUTO

    /** Whether the player is built with the preloader at all (fixed for the player's lifetime). */
    fun deviceAllows(mode: String, lowRam: Boolean, totalMemBytes: Long): Boolean = when (mode) {
        MODE_OFF -> false
        MODE_ON -> true
        else -> !lowRam && totalMemBytes >= MIN_TOTAL_MEM_BYTES
    }

    /** Whether to preload right now (checked before every round). */
    fun mayPreloadNow(mode: String, metered: Boolean): Boolean = when (mode) {
        MODE_OFF -> false
        MODE_ON -> true
        else -> !metered
    }

    /**
     * Jio-style live streams only: not ClearKey (`jwk:`), not own-playlist links whose format is
     * detected at play time, and not per-programme schedule files.
     */
    fun canPreload(sd: JioApiClient.StreamData): Boolean =
        !sd.detectType && !sd.licenseUrl.startsWith("jwk:") && StreamUrlCache.isCacheable(sd.streamUrl)
}
