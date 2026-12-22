package com.fenyx.jtv.ui.main

import com.fenyx.jtv.data.Channel
import com.fenyx.jtv.data.ChannelLanguage

/**
 * The "all channels, nothing hidden" list (Search, and the player's list opened from it: [MainViewModel.GROUP_ALL_GLOBAL]),
 * sorted by number. With "Group language versions" on, language copies are one entry as on Home (#62).
 */
class GroupedGlobal(
    val channels: List<Channel>,
    /** Representative id -> its language copies (empty when grouping is off). */
    val variants: Map<String, List<ChannelLanguage.Variant>>,
) {
    private val repOf: Map<String, String> = buildMap { variants.forEach { (rep, vs) -> vs.forEach { put(it.channel.id, rep) } } }

    /** The entry that stands for channel [id] in [channels] (itself unless it is a grouped language copy). */
    fun representativeOf(id: String): String = repOf[id] ?: id

    companion object {
        val EMPTY = GroupedGlobal(emptyList(), emptyMap())
    }
}

fun groupedGlobal(all: List<Channel>, groupOn: Boolean): GroupedGlobal {
    if (!groupOn || all.isEmpty()) return GroupedGlobal(all.sortedWith(com.fenyx.jtv.data.ChannelListOrder), emptyMap())
    val (reps, map) = ChannelLanguage.collapse(all)
    return GroupedGlobal(reps.sortedWith(com.fenyx.jtv.data.ChannelListOrder), map)
}
