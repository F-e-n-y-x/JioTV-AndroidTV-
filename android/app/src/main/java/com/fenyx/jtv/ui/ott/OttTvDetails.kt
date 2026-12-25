package com.fenyx.jtv.ui.ott

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.exoplayer.ExoPlayer
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import com.fenyx.jtv.R
import com.fenyx.jtv.data.OttAudioLanguage
import com.fenyx.jtv.data.OttCatalogItem
import com.fenyx.jtv.data.OttContentMetadata
import com.fenyx.jtv.data.OttContentMetadataRepository
import com.fenyx.jtv.data.OttTrailerController.TrailerUiState
import com.fenyx.jtv.data.OttWatchProgressEntry
import com.fenyx.jtv.data.OttWatchProgressStore
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.ui.components.JtvClickable
import com.fenyx.jtv.ui.components.textStyle

/** Deterministic two-state TV details view preventing automatic vertical scroll glitches. */
internal enum class OttTvViewMode { HERO, RECOMMENDATIONS }

/** Allocates ~90% of the TV viewport height to the cinematic hero (leaving ~10% for More Like This entry). */
internal fun tvHeroHeightDp(viewportHeightDp: Float): Float =
    (viewportHeightDp * 0.90f).coerceAtLeast(360f)

/**
 * Localized left-side readability scrim stops (position fraction to dark opacity).
 * Reaches 0f opacity by 55% horizontal width so the trailer stays naturally bright on the right.
 */
internal val tvHeroHorizontalScrimStops: List<Pair<Float, Float>> = listOf(
    0.00f to 0.88f,
    0.20f to 0.72f,
    0.35f to 0.50f,
    0.45f to 0.22f,
    0.55f to 0.00f,
    1.00f to 0.00f,
)

/**
 * Deterministic two-state cinematic Android TV layout for [OttDetailsOverlay].
 * - [OttTvViewMode.HERO]: fixed viewport Box (never scrolls; title/banner stay anchored at top).
 * - [OttTvViewMode.RECOMMENDATIONS]: opaque dark panel with a single More Like This heading and cards.
 */
@Composable
internal fun OttTvDetailsLayout(
    item: OttCatalogItem,
    viewMode: OttTvViewMode,
    onChangeViewMode: (OttTvViewMode) -> Unit,
    heroArtwork: String?,
    trailerPlayer: ExoPlayer?,
    bannerAlpha: Float,
    muteVisible: Boolean,
    hasTrailer: Boolean,
    trailerUiState: TrailerUiState,
    launchingPlayback: Boolean,
    isLoadingMetadata: Boolean,
    metadata: OttContentMetadata?,
    effectiveYear: String?,
    effectiveRating: String?,
    effectiveDuration: String?,
    effectiveProvider: String?,
    effectiveGenres: List<String>,
    effectiveDescription: String?,
    directors: List<String>,
    cast: List<String>,
    verifiedLanguages: List<OttAudioLanguage>,
    primaryMetaLang: String?,
    selectedAudioLang: String?,
    onSelectAudioLang: (String) -> Unit,
    eligibleResume: OttWatchProgressEntry?,
    relatedItems: List<OttCatalogItem>,
    watchFocusRequester: FocusRequester,
    muteFocusRequester: FocusRequester,
    backFocusRequester: FocusRequester,
    relatedRowFocusRequester: FocusRequester,
    onWatchNow: () -> Unit,
    onPlayFromBeginning: () -> Unit,
    onReplayTrailer: () -> Unit,
    onSelectRelated: (OttCatalogItem) -> Unit,
    onBack: () -> Unit,
    muteButton: @Composable (Modifier) -> Unit,
) {
    val c = Jtv.colors
    var descExpanded by remember(item.providerId, item.id) { mutableStateOf(false) }
    var descHasOverflow by remember(item.providerId, item.id) { mutableStateOf(false) }
    var creditsExpanded by remember(item.providerId, item.id) { mutableStateOf(false) }
    var lastHeroActionRequester by remember(item.providerId, item.id) {
        mutableStateOf(if (item.isDirectlyPlayable) watchFocusRequester else backFocusRequester)
    }
    var trailerBtnHadFocus by remember(item.providerId, item.id) { mutableStateOf(false) }

    val moreLikeThisEntryRequester = remember { FocusRequester() }
    val textShadow = remember { Shadow(color = Color.Black.copy(alpha = 0.72f), offset = Offset(0f, 1.5f), blurRadius = 6f) }
    val hPad = 40.dp
    val hasCredits = directors.isNotEmpty() || cast.isNotEmpty()
    val hasRelated = relatedItems.isNotEmpty()
    val showTrailerBtn = hasTrailer && (
        trailerUiState == TrailerUiState.IDLE ||
            trailerUiState == TrailerUiState.LOADING ||
            trailerUiState == TrailerUiState.ERROR
        )
    val trailerLoading = trailerUiState == TrailerUiState.LOADING

    // When the focused Watch Trailer button hides after first frame or completion, restore focus safely.
    LaunchedEffect(showTrailerBtn) {
        if (!showTrailerBtn && trailerBtnHadFocus) {
            trailerBtnHadFocus = false
            runCatching {
                if (item.isDirectlyPlayable) watchFocusRequester.requestFocus()
                else backFocusRequester.requestFocus()
            }
        }
    }

    // Deterministic focus handoff when switching between HERO and RECOMMENDATIONS.
    LaunchedEffect(item.providerId, item.id, viewMode) {
        when (viewMode) {
            OttTvViewMode.HERO -> runCatching { lastHeroActionRequester.requestFocus() }
            OttTvViewMode.RECOMMENDATIONS -> runCatching { relatedRowFocusRequester.requestFocus() }
        }
    }

    AnimatedContent(
        targetState = viewMode,
        transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(180)) },
        label = "tvDetailsMode",
        modifier = Modifier.fillMaxSize().background(c.bg),
    ) { mode ->
        when (mode) {
            OttTvViewMode.HERO -> {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(c.bg)
                        .clipToBounds(),
                ) {
                    // 1. Trailer video surface underneath (full natural brightness & opacity, neutral dark letterbox).
                    if (trailerPlayer != null) {
                        InlineTrailerSurface(
                            player = trailerPlayer,
                            alpha = 1f,
                            modifier = Modifier.fillMaxSize(),
                            fitVideo = true,
                        )
                    }
                    // 2. Opaque banner layer ON TOP of SurfaceView — crossfades 1f -> 0f once first frame renders,
                    //    completely removed at 0f so banner never bleeds through playing video or letterbox bars.
                    if (bannerAlpha > 0.005f || trailerPlayer == null) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .graphicsLayer { alpha = if (trailerPlayer == null) 1f else bannerAlpha }
                                .background(c.bg),
                        ) {
                            if (!heroArtwork.isNullOrBlank()) {
                                AsyncImage(
                                    model = heroArtwork,
                                    contentDescription = item.title,
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop,
                                )
                            }
                        }
                    }

                    // 3. Localized left-side readability gradient (0% opacity from x=55% to 100%).
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(
                                Brush.horizontalGradient(
                                    *tvHeroHorizontalScrimStops.map { (pos, alpha) ->
                                        pos to c.bg.copy(alpha = alpha)
                                    }.toTypedArray()
                                )
                            )
                    )
                    // 4. Subtle bottom-edge blend ONLY at bottom 14% for the More Like This footer.
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .fillMaxHeight(0.14f)
                            .align(Alignment.BottomCenter)
                            .background(
                                Brush.verticalGradient(
                                    0.0f to Color.Transparent,
                                    1.0f to c.bg,
                                )
                            )
                    )

                    // 5. Left information column (~42% width for text; wider action row so Back never clips on 720p TV).
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .align(Alignment.BottomStart)
                            .padding(
                                start = hPad,
                                end = hPad,
                                top = 20.dp,
                                bottom = if (hasRelated) 62.dp else 28.dp,
                            ),
                    ) {
                        Column(Modifier.fillMaxWidth(0.45f).padding(end = 12.dp)) {
                        // Title
                        Text(
                            item.title,
                            style = textStyle(28.sp, FontWeight.ExtraBold).copy(shadow = textShadow),
                            color = c.tx,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )

                        // Year, maturity rating, duration
                        val line2 = listOfNotNull(effectiveYear, effectiveRating, effectiveDuration).distinct()
                        if (line2.isNotEmpty() || isLoadingMetadata) {
                            Spacer(Modifier.height(5.dp))
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (line2.isNotEmpty()) {
                                    Text(
                                        line2.joinToString("  ·  "),
                                        style = textStyle(13.sp, FontWeight.SemiBold).copy(shadow = textShadow),
                                        color = c.tx,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                }
                                if (isLoadingMetadata) {
                                    CircularProgressIndicator(modifier = Modifier.size(12.dp), color = c.t2, strokeWidth = 1.5.dp)
                                }
                            }
                        }

                        // Provider and verified language count
                        val line3 = buildList {
                            effectiveProvider?.let { add(it) }
                            if (verifiedLanguages.size > 1) {
                                add(pluralStringResource(R.plurals.ott_languages_count, verifiedLanguages.size, verifiedLanguages.size))
                            }
                        }.distinct()
                        if (line3.isNotEmpty()) {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                line3.joinToString("  ·  "),
                                style = textStyle(12.sp, FontWeight.SemiBold).copy(shadow = textShadow),
                                color = c.acc,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        if (metadata?.hasConfirmedPartnerHandoff == true) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                stringResource(R.string.ott_partner_app_hint),
                                style = textStyle(11.sp, FontWeight.SemiBold).copy(shadow = textShadow),
                                color = c.t2,
                            )
                        }

                        // Description (3 lines collapsed, expandable) + Cast & Crew toggle
                        if (!effectiveDescription.isNullOrBlank()) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                effectiveDescription,
                                style = textStyle(13.sp).copy(shadow = textShadow),
                                color = c.tx.copy(alpha = 0.90f),
                                maxLines = if (descExpanded) 6 else 3,
                                overflow = TextOverflow.Ellipsis,
                                onTextLayout = { res -> if (!descExpanded) descHasOverflow = res.hasVisualOverflow },
                            )
                            if (descHasOverflow || descExpanded || hasCredits) {
                                Spacer(Modifier.height(3.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    if (descHasOverflow || descExpanded) {
                                        JtvClickable(
                                            onClick = { descExpanded = !descExpanded },
                                            container = Color.Transparent,
                                            focusedContainer = c.inv,
                                            modifier = Modifier.heightIn(min = 26.dp),
                                        ) { focused ->
                                            Text(
                                                stringResource(if (descExpanded) R.string.ott_show_less else R.string.ott_read_more),
                                                style = textStyle(11.sp, FontWeight.SemiBold),
                                                color = if (focused) c.invTx else c.acc,
                                                modifier = Modifier.align(Alignment.CenterStart).padding(horizontal = 6.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                    if (hasCredits) {
                                        JtvClickable(
                                            onClick = { creditsExpanded = !creditsExpanded },
                                            container = Color.Transparent,
                                            focusedContainer = c.inv,
                                            modifier = Modifier.heightIn(min = 26.dp),
                                        ) { focused ->
                                            Text(
                                                stringResource(if (creditsExpanded) R.string.ott_show_less else R.string.ott_credits),
                                                style = textStyle(11.sp, FontWeight.SemiBold),
                                                color = if (focused) c.invTx else c.t2,
                                                modifier = Modifier.align(Alignment.CenterStart).padding(horizontal = 6.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                }
                            }
                            if (creditsExpanded && hasCredits) {
                                Spacer(Modifier.height(4.dp))
                                if (directors.isNotEmpty()) {
                                    Text(
                                        stringResource(
                                            if (directors.size == 1) R.string.ott_director else R.string.ott_directors,
                                            directors.joinToString(", "),
                                        ),
                                        style = textStyle(11.sp).copy(shadow = textShadow),
                                        color = c.t2,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (cast.isNotEmpty()) {
                                    Text(
                                        stringResource(R.string.ott_cast, cast.joinToString(", ")),
                                        style = textStyle(11.sp).copy(shadow = textShadow),
                                        color = c.t2,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }

                        // Genres
                        if (effectiveGenres.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                effectiveGenres.joinToString("  ·  "),
                                style = textStyle(12.sp, FontWeight.SemiBold).copy(shadow = textShadow),
                                color = c.tx,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        if (!item.isDirectlyPlayable) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                stringResource(R.string.ott_not_directly_playable),
                                style = textStyle(11.sp).copy(shadow = textShadow),
                                color = c.t2,
                            )
                        }

                        // Audio languages (parity with mobile info icon, wording & visibility gate)
                        Spacer(Modifier.height(9.dp))
                        if (verifiedLanguages.isNotEmpty()) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(verifiedLanguages, key = { it.code }) { lang ->
                                    val isSelected = lang.code == selectedAudioLang
                                    val chipLabel = if (lang.isOriginal) {
                                        stringResource(R.string.ott_audio_original, lang.label)
                                    } else lang.label
                                    JtvClickable(
                                        onClick = { onSelectAudioLang(lang.code) },
                                        container = if (isSelected) c.s2.copy(alpha = 0.92f) else c.s1.copy(alpha = 0.78f),
                                        focusedContainer = c.inv,
                                        shape = RoundedCornerShape(999.dp),
                                        modifier = Modifier.heightIn(min = 32.dp),
                                    ) { focused ->
                                        Row(
                                            Modifier
                                                .align(Alignment.Center)
                                                .border(
                                                    width = if (isSelected && !focused) 1.dp else 0.dp,
                                                    color = if (isSelected && !focused) c.acc else Color.Transparent,
                                                    shape = RoundedCornerShape(999.dp),
                                                )
                                                .padding(horizontal = 12.dp, vertical = 5.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            if (isSelected) {
                                                Icon(
                                                    Icons.Filled.Check,
                                                    contentDescription = null,
                                                    tint = if (focused) c.invTx else c.acc,
                                                    modifier = Modifier.size(13.dp),
                                                )
                                            }
                                            Text(
                                                chipLabel,
                                                style = textStyle(11.sp, if (isSelected) FontWeight.Bold else FontWeight.Medium),
                                                color = if (focused) c.invTx else c.tx,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                }
                            }
                        } else if (OttContentMetadataRepository.shouldShowPrimaryAudioNote(verifiedLanguages.size, primaryMetaLang)) {
                            Text(
                                stringResource(R.string.ott_audio_primary, primaryMetaLang!!),
                                style = textStyle(12.sp, FontWeight.SemiBold).copy(shadow = textShadow),
                                color = c.tx,
                            )
                            Spacer(Modifier.height(3.dp))
                            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(
                                    Icons.Filled.Info,
                                    contentDescription = null,
                                    tint = c.t2,
                                    modifier = Modifier.size(14.dp).padding(top = 1.dp),
                                )
                                Text(
                                    stringResource(R.string.ott_audio_primary_note),
                                    style = textStyle(11.sp).copy(shadow = textShadow),
                                    color = c.t2,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        } else {
                            Text(
                                stringResource(R.string.ott_audio_during_playback),
                                style = textStyle(11.sp).copy(shadow = textShadow),
                                color = c.t2,
                            )
                        }

                        // Watch progress when applicable
                        if (eligibleResume != null) {
                            Spacer(Modifier.height(9.dp))
                            val watchedStr = OttWatchProgressStore.formatDurationShort(eligibleResume.positionMs)
                            val progressLabel = if (eligibleResume.remainingMs > 0L) {
                                stringResource(
                                    R.string.ott_watched_remaining,
                                    watchedStr,
                                    OttWatchProgressStore.formatDurationShort(eligibleResume.remainingMs),
                                )
                            } else {
                                stringResource(R.string.ott_watched_only, watchedStr)
                            }
                            Text(progressLabel, style = textStyle(11.sp, FontWeight.SemiBold).copy(shadow = textShadow), color = c.tx)
                            if (eligibleResume.durationMs > 0L) {
                                Spacer(Modifier.height(4.dp))
                                Box(
                                    Modifier
                                        .fillMaxWidth(0.9f)
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(c.s2.copy(alpha = 0.85f))
                                ) {
                                    Box(
                                        Modifier
                                            .fillMaxHeight()
                                            .fillMaxWidth(eligibleResume.progressFraction.coerceIn(0.03f, 1f))
                                            .background(c.acc)
                                    )
                                }
                            }
                        }

                        } // end text info column (~45% width)

                        // Primary playback actions (full hero width so Back and adjacent buttons never truncate on 720p)
                        Spacer(Modifier.height(12.dp))
                        val downTarget = if (hasRelated) moreLikeThisEntryRequester else FocusRequester.Cancel
                        val primaryLabel = when {
                            launchingPlayback -> stringResource(R.string.ott_starting)
                            eligibleResume != null -> stringResource(
                                R.string.ott_resume_from,
                                OttWatchProgressStore.formatResumeTimestamp(eligibleResume.positionMs),
                            )
                            else -> stringResource(R.string.ott_watch_now)
                        }
                        Row(
                            Modifier.fillMaxWidth().focusGroup().focusRestorer(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (item.isDirectlyPlayable) {
                                JtvClickable(
                                    onClick = onWatchNow,
                                    container = c.acc,
                                    focusedContainer = c.inv,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .heightIn(min = 44.dp)
                                        .focusRequester(watchFocusRequester)
                                        .onFocusChanged { if (it.hasFocus) lastHeroActionRequester = watchFocusRequester }
                                        .focusProperties {
                                            up = if (muteVisible) muteFocusRequester else FocusRequester.Cancel
                                            down = downTarget
                                        },
                                ) { focused ->
                                    Row(
                                        Modifier.align(Alignment.Center).padding(horizontal = 18.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        if (launchingPlayback) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(16.dp),
                                                color = if (focused) c.invTx else c.accTx,
                                                strokeWidth = 2.dp,
                                            )
                                        } else {
                                            Icon(
                                                Icons.Filled.PlayArrow,
                                                contentDescription = null,
                                                tint = if (focused) c.invTx else c.accTx,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                        Text(
                                            primaryLabel,
                                            style = textStyle(14.sp, FontWeight.Bold),
                                            color = if (focused) c.invTx else c.accTx,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                            }
                            if (item.isDirectlyPlayable && eligibleResume != null) {
                                JtvClickable(
                                    onClick = onPlayFromBeginning,
                                    container = c.s2.copy(alpha = 0.85f),
                                    focusedContainer = c.inv,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .heightIn(min = 44.dp)
                                        .focusProperties {
                                            up = if (muteVisible) muteFocusRequester else FocusRequester.Cancel
                                            down = downTarget
                                        },
                                ) { focused ->
                                    Text(
                                        stringResource(R.string.ott_play_from_beginning),
                                        style = textStyle(12.sp, FontWeight.SemiBold),
                                        color = if (focused) c.invTx else c.tx,
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.align(Alignment.Center).padding(horizontal = 14.dp, vertical = 10.dp),
                                    )
                                }
                            }
                            if (showTrailerBtn) {
                                JtvClickable(
                                    onClick = {
                                        if (!trailerLoading) onReplayTrailer()
                                    },
                                    container = c.s2.copy(alpha = if (trailerLoading) 0.65f else 0.85f),
                                    focusedContainer = c.inv,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .heightIn(min = 44.dp)
                                        .onFocusChanged { trailerBtnHadFocus = it.hasFocus }
                                        .focusProperties {
                                            up = if (muteVisible) muteFocusRequester else FocusRequester.Cancel
                                            down = downTarget
                                        },
                                ) { focused ->
                                    Row(
                                        Modifier.align(Alignment.Center).padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        if (trailerLoading) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(14.dp),
                                                color = if (focused) c.invTx else c.tx,
                                                strokeWidth = 1.8.dp,
                                            )
                                        }
                                        Text(
                                            stringResource(if (trailerLoading) R.string.common_loading else R.string.ott_watch_trailer),
                                            style = textStyle(12.sp, FontWeight.SemiBold),
                                            color = if (focused) c.invTx else c.tx,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                            }
                            JtvClickable(
                                onClick = onBack,
                                container = c.s2.copy(alpha = 0.78f),
                                focusedContainer = c.inv,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .heightIn(min = 44.dp)
                                    .focusRequester(backFocusRequester)
                                    .onFocusChanged { if (it.hasFocus) lastHeroActionRequester = backFocusRequester }
                                    .focusProperties {
                                        up = if (muteVisible) muteFocusRequester else FocusRequester.Cancel
                                        down = downTarget
                                    },
                            ) { focused ->
                                Text(
                                    stringResource(R.string.common_back),
                                    style = textStyle(12.sp, FontWeight.SemiBold),
                                    color = if (focused) c.invTx else c.tx,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.align(Alignment.Center).padding(horizontal = 16.dp, vertical = 10.dp),
                                )
                            }
                        }
                    }

                    // 6. Mute/unmute button in upper-right safe area.
                    if (muteVisible) {
                        muteButton(
                            Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 24.dp, end = hPad),
                        )
                    }

                    // 7. Single More Like This entry anchored at the bottom (no recommendation cards visible here).
                    if (hasRelated) {
                        JtvClickable(
                            onClick = { onChangeViewMode(OttTvViewMode.RECOMMENDATIONS) },
                            container = Color.Transparent,
                            focusedContainer = c.inv,
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(start = hPad, bottom = 14.dp)
                                .heightIn(min = 36.dp)
                                .focusRequester(moreLikeThisEntryRequester)
                                .onPreviewKeyEvent { ev ->
                                    if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionDown) {
                                        onChangeViewMode(OttTvViewMode.RECOMMENDATIONS)
                                        true
                                    } else {
                                        false
                                    }
                                }
                                .focusProperties { up = lastHeroActionRequester },
                        ) { focused ->
                            Text(
                                stringResource(R.string.ott_more_like_this),
                                style = textStyle(15.sp, FontWeight.Bold).copy(shadow = if (focused) null else textShadow),
                                color = if (focused) c.invTx else c.tx,
                                modifier = Modifier.align(Alignment.Center).padding(horizontal = 16.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }

            OttTvViewMode.RECOMMENDATIONS -> {
                // Opaque dark panel with ONE single More Like This heading and cards (trailer stopped & released).
                Column(
                    Modifier
                        .fillMaxSize()
                        .background(c.bg)
                        .padding(horizontal = hPad, vertical = 32.dp)
                        .onPreviewKeyEvent { ev ->
                            if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionUp) {
                                onChangeViewMode(OttTvViewMode.HERO)
                                true
                            } else {
                                false
                            }
                        },
                    verticalArrangement = Arrangement.Top,
                ) {
                    Text(
                        stringResource(R.string.ott_more_like_this),
                        style = textStyle(20.sp, FontWeight.Bold),
                        color = c.tx,
                    )
                    Spacer(Modifier.height(18.dp))
                    LazyRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusGroup()
                            .focusRequester(relatedRowFocusRequester)
                            .focusRestorer(),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        items(relatedItems, key = { OttController.itemKey(it) }) { rel ->
                            CatalogArtworkCard(
                                item = rel,
                                modifier = Modifier.width(136.dp),
                                onClick = { onSelectRelated(rel) },
                            )
                        }
                    }
                }
            }
        }
    }
}
