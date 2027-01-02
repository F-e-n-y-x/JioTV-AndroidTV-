package com.fenyx.jtv.ui.player

import com.fenyx.jtv.ui.stage.StageIcons
import androidx.compose.ui.graphics.vector.ImageVector
import com.fenyx.jtv.ui.stage.fadeEdges
import com.fenyx.jtv.ui.stage.hang
import com.fenyx.jtv.ui.stage.PanelTitle
import com.fenyx.jtv.ui.stage.StageLine
import com.fenyx.jtv.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import com.fenyx.jtv.data.Channel
import com.fenyx.jtv.ui.components.formatTime

/** Everything the options panel shows. Built by the player from its playback state. */
@Immutable
internal data class OptionsModel(
    val favourite: Boolean,
    /** The one Language choice: in-stream sound tracks plus sibling-language channels. */
    val langChoices: List<Pair<String, String>>,
    val langCurrent: String,
    /** The playing language, for display. */
    val langLabel: String,
    val quality: String,
    val aspect: Int,
    /** The usual picture size, when this channel has its own; null when it follows the usual one. */
    val usualAspect: Int? = null,
    val voice: Int,
    val autoVolume: Boolean,
    val sleep: Int,
    val paused: Boolean,
    val showRefresh: Boolean,
    val refreshing: Boolean,
    /** Available stream sources for this channel ("auto", "jio", "cncverse"). */
    val serverChoices: List<Pair<String, String>> = emptyList(),
    val serverCurrent: String = "auto",
    val serverLabel: String = "Auto",
)

/** Player actions the overlays can trigger. */
internal interface PlayerActions {
    fun toggleFavourite()
    /** A value from [OptionsModel.langChoices]. */
    fun pickLanguage(value: String)
    fun pickQuality(value: String)
    fun pickServer(value: String) {}
    /** A value from [aspectChoices]: a size for this channel, or [ASPECT_USE_USUAL] / [ASPECT_MAKE_USUAL]. */
    fun pickAspect(mode: Int)
    fun pickVoice(level: Int)
    fun toggleAutoVolume()
    fun pickSleep(minutes: Int)
    fun togglePause()
    fun openChannelList()
    fun openSettings()
    fun refreshLogin()
    fun zap(delta: Int)
    fun tune(group: String?, index: Int)
    fun back()
    /** Leave the player (on-screen Back button). */
    fun leave()
    /** Phone/tablet: the player can shrink into the in-app mini player (TV: false, Back leaves). */
    val canMinimize: Boolean get() = false
    /** Shrink into the mini player; where that isn't offered it leaves, like Back. */
    fun minimize() = leave()
    fun retry()
    /** Phone: go to landscape full screen, or back. */
    fun fullScreen(on: Boolean) {}
    /** Timeshift: seek within the live window (window coordinates; at the right end = live). */
    fun seekTo(ms: Long) {}
    /** Relative seek by [deltaMs] from the current position (used by OTT rewind/forward buttons). */
    fun seekBy(deltaMs: Long) {}
    /** Back to the live point, and play. */
    fun goLive() {}
    /** Replay [p], the show on now, from its start (Jio catch-up); live again when it catches up. */
    fun watchFromStart(p: com.fenyx.jtv.data.EpgProgram) {}
}

/**
 * The options panel: labelled rows on the main page, each opening an inline list where focus lands on
 * the current value. [entry] is the page it was opened on: picking a value there closes the panel
 * (opened from a phone button or a remote key), otherwise it returns to the main page.
 */
@Composable
internal fun OptionsPanel(
    page: OptionsPage,
    entry: OptionsPage,
    model: OptionsModel,
    channel: Channel?,
    epg: EpgSource,
    actions: PlayerActions,
    touch: Boolean,
    onPage: (OptionsPage) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    isOtt: Boolean = false,
) {
    val first = remember { FocusRequester() }
    val current = remember { FocusRequester() }
    var lastSub by remember { mutableStateOf<OptionsPage?>(null) }
    val subFocus = remember { OptionsPage.entries.associateWith { FocusRequester() } }

    LaunchedEffect(page) {
        if (touch) return@LaunchedEffect // touch shows a press effect only, never a focus highlight
        withFrameNanos { }
        runCatching {
            when {
                page != OptionsPage.Main -> current.requestFocus()
                lastSub != null -> subFocus.getValue(lastSub!!).requestFocus()
                else -> first.requestFocus()
            }
        }
    }

    fun done() {
        if (entry == OptionsPage.Main) onPage(OptionsPage.Main) else onClose()
    }
    fun open(p: OptionsPage) { lastSub = p; onPage(p) }

    Column(modifier) {
        val title = stringResource(when (page) {
            OptionsPage.Main -> R.string.player_options
            OptionsPage.Language -> R.string.player_language
            OptionsPage.Quality -> R.string.player_quality
            OptionsPage.Aspect -> R.string.player_aspect
            OptionsPage.Voice -> R.string.player_voice_boost
            OptionsPage.Sleep -> R.string.player_sleep_timer
            OptionsPage.Server -> R.string.player_server
        })
        val name = channel?.let { ch -> shownNumber(ch).let { if (it > 0) "$it  ${ch.name}" else ch.name } }
        PanelTitle(title, when {
            page == OptionsPage.Voice -> stringResource(R.string.player_voice_boost_hint)
            page == OptionsPage.Aspect && !isOtt -> stringResource(R.string.player_aspect_hint)
            else -> name
        })
        // The rows scroll under the title and fade out at the end, so the list never looks cut off.
        Column(Modifier.weight(1f, fill = false).hang().fadeEdges(bottom = 20.dp).verticalScroll(rememberScrollState()).padding(bottom = 20.dp)) {
            if (page == OptionsPage.Main) {
                if (!isOtt) OptionLine(R.string.player_favourite, PlayerIcons.StarBorder, "", Modifier.focusRequester(first), on = model.favourite) { actions.toggleFavourite() }
                // The show on now, from its start: only live (not while replaying) and when Jio can.
                val airing = if (!isOtt && channel != null && LocalReplay.current == null) rememberNowNext(epg, channel.id, always = true)?.now else null
                airing?.takeIf { channel != null && com.fenyx.jtv.data.Catchup.startOver(channel, it, com.fenyx.jtv.data.JioClock.nowMs()) != null }?.let { p ->
                    OptionLine(R.string.guide_watch_from_start, StageIcons.Replay, stringResource(R.string.player_started_at, formatTime(p.startMs))) { actions.watchFromStart(p); onClose() }
                }
                // Live TV hides a single language; OTT still shows the standard selectable row.
                if (model.langChoices.size > 1 || (isOtt && model.langChoices.size == 1)) OptionLine(R.string.player_language, StageIcons.Translate, model.langLabel, Modifier.focusRequester(subFocus.getValue(OptionsPage.Language)), more = true) { open(OptionsPage.Language) }
                OptionLine(R.string.player_quality, StageIcons.HighQuality, qualityLabel(model.quality), (if (isOtt) Modifier.focusRequester(first) else Modifier).focusRequester(subFocus.getValue(OptionsPage.Quality)), more = true) { open(OptionsPage.Quality) }
                if (!isOtt && model.serverChoices.size > 1) OptionLine(R.string.player_server, StageIcons.SwapHoriz, model.serverLabel, Modifier.focusRequester(subFocus.getValue(OptionsPage.Server)), more = true) { open(OptionsPage.Server) }
                OptionLine(R.string.player_aspect, StageIcons.AspectRatio, aspectLabel(model.aspect), Modifier.focusRequester(subFocus.getValue(OptionsPage.Aspect)), more = true) { open(OptionsPage.Aspect) }
                OptionLine(R.string.player_voice_boost, StageIcons.RecordVoiceOver, voiceLabel(model.voice), Modifier.focusRequester(subFocus.getValue(OptionsPage.Voice)), more = true) { open(OptionsPage.Voice) }
                OptionLine(R.string.player_auto_volume, StageIcons.VolumeUp, on = model.autoVolume) { actions.toggleAutoVolume() }
                OptionLine(R.string.player_sleep_timer, StageIcons.Bedtime, sleepLabel(model.sleep), Modifier.focusRequester(subFocus.getValue(OptionsPage.Sleep)), more = true) { open(OptionsPage.Sleep) }
                if (model.showRefresh) OptionLine(R.string.player_refresh_sign_in, StageIcons.Refresh, if (model.refreshing) stringResource(R.string.player_refreshing) else "") { actions.refreshLogin() }
                // LAN sync: send this channel to a paired TV on the same Wi-Fi (phone/tablet only).
                if (touch && !isOtt && channel != null) {
                    val tvs by com.fenyx.jtv.sync.LanSync.playTargets.collectAsState()
                    tvs.forEach { tv -> StageLine(stringResource(R.string.player_play_on, tv.name), { com.fenyx.jtv.sync.LanSync.playOn(tv.id, channel.id); onClose() }, icon = StageIcons.Tv) }
                }
                // Touch has the channels on the page, or behind their own button in full screen.
                if (!touch && !isOtt) OptionLine(R.string.player_channel_list, StageIcons.ViewList, more = true) { actions.openChannelList() }
                OptionLine(R.string.common_settings, StageIcons.Settings, more = true) { actions.openSettings() }
            } else {
                val (choices, cur) = when (page) {
                    OptionsPage.Language -> model.langChoices to model.langCurrent
                    OptionsPage.Quality -> QUALITY_OPTIONS.map { it.first to stringResource(it.second) } to model.quality
                    OptionsPage.Aspect -> aspectChoices(model) to (when (model.aspect) { 1 -> 3; 2 -> 4; else -> model.aspect }).toString()
                    OptionsPage.Voice -> VOICE_OPTIONS.map { it.first.toString() to stringResource(it.second) } to model.voice.toString()
                    OptionsPage.Server -> model.serverChoices to model.serverCurrent
                    else -> SLEEP_OPTIONS.map { it.toString() to sleepLabel(it) } to model.sleep.toString()
                }
                val curIndex = choices.indexOfFirst { it.first == cur }.coerceAtLeast(0)
                choices.forEachIndexed { i, (value, label) ->
                    StageLine(label, {
                        when (page) {
                            OptionsPage.Language -> actions.pickLanguage(value)
                            OptionsPage.Quality -> actions.pickQuality(value)
                            OptionsPage.Aspect -> actions.pickAspect(value.toInt())
                            OptionsPage.Voice -> actions.pickVoice(value.toInt())
                            OptionsPage.Sleep -> actions.pickSleep(value.toInt())
                            OptionsPage.Server -> actions.pickServer(value)
                            OptionsPage.Main -> {}
                        }
                        done()
                    }, if (i == curIndex) Modifier.focusRequester(current) else Modifier, current = value == cur)
                }
            }
            if (touch) StageLine(stringResource(if (page == OptionsPage.Main) R.string.common_close else R.string.common_back), { if (page == OptionsPage.Main) onClose() else done() })
        }
    }
}

@Composable
private fun OptionLine(label: Int, icon: ImageVector, value: String = "", modifier: Modifier = Modifier, on: Boolean? = null, more: Boolean = false, onClick: () -> Unit) =
    StageLine(stringResource(label), onClick, modifier, value = value, icon = icon, on = on, more = more)

