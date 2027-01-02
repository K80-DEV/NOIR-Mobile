package com.newoether.agora.ui.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.DataObject
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.res.stringResource
import com.newoether.agora.R
import com.newoether.agora.data.NotebookSettings
import com.newoether.agora.data.NotebookStore
import com.newoether.agora.ui.chat.THINKING_COUNTS
import com.newoether.agora.ui.chat.TOOL_COUNTS
import kotlinx.coroutines.launch

private val RESULT_LENGTHS = listOf(8_000, 16_000, 24_000, 50_000, 100_000)

/** How a long chat stays quick and still remembers. */
@Composable
internal fun NotebookGroup(store: NotebookStore) {
    val settings by remember(store) { store.settings }.collectAsState(NotebookSettings())
    val scope = rememberCoroutineScope()
    fun change(change: (NotebookSettings) -> NotebookSettings) { scope.launch { store.change(change) } }
    SettingsGroup(title = stringResource(R.string.notebook_group), items = buildList {
        add { SwitchRow(R.string.notebook_on, R.string.notebook_on_desc, Icons.Rounded.MenuBook, settings.on) { on -> change { it.copy(on = on) } } }
        if (settings.on) {
            add {
                SpeechDropdownItem(
                    title = stringResource(R.string.notebook_tools), description = stringResource(R.string.notebook_tools_desc), icon = Icons.Rounded.Build,
                    selectedLabel = settings.tools.toString(), options = TOOL_COUNTS.map { it.toString() to it.toString() }, selectedKey = settings.tools.toString(),
                    onSelect = { n -> change { it.copy(tools = n.toInt()) } },
                )
            }
            add {
                SpeechDropdownItem(
                    title = stringResource(R.string.notebook_thinking), description = stringResource(R.string.notebook_thinking_desc), icon = Icons.Rounded.Psychology,
                    selectedLabel = settings.thinking.toString(), options = THINKING_COUNTS.map { it.toString() to it.toString() }, selectedKey = settings.thinking.toString(),
                    onSelect = { n -> change { it.copy(thinking = n.toInt()) } },
                )
            }
        }
        add { SwitchRow(R.string.notebook_early, R.string.notebook_early_desc, Icons.Rounded.Schedule, settings.early) { on -> change { it.copy(early = on) } } }
        add {
            SpeechDropdownItem(
                title = stringResource(R.string.notebook_result), description = stringResource(R.string.notebook_result_desc), icon = Icons.Rounded.DataObject,
                selectedLabel = settings.result.toString(), options = RESULT_LENGTHS.map { it.toString() to it.toString() }, selectedKey = settings.result.toString(),
                onSelect = { n -> change { it.copy(result = n.toInt()) } },
            )
        }
        add { SwitchRow(R.string.notebook_shorten, R.string.notebook_shorten_desc, Icons.Rounded.Compress, settings.shortenResults) { on -> change { it.copy(shortenResults = on) } } }
        add { SwitchRow(R.string.notebook_ahead, R.string.notebook_ahead_desc, Icons.Rounded.Bolt, settings.readAhead) { on -> change { it.copy(readAhead = on) } } }
    })
}
