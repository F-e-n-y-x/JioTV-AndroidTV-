package com.fenyx.jtv.player

/** How far behind live a channel plays: enough to ride out short network hiccups. */
internal const val LIVE_OFFSET_MS = 20_000L

/**
 * Channels Jio only passes on from a partner (the 9X music channels, B4U) come from ".../HLSPartner/...". Jio's CDN
 * doesn't keep them, so a 6 s piece takes 2 s to arrive and at times 9 s, its list up to 5 s: 20 s behind live ran
 * dry every few minutes. Their list holds 60 s, so this still leaves room behind the player.
 */
internal const val PARTNER_LIVE_OFFSET_MS = 36_000L

internal fun liveOffsetMs(streamUrl: String): Long = if (isPartnerStream(streamUrl)) PARTNER_LIVE_OFFSET_MS else LIVE_OFFSET_MS

/**
 * Now and then such a request is never answered. The slowest that was took 5 s, so after this long it is dropped and
 * asked again; the usual 15 s would use up most of the buffer.
 */
internal const val PARTNER_READ_TIMEOUT_MS = 7_000

internal fun isPartnerStream(url: String): Boolean = url.substringBefore('?').contains("/HLSPartner/", ignoreCase = true)

/**
 * How far playback at [offsetMs] is behind where the channel plays when live ([targetMs]). Partner channels start at
 * the beginning of a 6 s piece and slowly, so that much is where they normally sit, not a rewind.
 */
internal fun behindLiveMs(offsetMs: Long, targetMs: Long): Long =
    (offsetMs - targetMs - if (targetMs >= PARTNER_LIVE_OFFSET_MS) 6_000L else 0L).coerceAtLeast(0L)
