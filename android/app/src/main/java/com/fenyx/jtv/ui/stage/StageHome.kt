package com.fenyx.jtv.ui.stage

import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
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
    featured: Featured?,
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
    val art = featured?.nowNext?.now?.posterUrl
    val tint = rememberShowTint(art)
    LaunchedEffect(art) { if (art != null) StageGround.lastPicture = art }
    BoxWithConstraints(Modifier.fillMaxSize().stageBackground(tint)) {
        val infoHeight by animateDpAsState(
            if (expanded) 250.dp else 40.dp, if (animate) tween(220) else snap(), label = "stage height",
        )
        if (expanded && featured != null) {
            val w = min(maxWidth * 0.634f, 760.dp)
            StageArt(art, featured.channel.logoUrl, tint, Modifier.align(Alignment.TopEnd).size(w, w * 9f / 16f))
        }
        Column(Modifier.fillMaxSize().padding(top = if (tv) 27.dp else 16.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = side), verticalAlignment = Alignment.CenterVertically) {
                if (tv) TvTabs(PhoneTab.Live, onTab)
                Spacer(Modifier.weight(1f))
                StageClock(now, onArt = expanded && art != null)
            }
            Spacer(Modifier.height(12.dp))
            Box(Modifier.fillMaxWidth().height(infoHeight).clipToBounds().padding(horizontal = side)) {
                if (featured != null) {
                    if (expanded) StageInfo(featured.channel, featured.number, featured.nowNext, now, Modifier.width(if (tv) 272.dp else 300.dp).height(250.dp))
                    else StageInfoLine(featured.channel, featured.number, featured.nowNext, now, Modifier.align(Alignment.CenterStart))
                }
            }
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
 * The picture folds away while the list is scrolled.
 */
@Composable
internal fun StagePhone(
    featured: Featured?,
    folded: Boolean,
    tabs: @Composable (Modifier, PaddingValues) -> Unit,
    onWatch: () -> Unit,
    list: @Composable (Modifier) -> Unit,
) {
    val c = Jtv.colors
    val now = LocalNow.current
    val p = featured?.nowNext?.now
    val tint = rememberShowTint(p?.posterUrl)
    LaunchedEffect(p?.posterUrl) { p?.posterUrl?.let { StageGround.lastPicture = it } }
    BoxWithConstraints(Modifier.fillMaxSize().stageBackground(tint)) {
        val artHeight = min(maxWidth * 9f / 16f, maxHeight * 0.32f)
        val fold by animateDpAsState(if (folded || featured == null) 0.dp else artHeight + 74.dp, tween(200), label = "stage fold")
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().height(fold).clipToBounds().clickable(enabled = featured != null, onClick = onWatch)) {
                if (featured != null && fold > 0.dp) {
                    StageArt(p?.posterUrl, featured.channel.logoUrl, tint, Modifier.fillMaxWidth().height(artHeight), fullWidth = true)
                    Column(Modifier.offset(y = artHeight + 2.dp).fillMaxWidth().padding(horizontal = 16.dp)) {
                        Text(p?.title ?: featured.channel.name, style = textStyle(24.sp, FontWeight.Bold), color = c.tx, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (featured.number > 0) {
                                Text(featured.number.toString(), style = textStyle(16.sp, FontWeight.Bold), color = c.tx, maxLines = 1)
                                Spacer(Modifier.width(7.dp))
                            }
                            Text(featured.channel.name, style = textStyle(16.sp), color = c.tx.copy(alpha = 0.8f), maxLines = 1,
                                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            if (p != null) {
                                val left = p.minutesLeft(now)
                                Text(androidx.compose.ui.res.pluralStringResource(R.plurals.home_min_left, left, left), style = textStyle(15.sp), color = c.tx.copy(alpha = 0.8f), maxLines = 1)
                            }
                        }
                        if (p != null) JtvProgress(p.progress(now), Modifier.padding(top = 6.dp), color = c.tx, track = c.tx.copy(alpha = 0.24f))
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().then(if (fold < 40.dp) Modifier.statusBarsPadding() else Modifier).padding(top = 6.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                tabs(Modifier.weight(1f), PaddingValues(start = 16.dp - TabInset, end = 12.dp))
            }
            list(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 6.dp))
        }
    }
}
