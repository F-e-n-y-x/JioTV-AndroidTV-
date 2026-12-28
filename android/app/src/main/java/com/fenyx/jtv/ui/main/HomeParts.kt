package com.fenyx.jtv.ui.main

import com.fenyx.jtv.ui.stage.StageIcons
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import com.fenyx.jtv.ui.stage.StageShape
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusDirection
import com.fenyx.jtv.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.ui.components.JtvClickable
import com.fenyx.jtv.ui.components.textStyle

/** Phone tabs. Shown under every top-level screen (Live TV, Guide, Search, Settings), never in the player. */
enum class PhoneTab { Live, Guide, Search, Settings }

/** Simple mode (Settings → Mode), or JioTV turned off with no playlist that has a guide: the tab bars leave out Guide. */
val LocalSimpleMode = androidx.compose.runtime.compositionLocalOf { false }

/** Opt-in OTT visibility: true only when JioTV and OTT are both enabled. */
val LocalOttVisible = androidx.compose.runtime.compositionLocalOf { false }

private class TabItem(val tab: PhoneTab, val label: String, val icon: ImageVector, val iconOn: ImageVector)

/** The four sections with their icons (outlined, filled when current), for the phone bar and the tablet rail. */
@Composable
private fun tabItems(): List<TabItem> = listOf(
    TabItem(PhoneTab.Live, stringResource(R.string.nav_live_tv), StageIcons.LiveTv, StageIcons.LiveTvFilled),
    TabItem(PhoneTab.Guide, stringResource(R.string.nav_guide), StageIcons.CalendarToday, StageIcons.CalendarTodayFilled),
    TabItem(PhoneTab.Search, stringResource(R.string.nav_search), Icons.Filled.Search, Icons.Filled.Search),
    TabItem(PhoneTab.Settings, stringResource(R.string.nav_settings), StageIcons.Settings, StageIcons.SettingsFilled),
).filter { !LocalSimpleMode.current || it.tab != PhoneTab.Guide }

/** Same black as the page, set off by one thin line; the current section is white and filled, the rest quiet. */
@Composable
fun PhoneBottomBar(selected: PhoneTab?, onSelect: (PhoneTab) -> Unit) {
    val line = Jtv.colors.line
    Row(Modifier.fillMaxWidth().background(Jtv.colors.bg).drawBehind { drawRect(line, size = Size(size.width, 1.dp.toPx())) }) {
        tabItems().forEach { t -> NavItem(t, t.tab == selected, Modifier.weight(1f).height(PhoneBottomBarHeight)) { onSelect(t.tab) } }
    }
}

/** TV: the four sections as plain words, top left on every top-level screen (Up from the content reaches them). */
@Composable
fun TvTabs(selected: PhoneTab?, onSelect: (PhoneTab) -> Unit, modifier: Modifier = Modifier, selectedFocusRequester: FocusRequester? = null) {
    // Shifted left by a tab's own padding, so the first word lines up with the page margin.
    // Coming up from the content lands on the current section, not the nearest word.
    val own = remember { FocusRequester() }
    val current = selectedFocusRequester ?: own
    Row(
        modifier.offset(x = -com.fenyx.jtv.ui.stage.TabInset)
            .focusProperties { onEnter = { if (requestedFocusDirection == FocusDirection.Up) runCatching { current.requestFocus() } } }
            .focusGroup(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        listOf(
            PhoneTab.Live to stringResource(R.string.nav_live_tv),
            PhoneTab.Guide to stringResource(R.string.nav_guide),
            PhoneTab.Search to stringResource(R.string.nav_search),
            PhoneTab.Settings to stringResource(R.string.nav_settings),
        ).filter { !LocalSimpleMode.current || it.first != PhoneTab.Guide }.forEach { (tab, label) ->
            com.fenyx.jtv.ui.stage.WordTab(label, tab == selected, { if (tab != selected) onSelect(tab) },
                if (tab == (selected ?: PhoneTab.Live)) Modifier.focusRequester(current) else Modifier, size = 17.sp)
        }
    }
}

/** Height of [PhoneBottomBar] (the mini player docks right above it). */
val PhoneBottomBarHeight = 60.dp

/** Width of [TabletNavRail]. */
val TabletRailWidth = 80.dp

/** Tablet: the same four tabs as the phone bar, down the left side. */
@Composable
fun TabletNavRail(selected: PhoneTab?, onSelect: (PhoneTab) -> Unit, modifier: Modifier = Modifier) {
    val line = Jtv.colors.line
    Column(
        modifier.width(TabletRailWidth).fillMaxHeight().background(Jtv.colors.bg)
            .drawBehind { val w = 1.dp.toPx(); drawRect(line, topLeft = Offset(size.width - w, 0f), size = Size(w, size.height)) }.padding(top = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        tabItems().forEach { t -> NavItem(t, t.tab == selected, Modifier.fillMaxWidth().height(64.dp)) { onSelect(t.tab) } }
    }
}

/** Icon over its name. */
@Composable
private fun NavItem(item: TabItem, current: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = Jtv.colors
    JtvClickable(onClick, modifier.semantics { this.selected = current }, shape = StageShape.Row) { focused ->
        val fg = if (focused) c.invTx else if (current) c.tx else c.t3
        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(if (current) item.iconOn else item.icon, contentDescription = null, tint = fg, modifier = Modifier.size(24.dp))
            Text(item.label, style = textStyle(12.sp, if (current) FontWeight.Bold else FontWeight.Medium), color = fg, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 4.dp))
        }
    }
}
