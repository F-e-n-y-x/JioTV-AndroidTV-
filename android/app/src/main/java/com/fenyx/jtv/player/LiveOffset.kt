package com.fenyx.jtv.player

/** How far behind live a channel plays: enough to ride out short network hiccups. */
internal const val LIVE_OFFSET_MS = 20_000L

/**
 * Channels Jio only passes on from a partner (the 9X music channels, B4U) come from ".../HLSPartner/...". Jio's CDN
 * doesn't keep them, so a 6 s piece takes 2 s to arrive and at times 9 s, its list up to 5 s: 20 s behind live ran
 * dry every few minutes. Their list holds 60 s, so this still leaves room behind the player.
 */
internal const val PARTNER_LIVE_OFFSET_MS = 36_000L

internal fun liveOffsetMs(streamUrl: String): Long =
    if (streamUrl.substringBefore('?').contains("/HLSPartner/", ignoreCase = true)) PARTNER_LIVE_OFFSET_MS else LIVE_OFFSET_MS
