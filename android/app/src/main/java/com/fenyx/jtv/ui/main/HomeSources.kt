package com.fenyx.jtv.ui.main

import com.fenyx.jtv.data.CategoryPrefs
import com.fenyx.jtv.data.CustomPlaylist
import com.fenyx.jtv.data.Playlist

/**
 * Home's sources, by id ("" = JioTV): JioTV when it is on and its categories are there, then every
 * enabled playlist, loaded or not (one still loading or that failed shows that on its entry instead
 * of being impossible to pick).
 */
fun homeSources(jioOn: Boolean, groups: List<String>, playlists: List<Playlist>): List<String> = buildList {
    if (jioOn && groups.any { !CustomPlaylist.isPlaylistGroup(it) }) add("")
    playlists.filter { it.enabled }.forEach { add(it.id) }
}

/** The source ("" = JioTV) a category belongs to. */
fun sourceOfGroup(group: String): String = CustomPlaylist.playlistOfGroup(group) ?: ""

/** The first category of [source] as Home lists it (Settings order, hidden ones left out), or null. */
fun firstCategoryOf(source: String, groups: List<String>, prefs: CategoryPrefs): String? =
    prefs.arrange(groups.filter { !isSharedCategory(it) && sourceOfGroup(it) == source }, alwaysShown = "").firstOrNull()

/** Made-up categories (`__HD__`) that span every source, like Favourites / All. */
fun isSharedCategory(group: String): Boolean = group.startsWith("__")

private val HD_NAME = Regex("""(?:^|[^\p{L}\p{N}])(?:hd|fhd|uhd|4k)\)?$""", RegexOption.IGNORE_CASE)

/** True for a channel name ending in the word HD, FHD, UHD or 4K ("Sony Max HD", "Colors (HD)"). */
fun isHdName(name: String): Boolean = HD_NAME.containsMatchIn(name.trim())

/** [groups] plus the HD category ([MainViewModel.GROUP_HD]) at the end when [channels] have an HD one (#45). */
fun withHdGroup(groups: List<String>, channels: List<com.fenyx.jtv.data.Channel>): List<String> =
    if (channels.any { isHdName(it.name) }) groups + MainViewModel.GROUP_HD else groups

/** The source to highlight: the picked one, else the selected category's, else the first; only listed ids. */
fun shownSource(picked: String?, group: String, sources: List<String>): String =
    picked?.takeIf { it in sources }
        ?: CustomPlaylist.playlistOfGroup(group)?.takeIf { it in sources }
        ?: sources.firstOrNull() ?: ""
