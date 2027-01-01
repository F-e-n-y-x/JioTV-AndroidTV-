package com.fenyx.jtv.ui.stage

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.fenyx.jtv.R
import com.fenyx.jtv.data.Channel
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.ui.components.JtvProgress
import com.fenyx.jtv.ui.components.KeyHint
import com.fenyx.jtv.ui.components.LocalNow
import com.fenyx.jtv.ui.components.NowNext
import com.fenyx.jtv.ui.components.formatTimeShort
import com.fenyx.jtv.ui.components.minutesLeft
import com.fenyx.jtv.ui.components.numberStyle
import com.fenyx.jtv.ui.components.progress
import com.fenyx.jtv.ui.components.textStyle
import com.fenyx.jtv.ui.main.PhoneTab
import com.fenyx.jtv.ui.main.TvTabs

/** What the big picture and the text beside it are about. */
internal data class Featured(val channel: Channel, val number: Int, val nowNext: NowNext?)

/**
 * TV and wide tablets. Opens with the show's picture over one row of channels; moving down turns that row
 * into a full grid and the picture steps aside ([expanded] = false), so 1,000 channels stay quick to reach.
 */
@Composable
internal fun StageHome(
    featured: State<Featured?>,
    expanded: Boolean,
    animate: Boolean,
    tabs: @Composable (Modifier, PaddingValues) -> Unit,
    /** Replaces the tabs while a favourite is being moved. */
    moving: String?,
    hints: List<Pair<String, String>>,
    onTab: (PhoneTab) -> Unit,
    grid: @Composable (Modifier) -> Unit,
) {
    val c = Jtv.colors
    val tv = Jtv.isTv
    val now = LocalNow.current
    val side = pageGutter
    BoxWithConstraints(Modifier.fillMaxSize().stageGround()) {
        val infoHeight = animateDpAsState(
            if (expanded) 250.dp else 40.dp, if (animate) tween(220) else snap(), label = "stage height",
        )
        if (expanded) {
            // Ends at the category words: over a bright picture they can't be read.
            val w = min(maxWidth * 0.634f, 760.dp)
            FeaturedArt(featured, Modifier.align(Alignment.TopEnd).size(w, min(w * 9f / 16f, if (tv) 342.dp else 330.dp)))
        }
        Column(Modifier.fillMaxSize().padding(top = if (tv) 27.dp else 16.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = side), verticalAlignment = Alignment.CenterVertically) {
                if (tv) TvTabs(PhoneTab.Live, onTab)
                Spacer(Modifier.weight(1f))
                FeaturedClock(featured, now, expanded)
            }
            Spacer(Modifier.height(12.dp))
            // The height is read while laying out, so its animation doesn't rebuild the page.
            Box(Modifier.fillMaxWidth().layout { m, k ->
                val h = infoHeight.value.roundToPx()
                val p = m.measure(k.copy(minHeight = h, maxHeight = h))
                layout(p.width, h) { p.place(0, 0) }
            }.clipToBounds().padding(horizontal = side)) { FeaturedInfo(featured, expanded, now) }
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth().padding(end = side), verticalAlignment = Alignment.CenterVertically) {
                if (moving != null) {
                    Text(moving, style = textStyle(16.sp, FontWeight.Bold), color = c.tx, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(start = side, top = 5.dp, bottom = 5.dp))
                } else {
                    tabs(Modifier.weight(1f), PaddingValues(start = side - TabInset, end = 24.dp))
                }
                if (tv) KeyHint(hints, Modifier.padding(start = 16.dp), keyColor = c.tx.copy(alpha = 0.8f), color = c.tx.copy(alpha = 0.6f))
            }
            Spacer(Modifier.height(6.dp))
            grid(Modifier.weight(1f).fillMaxWidth().padding(horizontal = side - RingRoom))
        }
    }
}

/** TV and wide tablets, "Simple list" (#82): the sections, the categories and one channel per line. No pictures. */
@Composable
internal fun StageListHome(
    tabs: @Composable (Modifier, PaddingValues) -> Unit, moving: String?, hints: List<Pair<String, String>>,
    onTab: (PhoneTab) -> Unit, list: @Composable (Modifier) -> Unit,
) {
    val c = Jtv.colors
    val tv = Jtv.isTv
    val side = pageGutter
    Column(Modifier.fillMaxSize().stageGround().padding(top = if (tv) 27.dp else 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = side), verticalAlignment = Alignment.CenterVertically) {
            if (tv) TvTabs(PhoneTab.Live, onTab)
            Spacer(Modifier.weight(1f))
            StageClock(LocalNow.current, onArt = false)
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth().padding(end = side), verticalAlignment = Alignment.CenterVertically) {
            if (moving != null) Text(moving, style = textStyle(18.sp, FontWeight.Bold), color = c.tx, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = side, top = 5.dp, bottom = 5.dp))
            else tabs(Modifier.weight(1f), PaddingValues(start = side - TabInset, end = 24.dp))
            if (tv) KeyHint(hints, Modifier.padding(start = 16.dp), keyColor = c.tx.copy(alpha = 0.8f), color = c.tx.copy(alpha = 0.6f))
        }
        Spacer(Modifier.height(6.dp))
        list(Modifier.weight(1f).fillMaxWidth().padding(horizontal = side - 12.dp))
    }
}

@Composable
private fun FeaturedArt(featured: State<Featured?>, modifier: Modifier) {
    featured.value?.let { StageArt(it.nowNext?.now?.posterUrl, it.channel.logoUrl, modifier) }
}

@Composable
private fun FeaturedClock(featured: State<Featured?>, now: Long, expanded: Boolean) =
    StageClock(now, onArt = expanded && featured.value?.nowNext?.now?.posterUrl != null)

@Composable
private fun BoxScope.FeaturedInfo(featured: State<Featured?>, expanded: Boolean, now: Long) {
    val f = featured.value ?: return
    if (expanded) StageInfo(f.channel, f.number, f.nowNext, now, Modifier.width(if (Jtv.isTv) 272.dp else 300.dp).height(250.dp))
    else StageInfoLine(f.channel, f.number, f.nowNext, now, Modifier.align(Alignment.CenterStart))
}

/** The time, top right. White on a picture whatever the theme. */
@Composable
internal fun StageClock(now: Long, onArt: Boolean, modifier: Modifier = Modifier) {
    Text(formatTimeShort(now), style = numberStyle(20.sp).copy(fontWeight = FontWeight.SemiBold),
        color = if (onArt) Color.White else Jtv.colors.tx, maxLines = 1, modifier = modifier)
}

/** The grid scrolls itself on Up/Down; focus alone (a mouse pointer crossing the cards) must not move it. */
@OptIn(ExperimentalFoundationApi::class)
private val Still = object : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = 0f
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun NoFocusScroll(content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalBringIntoViewSpec provides Still, content = content)

/**
 * Phone portrait: the last watched channel's show on top (tap to watch), categories, then the channels.
 * The picture moves away with the finger as the list goes up, and comes back at the top of the list.
 */
@Composable
internal fun StagePhone(
    featured: State<Featured?>,
    /** Only a long list moves the picture away: a short one would fit again and jump. */
    canFold: Boolean,
    /** Folded whatever the list does (a favourite is being moved). */
    forceFold: Boolean,
    tabs: @Composable (Modifier, PaddingValues) -> Unit,
    onWatch: () -> Unit,
    list: @Composable (Modifier) -> Unit,
) {
    val hasFeatured by remember(featured) { derivedStateOf { featured.value != null } }
    StagePhoneFrame(hasFeatured, 74.dp, canFold, forceFold, tabs, onWatch, { PhoneFeatured(featured, it) }) { m -> list(m.padding(horizontal = 6.dp)) }
}

/** The moving picture of [StagePhone] ([textHeight] of text under it), the words and the list. Live TV and OTT. */
@Composable
internal fun StagePhoneFrame(
    hasFeatured: Boolean, textHeight: Dp, canFold: Boolean, forceFold: Boolean,
    tabs: @Composable (Modifier, PaddingValues) -> Unit,
    onPicture: () -> Unit,
    /** Draws the picture (of the given height) and the text under it. */
    picture: @Composable (Dp) -> Unit,
    list: @Composable (Modifier) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize().stageGround()) {
        val artHeight = min(maxWidth * 9f / 16f, maxHeight * 0.32f)
        val density = LocalDensity.current
        val bar = WindowInsets.statusBars.getTop(density)
        val full = with(density) { (artHeight + textHeight).roundToPx() }
        val room = if (hasFeatured) (full - bar).coerceAtLeast(0) else 0
        // How far the picture has moved up, in pixels. Read while laying out and drawing only.
        val up = rememberSaveable { mutableFloatStateOf(0f) }
        LaunchedEffect(canFold, forceFold, room) {
            up.floatValue = if (forceFold) room.toFloat() else if (!canFold) 0f else up.floatValue.coerceAtMost(room.toFloat())
        }
        val scroll = remember(canFold, forceFold, room) {
            object : NestedScrollConnection {
                private fun move(dy: Float): Offset {
                    val before = up.floatValue
                    up.floatValue = (before - dy).coerceIn(0f, room.toFloat())
                    return Offset(0f, before - up.floatValue)
                }
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
                    if (canFold && !forceFold && available.y < 0f) move(available.y) else Offset.Zero
                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
                    if (canFold && !forceFold && available.y > 0f) move(available.y) else Offset.Zero
            }
        }
        Column(Modifier.fillMaxSize().nestedScroll(scroll)) {
            Box(Modifier.fillMaxWidth().clipToBounds().layout { m, k ->
                val h = if (room > 0) (full - up.floatValue.toInt()).coerceAtLeast(bar) else bar
                val p = m.measure(k.copy(minHeight = full, maxHeight = full))
                layout(p.width, h) { p.place(0, h - full) }
            }.graphicsLayer { alpha = if (room > 0) ((room - up.floatValue) / (room * 0.35f)).coerceIn(0f, 1f) else 0f }
                .clickable(enabled = hasFeatured, onClick = onPicture)) { picture(artHeight) }
            Row(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                tabs(Modifier.weight(1f), PaddingValues(start = 16.dp - TabInset, end = 12.dp))
            }
            list(Modifier.weight(1f).fillMaxWidth())
        }
    }
}

@Composable
private fun PhoneFeatured(featured: State<Featured?>, artHeight: Dp) {
    val f = featured.value ?: return
    val c = Jtv.colors
    val now = LocalNow.current
    val p = f.nowNext?.now
    StageArt(p?.posterUrl, f.channel.logoUrl, Modifier.fillMaxWidth().height(artHeight), fullWidth = true)
    Column(Modifier.offset(y = artHeight + 2.dp).fillMaxWidth().padding(horizontal = 16.dp)) {
        Text(p?.title ?: f.channel.name, style = textStyle(24.sp, FontWeight.Bold), color = c.tx, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (p?.posterUrl != null && f.channel.logoUrl.isNotBlank()) {
                BareLogo(f.channel.logoUrl, Modifier.size(38.dp, 24.dp), small = true)
                Spacer(Modifier.width(9.dp))
            }
            if (f.number > 0) {
                Text(f.number.toString(), style = textStyle(16.sp, FontWeight.Bold), color = c.tx, maxLines = 1)
                Spacer(Modifier.width(7.dp))
            }
            Text(f.channel.name, style = textStyle(16.sp), color = c.tx.copy(alpha = 0.8f), maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (p != null) {
                val left = p.minutesLeft(now)
                Text(androidx.compose.ui.res.pluralStringResource(R.plurals.home_min_left, left, left), style = textStyle(15.sp), color = c.tx.copy(alpha = 0.8f), maxLines = 1)
            }
        }
        if (p != null) JtvProgress(p.progress(now), Modifier.padding(top = 6.dp), color = c.tx, track = c.tx.copy(alpha = 0.24f))
    }
}
