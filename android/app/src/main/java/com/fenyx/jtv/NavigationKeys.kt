package com.fenyx.jtv

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

@Serializable data object Main : NavKey
@Serializable data object Settings : NavKey
@Serializable data object Login : NavKey
@Serializable data object Search : NavKey
/** [catchup]: replay that programme instead of live (null = live; older saved stacks have none). */
@Serializable data class Player(
    val channelIndex: Int,
    val group: String? = null,
    val catchup: com.fenyx.jtv.data.CatchupRequest? = null,
) : NavKey
@Serializable data object Guide : NavKey
@Serializable data object Ott : NavKey
@Serializable data class OttPlayer(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val description: String? = null,
    val imageUrl: String? = null,
    val streamType: String,
    val providerId: String,
    val channelId: String? = null,
    val contentId: String? = null,
    val subCategoryId: String? = null,
    val clickElapsedMs: Long = 0L,
    val preferredAudioLanguage: String? = null,
    val startFromBeginning: Boolean = false,
    val resumePositionMs: Long = -1L,
) : NavKey
