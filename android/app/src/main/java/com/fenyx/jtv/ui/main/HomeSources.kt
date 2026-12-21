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
    prefs.arrange(groups.filter { sourceOfGroup(it) == source }, alwaysShown = "").firstOrNull()

/** The source to highlight: the picked one, else the selected category's, else the first; only listed ids. */
fun shownSource(picked: String?, group: String, sources: List<String>): String =
    picked?.takeIf { it in sources }
        ?: CustomPlaylist.playlistOfGroup(group)?.takeIf { it in sources }
        ?: sources.firstOrNull() ?: ""
