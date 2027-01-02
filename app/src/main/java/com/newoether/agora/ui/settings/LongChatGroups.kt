package com.newoether.agora.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.newoether.agora.R
import com.newoether.agora.data.modelAliasDisplayName
import com.newoether.agora.data.modelDisplayName
import com.newoether.agora.data.modelProviderNameShown
import com.newoether.agora.data.providerDisplayName
import com.newoether.agora.model.ModelId
import com.newoether.agora.ui.common.PersistedSliderFeedbackGate
import com.newoether.agora.viewmodel.ChatViewModel

/** What happens when a chat no longer fits: the summary, the notebook, and what is left out. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LongChatGroups(viewModel: ChatViewModel) {
    val compact by viewModel.settings.contextCompactEnabled.collectAsState()
    val thresholdPercent by
        viewModel.settings.contextCompactThresholdPercent.collectAsState()
    val compactModel by viewModel.settings.contextCompactModel.collectAsState()
    val compactPrompt by viewModel.settings.contextCompactPrompt.collectAsState()
    val preserveSystemPrompt by viewModel.settings.contextCompactPreserveSystemPrompt.collectAsState()
    val retainCount by viewModel.settings.contextCompactRetainCount.collectAsState()
    val enabledModels by viewModel.settings.enabledModels.collectAsState()
    val aliases by viewModel.settings.modelAliases.collectAsState()
    val modelProviderNames by viewModel.settings.modelProviderNames.collectAsState()
    val customProviders by viewModel.settings.customProviders.collectAsState()
    var modelDialog by remember { mutableStateOf(false) }
    var promptDialog by remember { mutableStateOf(false) }

    SettingsGroup(
        title = stringResource(R.string.context_compact),
        items = buildList {
            add {
                SettingsItem(
                    headlineContent = { Text(stringResource(R.string.context_compact_model)) },
                    supportingContent = {
                        Text(
                            if (preserveSystemPrompt) {
                                stringResource(R.string.context_compact_model_preserved)
                            } else compactModel?.let {
                                modelDisplayName(it, aliases, customProviders, modelProviderNameShown(it, modelProviderNames))
                            } ?: stringResource(R.string.title_gen_current_model)
                        )
                    },
                    leadingContent = {
                        Icon(
                            Icons.Rounded.Layers,
                            null,
                            tint = if (preserveSystemPrompt) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                        )
                    },
                    // Preserve Context fixes the model to the conversation's own one, so
                    // this row only documents the choice until the toggle is switched off.
                    modifier = if (preserveSystemPrompt) {
                        Modifier.alpha(0.6f)
                    } else {
                        Modifier.clickable { modelDialog = true }
                    },
                )
            }
            add {
                SettingsItem(
                    headlineContent = { Text(stringResource(R.string.context_compact_auto)) },
                    supportingContent = { Text(stringResource(R.string.context_compact_auto_desc)) },
                    leadingContent = {
                        Icon(
                            Icons.Rounded.Compress,
                            null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    },
                    trailingContent = {
                        Switch(
                            checked = compact,
                            onCheckedChange = viewModel.settings::setContextCompactEnabled,
                        )
                    },
                    modifier = Modifier.clickable {
                        viewModel.settings.setContextCompactEnabled(!compact)
                    },
                )
            }
            if (compact) {
                add {
                    val sliderGate = remember {
                        PersistedSliderFeedbackGate(
                            initialPersisted = thresholdPercent,
                            toDisplay = { it.toFloat() },
                        )
                    }
                    LaunchedEffect(thresholdPercent) {
                        sliderGate.reconcile(thresholdPercent)
                    }
                    val draft = sliderGate.displayed
                    ContextSliderItem(
                        icon = Icons.Rounded.Compress,
                        label = stringResource(R.string.context_compact_threshold),
                        description = stringResource(
                            R.string.context_compact_threshold_desc,
                        ),
                        displayValue = "${draft.toInt()}%",
                        sliderValue = draft,
                        valueRange = 50f..100f,
                        steps = 0,
                        onValueChange = { sliderGate.updateFromGesture(kotlin.math.round(it)) },
                        onValueChangeFinished = {
                            val committed = sliderGate.displayed.toInt().coerceIn(50, 100)
                            if (committed != thresholdPercent) {
                                sliderGate.expectPersisted(
                                    committed,
                                    committed.toFloat(),
                                )
                                viewModel.settings
                                    .setContextCompactThresholdPercent(committed)
                            } else {
                                sliderGate.settleWithoutWrite(
                                    thresholdPercent,
                                    committed.toFloat(),
                                )
                            }
                        },
                    )
                }
            }
            add {
                val sliderGate = remember {
                    PersistedSliderFeedbackGate(
                        initialPersisted = retainCount,
                        toDisplay = { it.toFloat() },
                    )
                }
                LaunchedEffect(retainCount) { sliderGate.reconcile(retainCount) }
                val draft = sliderGate.displayed
                ContextSliderItem(
                    icon = Icons.Rounded.Memory,
                    label = stringResource(R.string.context_compact_retain),
                    description = stringResource(R.string.context_compact_retain_desc),
                    displayValue = draft.toInt().toString(),
                    sliderValue = draft,
                    valueRange = 0f..20f,
                    steps = 19,
                    onValueChange = sliderGate::updateFromGesture,
                    onValueChangeFinished = {
                        val committed = sliderGate.displayed.toInt()
                        if (committed != retainCount) {
                            sliderGate.expectPersisted(committed, committed.toFloat())
                            viewModel.settings.setContextCompactRetainCount(committed)
                        } else {
                            sliderGate.settleWithoutWrite(retainCount, committed.toFloat())
                        }
                    },
                )
            }
            add {
                SettingsItem(
                    headlineContent = {
                        Text(stringResource(R.string.context_compact_preserve_system))
                    },
                    supportingContent = {
                        Text(stringResource(R.string.context_compact_preserve_system_desc))
                    },
                    leadingContent = {
                        Icon(
                            Icons.Rounded.Compress,
                            null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    },
                    trailingContent = {
                        Switch(
                            checked = preserveSystemPrompt,
                            onCheckedChange = viewModel.settings::setContextCompactPreserveSystemPrompt,
                        )
                    },
                    modifier = Modifier.clickable {
                        viewModel.settings
                            .setContextCompactPreserveSystemPrompt(!preserveSystemPrompt)
                    },
                )
            }
            add {
                PromptSettingItem(
                    title = stringResource(R.string.context_compact_prompt),
                    description = stringResource(R.string.context_compact_prompt_desc),
                    prompt = compactPrompt,
                    onClick = { promptDialog = true },
                )
            }
        },
    )
    NotebookGroup(viewModel.settings.settingsManager.notebook)
    CompactMediaGroup(viewModel.settings.settingsManager.compactMedia, preserveSystemPrompt)

    if (modelDialog) {
        AlertDialog(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            onDismissRequest = { modelDialog = false },
            title = {
                Text(
                    stringResource(R.string.context_compact_select_model),
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                LazyColumn(modifier = Modifier.fillMaxWidth()) {
                    item {
                        CompactModelItem(
                            label = stringResource(R.string.title_gen_current_model),
                            provider = null,
                            selected = compactModel == null,
                            onClick = {
                                viewModel.settings.setContextCompactModel(null)
                                modelDialog = false
                            },
                        )
                    }
                    items(enabledModels.toList(), key = { it }) { model ->
                        val parsed = ModelId.parse(model)
                        CompactModelItem(
                            label = modelAliasDisplayName(
                                model,
                                aliases,
                                customProviders,
                            ),
                            provider = providerDisplayName(parsed.providerName, customProviders),
                            selected = compactModel == model,
                            onClick = {
                                viewModel.settings.setContextCompactModel(model)
                                modelDialog = false
                            },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { modelDialog = false }) {
                    Text(stringResource(R.string.provider_cancel))
                }
            },
        )
    }
    if (promptDialog) {
        PromptEditDialog(
            title = stringResource(R.string.context_compact_prompt),
            initialPrompt = compactPrompt,
            onDismiss = { promptDialog = false },
            onSave = viewModel.settings::setContextCompactPrompt,
        )
    }
}
