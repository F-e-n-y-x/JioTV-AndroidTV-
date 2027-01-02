package com.fenyx.jtv.ui.main

import com.fenyx.jtv.data.Channel
import com.fenyx.jtv.data.CustomPlaylist
import com.fenyx.jtv.data.Playlist

/**
 * Home's sources, by id ("" = JioTV and JiotvPlus): JioTV when its categories are there, then every
 * enabled playlist, loaded or not (one still loading or that failed shows that on its entry instead
 * of being impossible to pick).
 */
fun homeSources(groups: List<String>, playlists: List<Playlist>): List<String> = buildList {
    if (groups.any { !isSharedCategory(it) && !CustomPlaylist.isPlaylistGroup(it) }) add("")
    playlists.filter { it.enabled }.forEach { add(it.id) }
}

/** The source ("" = JioTV) a category belongs to. */
fun sourceOfGroup(group: String): String = CustomPlaylist.playlistOfGroup(group) ?: ""

/** The channels of [source] only; null = all of them. A playlist never shows JioTV's channels, nor JioTV a playlist's. */
fun List<Channel>.ofSource(source: String?): List<Channel> =
    if (source == null || all { it.source == source }) this else filter { it.source == source }

/**
 * The source [group] is limited to. Simple mode has one list of favourites, of JioTV and every playlist (#120);
 * otherwise each source has its own.
 */
fun sourceIn(group: String?, source: String?, simple: Boolean): String? =
    if (simple && group == MainViewModel.GROUP_FAVORITES) null else source

/** The categories of [source] (null = all): its own and the made-up ones, which then hold its channels only. */
fun groupsOf(source: String?, groups: List<String>): List<String> =
    if (source == null) groups else groups.filter { isSharedCategory(it) || sourceOfGroup(it) == source }

/** Made-up categories (All, Favourites, Recent, `__HD__`): every source has its own channels in them. */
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

/**
 * Pictures (true) or a list on Live TV. A TV goes by Home style; phones and tablets by Channel view, which has its
 * own value in Simple mode. [picked] = null while nobody chose: pictures on a wide screen, the list on a phone.
 */
internal fun showsGrid(tv: Boolean, wide: Boolean, homeList: Boolean, simple: Boolean, simpleGrid: Boolean, picked: Boolean?): Boolean = when {
    tv -> !homeList
    simple -> simpleGrid
    else -> picked ?: wide
}
