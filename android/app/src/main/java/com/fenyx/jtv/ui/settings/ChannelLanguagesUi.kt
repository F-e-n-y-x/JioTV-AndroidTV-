package com.fenyx.jtv.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.fenyx.jtv.R
import com.fenyx.jtv.ui.stage.*
import com.fenyx.jtv.ui.components.JtvButton
import com.fenyx.jtv.ui.main.MainViewModel

/**
 * Settings → Channels → Channel Languages: select which languages to show or hide in the app.
 * Applies across Home, Categories, Guide, Search, and Player.
 */
@Composable
internal fun ChannelLanguagesScreen(
    modifier: Modifier,
    mainViewModel: MainViewModel,
    onTab: ((com.fenyx.jtv.ui.main.PhoneTab) -> Unit)?,
    onClose: () -> Unit
) {
    val hiddenLangs by mainViewModel.hiddenLanguages.collectAsState()
    val langCounts = remember(mainViewModel) { mainViewModel.getAllLanguagesWithCounts() }

    // Sort languages: most channels first, then alphabetical
    val sortedLangs = remember(langCounts) {
        langCounts.keys.sortedWith(compareByDescending<String> { langCounts[it] ?: 0 }.thenBy { it })
    }

    val focus = remember { FocusRequester() }
    BackHandler { onClose() }

    FocusOnShow(focus)
    StageSubPage(
        modifier, stringResource(R.string.settings_channel_languages), stringResource(R.string.channel_languages_intro), onTab, onClose,
        side = {
            Spacer(Modifier.height(16.dp))
            val all: @Composable (Modifier) -> Unit = { m ->
                JtvButton(stringResource(R.string.channel_languages_show_all), { mainViewModel.setHiddenLanguages(emptySet()) }, m)
                if (sortedLangs.size > 1) JtvButton(stringResource(R.string.channel_languages_hide_all), {
                    // Keep the top language visible so the user never has 0 channels
                    val topLang = sortedLangs.firstOrNull() ?: "Hindi"
                    mainViewModel.setHiddenLanguages(sortedLangs.filter { it != topLang }.toSet())
                }, m)
            }
            if (isWideForm) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { all(Modifier.fillMaxWidth()) }
            else Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { all(Modifier) }
        },
    ) { m ->
        LazyColumn(m.hang().fadeEdges(), contentPadding = PaddingValues(bottom = 40.dp)) {
            itemsIndexed(sortedLangs, key = { _, lang -> lang }) { i, lang ->
                val count = langCounts[lang] ?: 0
                val isShown = lang !in hiddenLangs
                StageLine(
                    com.fenyx.jtv.ui.main.languageLabel(lang), {
                        mainViewModel.setHiddenLanguages(
                            if (!isShown) hiddenLangs - lang
                            // Don't let user hide the very last remaining visible language
                            else if (hiddenLangs.size >= sortedLangs.size - 1) hiddenLangs else hiddenLangs + lang
                        )
                    },
                    if (i == 0) Modifier.focusRequester(focus) else Modifier,
                    value = stringResource(if (isShown) R.string.categories_shown else R.string.categories_hidden),
                    hint = pluralStringResource(R.plurals.common_channel_count, count, count),
                )
            }
        }
    }
}
