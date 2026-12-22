package com.fenyx.jtv.data

import androidx.compose.runtime.Immutable

@Immutable
data class Channel(
    val id: String,
    val name: String,
    val logoUrl: String,
    val group: String,
    val streamUrl: String,
    val isDrm: Boolean = false,
    val channelNumber: Int = 0,
    val licenseUrl: String? = null,
    val language: String = "English",
    val isCatchup: Boolean = false,
    /** Jio's set-top-box channel number (v3.1 `stbChannelNumber`), 0 when the list has none. */
    val stbNumber: Int = 0,
    /** v3.1 `is_premium`. */
    val isPremium: Boolean = false,
    /** v3.1 `plan_type` ("free", "premium", ...), "" when absent. */
    val planType: String = "",
    /**
     * v3.1 `business_type` ("free", "jio", "premium"), "" when absent. "premium" is the reliable "paid
     * add-on" flag: `is_premium` is also true for many channels every Jio plan includes.
     */
    val businessType: String = "",
    /** Jio API declared aspect ratio ("4x3", "16x9"), "" when absent. */
    val aspectRatio: String = "",
    /** Own-playlist id, "" for JioTV (and the bundled third-party channels that stand in for Jio's). */
    val source: String = "",
    /** Number shown and dialled for an own-playlist channel (its tvg-chno, else position); 0 = [channelNumber]. */
    val dialNumber: Int = 0,
)

/** The number the user sees and dials: a playlist's own number, else Jio's channel number. */
val Channel.shownNo: Int get() = if (dialNumber > 0) dialNumber else channelNumber

/**
 * List order everywhere a mixed list is shown: Jio's channels by number, then each playlist's channels in
 * the playlist's own order (its tvg-chno or position). Their internal ids come from a hash, so sorting by
 * [Channel.channelNumber] scattered a playlist's channels.
 */
val ChannelListOrder: Comparator<Channel> =
    compareBy<Channel> { it.source.isNotEmpty() }.thenBy { it.source }.thenBy { it.shownNo }.thenBy { it.channelNumber }

/**
 * A paid add-on outside the usual Jio plans (v3.1 `business_type` "premium"). [Channel.isPremium] is not
 * this: it is also set on many channels every plan includes.
 */
val Channel.isPaidAddOn: Boolean get() = businessType.equals("premium", ignoreCase = true)
