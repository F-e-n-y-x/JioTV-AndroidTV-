package com.fenyx.jtv.ui.stage

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusDirection
import android.app.ActivityManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.fenyx.jtv.R
import com.fenyx.jtv.data.Channel
import com.fenyx.jtv.data.EpgProgram
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.ui.components.JtvClickable
import com.fenyx.jtv.ui.components.JtvProgress
import com.fenyx.jtv.ui.components.NowNext
import com.fenyx.jtv.ui.components.formatTimeShort
import com.fenyx.jtv.ui.components.minutesLeft
import com.fenyx.jtv.ui.components.numberStyle
import com.fenyx.jtv.ui.components.progress
import com.fenyx.jtv.ui.components.textStyle
import com.fenyx.jtv.ui.main.groupLabel
import com.fenyx.jtv.ui.main.languageLabel

// "Stage": the show's own picture carries the screen. The page is plain black, text sits
// beside it (Jio's pictures have the show's title drawn in, so nothing is laid over them), and the only
// highlight is white.

// ───────────────────────── Pictures ─────────────────────────

/** Channel cards and rows. Jio serves pictures only at 1080p (~250 KB): decode them small. */
internal fun cardRequest(ctx: Context, url: String, /** A poster: taller than a channel's picture. */ big: Boolean = false): ImageRequest =
    ImageRequest.Builder(ctx).data(url).size(if (big) 420 else 344, if (big) 560 else 194).allowRgb565(true).memoryCacheKey(if (big) "poster:$url" else "card:$url").crossfade(false).build()

/** The big picture. The card's copy, already in memory, shows at once until the sharp one is ready. */
private fun heroRequest(ctx: Context, url: String): ImageRequest {
    val small = (ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true
    return ImageRequest.Builder(ctx).data(url).size(if (small) 640 else 1216, if (small) 360 else 684)
        .allowRgb565(small).placeholderMemoryCacheKey("card:$url").crossfade(false).build()
}

/**
 * A channel's logo with nothing behind it. Many are white lettering, made for dark backgrounds, so the light
 * theme puts them on a dark plate (unless they already sit [onPlate]).
 */
@Composable
internal fun BareLogo(url: String, modifier: Modifier, alignment: Alignment = Alignment.CenterStart, onPlate: Boolean = false, small: Boolean = false, onMissing: () -> Unit = {}) {
    val ctx = LocalContext.current
    val req = remember(url, small) { ImageRequest.Builder(ctx).data(url).size(if (small) 188 else 376, if (small) 144 else 288).crossfade(false).build() }
    val plate = if (onPlate || Jtv.colors.isDark) Modifier
    else Modifier.background(PlateColor, StageShape.Picture).padding(horizontal = 6.dp, vertical = 3.dp)
    AsyncImage(model = req, contentDescription = null, contentScale = ContentScale.Fit, alignment = alignment, modifier = modifier.then(plate), onError = { onMissing() })
}

/**
 * A show's 16:9 picture with its channel's logo in the corner. Without a picture the logo stands alone on a quiet
 * plate, and without a logo the channel's name.
 */
@Composable
internal fun ShowArt(url: String?, logoUrl: String, name: String, modifier: Modifier) {
    val ctx = LocalContext.current
    Box(modifier.clip(StageShape.Picture).background(PlateColor), contentAlignment = Alignment.Center) {
        // Stands in for the picture while it loads, and stays if that fails.
        var loaded by remember(url) { mutableStateOf(false) }
        var noLogo by remember(logoUrl) { mutableStateOf(logoUrl.isBlank()) }
        if (loaded) Unit
        else if (noLogo) Text(name, style = textStyle(16.sp, FontWeight.SemiBold), color = Color.White, maxLines = 2, textAlign = TextAlign.Center,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 10.dp))
        else BareLogo(logoUrl, Modifier.fillMaxWidth(0.5f).fillMaxHeight(0.56f), Alignment.Center, onPlate = true) { noLogo = true }
        if (url != null) {
            val req = remember(url) { cardRequest(ctx, url) }
            AsyncImage(model = req, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize(), onSuccess = { loaded = true })
            if (loaded && !noLogo) Box(
                Modifier.align(Alignment.BottomStart).fillMaxWidth(if (Jtv.isTv) 0.34f else 0.4f).fillMaxHeight(if (Jtv.isTv) 0.44f else 0.52f).background(BadgeColor, BadgeShape).padding(horizontal = 3.dp, vertical = 2.dp),
            ) { BareLogo(logoUrl, Modifier.fillMaxSize(), Alignment.Center, onPlate = true, small = true) { noLogo = true } }
        }
    }
}

/** Logos are drawn for dark backgrounds, so this stays dark in the light theme. */
internal val PlateColor = Color(0xFF26262B)

/** Behind the logo on a picture: dark enough for white lettering on any show. */
private val BadgeColor = Color(0xE6141417)
private val BadgeShape = RoundedCornerShape(topEnd = 8.dp)

/** A row of words that runs off the right edge: the last word fades out instead of being cut. */
internal fun Modifier.fadeLastWord(): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val w = 28.dp.toPx()
        drawRect(Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), startX = size.width - w, endX = size.width),
            topLeft = Offset(size.width - w, 0f), size = Size(w, size.height), blendMode = BlendMode.DstIn)
    }

/**
 * The show's picture, melting into the page on its left and bottom edges. The left fade is short: titles
 * drawn into the picture often start right at that edge.
 */
@Composable
internal fun StageArt(
    url: String?, logoUrl: String?, modifier: Modifier,
    /** Edge to edge (phone): nothing beside it, so only the bottom fades, and there is no clock on it. */
    fullWidth: Boolean = false,
    /** The small guide picture: titles drawn into it land right under the clock, so its whole top goes dark. */
    darkTop: Boolean = false,
    /** Only its colours, as a ground for something else. */
    soft: Boolean = false,
) {
    val ctx = LocalContext.current
    val t = Jtv.colors.bg
    if (url == null) {
        if (logoUrl != null) Box(modifier, contentAlignment = Alignment.Center) {
            BareLogo(logoUrl, Modifier.fillMaxWidth(0.42f).fillMaxHeight(0.5f), Alignment.Center)
        }
        return
    }
    val req = remember(url, soft) { if (soft) ImageRequest.Builder(ctx).data(url).size(16, 16).allowHardware(false).memoryCacheKey("soft:$url").crossfade(false).build() else heroRequest(ctx, url) }
    AsyncImage(
        model = req, contentDescription = null, contentScale = ContentScale.Crop,
        modifier = modifier.clipToBounds().drawWithContent {
            drawContent()
            if (soft) drawRect(Color.Black.copy(alpha = 0.35f))
            if (darkTop) drawRect(Brush.verticalGradient(0f to t, 0.55f to t.copy(alpha = 0.92f), 1f to t.copy(alpha = 0f), endY = 78.dp.toPx()), size = Size(size.width, 78.dp.toPx()))
            // The clock sits on the picture's top right corner.
            if (!fullWidth) drawRect(Brush.radialGradient(0f to Color.Black.copy(alpha = 0.72f), 0.5f to Color.Black.copy(alpha = 0.42f), 1f to Color.Transparent,
                center = Offset(size.width - 66.dp.toPx(), 34.dp.toPx()), radius = 150.dp.toPx()))
            val clear = t.copy(alpha = 0f)
            val w = size.width * 0.12f
            if (!fullWidth) drawRect(
                Brush.horizontalGradient(0f to t, 0.18f to t.copy(alpha = 0.88f), 0.45f to t.copy(alpha = 0.5f), 0.75f to t.copy(alpha = 0.15f), 1f to clear, endX = w),
                size = Size(w, size.height),
            )
            val h = size.height * 0.34f
            drawRect(
                Brush.verticalGradient(0f to clear, 0.4f to t.copy(alpha = 0.3f), 0.75f to t.copy(alpha = 0.82f), 1f to t, startY = size.height - h, endY = size.height),
                topLeft = Offset(0f, size.height - h), size = Size(size.width, h + 1f),
            )
            // Rounding can leave the picture's outermost pixels showing: cover them.
            if (!fullWidth) drawRect(t, size = Size(2f, size.height))
            drawRect(t, topLeft = Offset(0f, size.height - 2f), size = Size(size.width, 2f))
        },
    )
}

// ───────────────────────── Text about the show ─────────────────────────

/** "8:38 – 9:12 ▬▬▬──── 27 min left". */
@Composable
internal fun ShowTime(p: EpgProgram, now: Long, modifier: Modifier = Modifier, size: TextUnit = 14.sp) {
    val c = Jtv.colors
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text("${formatTimeShort(p.startMs)} – ${formatTimeShort(p.stopMs)}", style = textStyle(size, FontWeight.Medium), color = c.tx, maxLines = 1)
        if (now in p.startMs until p.stopMs) {
            JtvProgress(p.progress(now), Modifier.weight(1f).padding(horizontal = 10.dp), color = c.tx, track = c.tx.copy(alpha = 0.24f))
            val left = p.minutesLeft(now)
            Text(pluralStringResource(R.plurals.home_min_left, left, left), style = textStyle(size, FontWeight.Medium), color = c.tx, maxLines = 1)
        }
    }
}

/** Channel, show, time, what it's about and what's next, beside the picture. */
@Composable
internal fun StageInfo(ch: Channel, number: Int, nn: NowNext?, now: Long, modifier: Modifier = Modifier) {
    val c = Jtv.colors
    val p = nn?.now
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BareLogo(ch.logoUrl, Modifier.height(40.dp).widthIn(max = 84.dp))
            if (number > 0) {
                Spacer(Modifier.width(12.dp))
                Text(number.toString(), style = numberStyle(23.sp).copy(fontWeight = FontWeight.SemiBold), color = c.tx, maxLines = 1)
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            p?.title ?: ch.name, style = textStyle(30.sp, FontWeight.Bold).copy(lineHeight = 33.sp, letterSpacing = (-0.5).sp),
            color = c.tx, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(9.dp))
        if (p == null) {
            Text(listOf(groupLabel(ch.group), languageLabel(ch.language)).filter { it.isNotBlank() }.distinct().joinToString(", "),
                style = textStyle(15.sp), color = c.t2, maxLines = 1, overflow = TextOverflow.Ellipsis)
        } else {
            ShowTime(p, now)
            if (p.description.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                // Gives way first when a large system font needs the room.
                Text(p.description, style = textStyle(14.sp), color = c.tx.copy(alpha = 0.76f), maxLines = 3,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            }
        }
        nn?.next?.let { n ->
            Spacer(Modifier.height(8.dp))
            Row {
                Text(formatTimeShort(n.startMs), style = textStyle(14.sp, FontWeight.Medium), color = c.tx.copy(alpha = 0.76f), maxLines = 1)
                Text(n.title, style = textStyle(14.sp, FontWeight.Medium), color = c.tx, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 10.dp))
            }
        }
    }
}

/** [StageInfo] on one line, once the channel grid has taken over the screen. */
@Composable
internal fun StageInfoLine(ch: Channel, number: Int, nn: NowNext?, now: Long, modifier: Modifier = Modifier) {
    val c = Jtv.colors
    val p = nn?.now
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (number > 0) {
            Text(number.toString(), style = numberStyle(22.sp), color = c.tx, maxLines = 1)
            Spacer(Modifier.width(12.dp))
        }
        Text(p?.title ?: ch.name, style = textStyle(22.sp, FontWeight.Bold), color = c.tx, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        Spacer(Modifier.width(18.dp))
        if (p != null) ShowTime(p, now, Modifier.width(290.dp))
    }
}

// ───────────────────────── Categories ─────────────────────────

/** One tab of [StageTabs]. */
internal data class StageTab(val key: String, val label: String)

/**
 * Categories as plain words in one line; the current one is white. On a TV moving onto a tab opens it.
 * [sources] (JioTV and own playlists) come first, outlined, when there is more than one; OK picks one.
 */
@Composable
internal fun StageTabs(
    tabs: List<StageTab>, selected: String, onSelect: (String) -> Unit, selectOnFocus: Boolean,
    modifier: Modifier = Modifier, contentPadding: PaddingValues = PaddingValues(0.dp),
    sources: List<Pair<String, String>> = emptyList(), source: String = "", onSource: (String) -> Unit = {},
) {
    val state = rememberLazyListState()
    val selectedFocus = remember { FocusRequester() }
    val srcCount = if (sources.size > 1) sources.size else 0
    val sel = tabs.indexOfFirst { it.key == selected }
    // Tabs that arrive later (Favourites, Recent) must not leave the current one scrolled out of sight.
    LaunchedEffect(tabs.size, sel, srcCount) {
        val vis = state.layoutInfo.visibleItemsInfo
        val at = sel + srcCount
        if (sel >= 0 && (vis.isEmpty() || at <= vis.first().index || at >= vis.last().index || state.firstVisibleItemIndex >= at || vis.first().key == selected)) state.scrollToItem((at - 2).coerceAtLeast(0))
    }
    LazyRow(
        modifier
            .fadeLastWord()
            // Coming up from the channels or down from the sections: always the current category, never the
            // one that happens to be nearest (moving onto a tab opens it).
            .focusProperties {
                onEnter = { if (requestedFocusDirection == FocusDirection.Up || requestedFocusDirection == FocusDirection.Down) runCatching { selectedFocus.requestFocus() } }
            }
            .focusGroup(),
        state = state, contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (srcCount > 0) items(sources, key = { "src:" + it.first }) { (id, label) ->
            WordTab(label, id == source, { onSource(id) }, outlined = true)
        }
        items(tabs, key = { it.key }) { t ->
            WordTab(t.label, t.key == selected, { onSelect(t.key) },
                (if (t.key == selected) Modifier.focusRequester(selectedFocus) else Modifier).then(if (selectOnFocus) Modifier.onFocusChanged { if (it.isFocused && t.key != selected) onSelect(t.key) } else Modifier))
        }
    }
}

/** Side padding inside a [WordTab]: subtract it from a row's margin to line the first word up with the page. */
internal val TabInset = 12.dp

/** A word you can pick: grey, white when current, a white pill under focus. */
@Composable
internal fun WordTab(
    label: String, current: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier,
    size: TextUnit = 16.sp, outlined: Boolean = false,
) {
    val c = Jtv.colors
    val shape = StageShape.Round
    JtvClickable(
        onClick = onClick,
        modifier = modifier.height(if (Jtv.isTv) 32.dp else 44.dp).semantics { selected = current }
            .then(if (outlined) Modifier.border(1.dp, c.tx.copy(alpha = if (current) 0.7f else 0.22f), shape) else Modifier),
        shape = shape,
    ) { focused ->
        Text(
            label, style = textStyle(size, if (current) FontWeight.Bold else FontWeight.Medium),
            color = if (focused) c.invTx else if (current) c.tx else c.tx.copy(alpha = 0.66f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.Center).padding(horizontal = TabInset).widthIn(max = 220.dp),
        )
    }
}

// ───────────────────────── Channel cards and rows ─────────────────────────

/** Room round a card for its focus ring, inside the card so grids and clips never cut it. */
internal val RingRoom = 6.dp

/** A channel as the picture of what's on, number and name under it. Focus = a white ring. */
@Composable
internal fun StageCard(
    channel: Channel, number: Int, art: String?, isFavorite: Boolean, isMoving: Boolean,
    onClick: () -> Unit, onLongClick: () -> Unit, modifier: Modifier = Modifier,
    /** The channel being watched (player): a white dot before the number. */
    playing: Boolean = false,
    /** A show found by search: its title instead of the channel's name, and when it is on. */
    label: String = channel.name, note: String? = null,
) {
    val c = Jtv.colors
    JtvClickable(
        onClick = onClick, onLongClick = onLongClick, modifier = modifier,
        shape = StageShape.Row, focusedContainer = Color.Transparent,
    ) { focused ->
        val on = focused || isMoving
        val ring = if (isMoving) Color(0xFFF0A12E) else c.tx
        Column(Modifier.padding(RingRoom)) {
            Box(
                Modifier.fillMaxWidth().aspectRatio(16f / 9f).drawBehind {
                    if (on) {
                        val o = 4.dp.toPx(); val w = 2.5.dp.toPx()
                        drawRoundRect(ring, Offset(-o, -o), Size(size.width + o * 2, size.height + o * 2), CornerRadius(8.dp.toPx() + o), Stroke(w))
                    }
                },
            ) { ShowArt(art, channel.logoUrl, channel.name, Modifier.fillMaxSize()) }
            Row(Modifier.padding(top = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                if (playing) Box(Modifier.padding(end = 6.dp).size(7.dp).background(c.tx, StageShape.Round))
                if (number > 0) {
                    Text(number.toString(), style = textStyle(14.sp, FontWeight.Bold).copy(fontFeatureSettings = "tnum"), color = c.tx, maxLines = 1, softWrap = false)
                    Spacer(Modifier.width(7.dp))
                }
                Text(label, style = textStyle(14.sp, if (on) FontWeight.SemiBold else FontWeight.Normal),
                    color = if (on) c.tx else c.tx.copy(alpha = 0.72f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false))
                if (isFavorite) Icon(Icons.Filled.Star, contentDescription = stringResource(R.string.home_favourite), tint = c.tx.copy(alpha = 0.72f),
                    modifier = Modifier.padding(start = 5.dp).size(13.dp))
            }
            if (note != null) Text(note, style = textStyle(14.sp), color = c.tx.copy(alpha = 0.72f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Phone and small tablets: picture on the left, show, channel and progress beside it. */
@Composable
internal fun StageRow(
    channel: Channel, number: Int, program: EpgProgram?, now: Long, isFavorite: Boolean, isMoving: Boolean,
    onClick: () -> Unit, onLongClick: () -> Unit, modifier: Modifier = Modifier,
    /** The channel being watched (player): a white dot before the number. */
    playing: Boolean = false,
    /** Says when a show found by search is on, in place of the channel's name. */
    note: String? = null,
) {
    val c = Jtv.colors
    JtvClickable(
        onClick = onClick, onLongClick = onLongClick, modifier = modifier.fillMaxWidth().heightIn(min = 84.dp),
        shape = StageShape.Row, container = if (isMoving) c.tx.copy(alpha = 0.16f) else Color.Transparent,
    ) { focused ->
        val fg = if (focused) c.invTx else c.tx
        Row(Modifier.align(Alignment.CenterStart).padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            ShowArt(program?.posterUrl, channel.logoUrl, channel.name, Modifier.size(120.dp, 68.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(program?.title ?: channel.name, style = textStyle(17.sp, FontWeight.SemiBold), color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (playing) Box(Modifier.padding(end = 6.dp).size(7.dp).background(fg, StageShape.Round))
                    if (number > 0) {
                        Text(number.toString(), style = textStyle(15.sp, FontWeight.SemiBold).copy(fontFeatureSettings = "tnum"), color = fg, maxLines = 1)
                        Spacer(Modifier.width(7.dp))
                    }
                    Text(note ?: if (program != null) channel.name else groupLabel(channel.group), style = textStyle(15.sp), color = fg.copy(alpha = 0.72f),
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (isFavorite) Icon(Icons.Filled.Star, contentDescription = stringResource(R.string.home_favourite), tint = fg.copy(alpha = 0.72f),
                        modifier = Modifier.padding(start = 6.dp).size(14.dp))
                }
                if (program != null && now >= program.startMs) JtvProgress(program.progress(now), Modifier.padding(top = 7.dp), color = fg, track = fg.copy(alpha = 0.22f))
            }
        }
    }
}

/**
 * A channel as plain words: number, logo, name and what is on, no picture. Large enough to read from the sofa.
 * [narrow] puts the show under the name, for the list beside the picture in the player.
 */
@Composable
internal fun StageListRow(
    channel: Channel, number: Int, program: EpgProgram?, now: Long, isFavorite: Boolean, isMoving: Boolean,
    onClick: () -> Unit, onLongClick: () -> Unit, modifier: Modifier = Modifier,
    playing: Boolean = false, narrow: Boolean = false,
) {
    val c = Jtv.colors
    JtvClickable(
        onClick = onClick, onLongClick = onLongClick, modifier = modifier.fillMaxWidth().heightIn(min = 56.dp),
        shape = StageShape.Row, container = if (isMoving) c.tx.copy(alpha = 0.16f) else Color.Transparent,
    ) { focused ->
        val fg = if (focused) c.invTx else c.tx
        val show = program?.title ?: groupLabel(channel.group)
        Row(Modifier.align(Alignment.CenterStart).padding(horizontal = 12.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (number > 0) number.toString() else "", style = textStyle(20.sp, FontWeight.Bold).copy(fontFeatureSettings = "tnum"), color = fg,
                maxLines = 1, softWrap = false, modifier = Modifier.widthIn(min = if (narrow) 44.dp else 56.dp))
            Spacer(Modifier.width(8.dp))
            // Always on its own dark plate: white logos would vanish on the white of the focused row.
            Box(Modifier.size(58.dp, 36.dp).background(PlateColor, StageShape.Picture).padding(horizontal = 5.dp, vertical = 4.dp)) {
                BareLogo(channel.logoUrl, Modifier.fillMaxSize(), Alignment.Center, onPlate = true, small = true)
            }
            Spacer(Modifier.width(14.dp))
            val name: @Composable (Modifier) -> Unit = { m ->
                Row(m, verticalAlignment = Alignment.CenterVertically) {
                    if (playing) Box(Modifier.padding(end = 7.dp).size(8.dp).background(fg, StageShape.Round))
                    Text(channel.name, style = textStyle(if (narrow) 18.sp else 20.sp, FontWeight.SemiBold), color = fg, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (isFavorite) Icon(Icons.Filled.Star, contentDescription = stringResource(R.string.home_favourite), tint = fg.copy(alpha = 0.72f),
                        modifier = Modifier.padding(start = 7.dp).size(16.dp))
                }
            }
            if (narrow) Column(Modifier.weight(1f)) {
                name(Modifier)
                if (show.isNotBlank()) Text(show, style = textStyle(15.sp), color = fg.copy(alpha = 0.8f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else {
                name(Modifier.weight(0.42f))
                Spacer(Modifier.width(20.dp))
                Text(show, style = textStyle(18.sp), color = fg.copy(alpha = 0.8f), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(0.58f))
                Box(Modifier.padding(start = 20.dp).width(96.dp)) {
                    if (program != null && now >= program.startMs) JtvProgress(program.progress(now), color = fg, track = fg.copy(alpha = 0.22f))
                }
            }
        }
    }
}
