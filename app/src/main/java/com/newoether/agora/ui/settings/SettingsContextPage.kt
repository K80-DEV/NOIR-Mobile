package com.newoether.agora.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.model.ContextBudget
import com.newoether.agora.ui.common.PersistedSliderFeedbackGate
import com.newoether.agora.ui.components.optionClickable
import com.newoether.agora.viewmodel.ChatViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsContextPage(viewModel: ChatViewModel, onBack: () -> Unit) {
    val window by viewModel.settings.maxContextWindow.collectAsState()
    val visualize by viewModel.settings.visualizeContextRollout.collectAsState()
    val showDocFab by viewModel.settings.showDocumentationFab.collectAsState()

    CollapsingSettingsScaffold(
        title = stringResource(R.string.context_title),
        onBack = onBack,
        floatingActionButton = { if (showDocFab) DocumentationFab("context.md") }
    ) {
        SettingsGroupColumn {
            SettingsGroup(
                title = stringResource(R.string.context_window_default),
                items = listOf(
                    {
                        val presets = ContextBudget.PRESETS
                        fun nearestIndex(value: Int): Int = presets.indices.minByOrNull {
                            kotlin.math.abs(presets[it] - value)
                        } ?: 3
                        val sliderGate = remember {
                            PersistedSliderFeedbackGate(
                                initialPersisted = window,
                                toDisplay = { value ->
                                nearestIndex(value).toFloat()
                                },
                            )
                        }
                        LaunchedEffect(window) { sliderGate.reconcile(window) }
                        val draftIndex = sliderGate.displayed
                        val draft = presets[draftIndex.toInt().coerceIn(0, presets.lastIndex)]
                        ContextSliderItem(
                            icon = Icons.Rounded.Memory,
                            label = stringResource(R.string.context_window),
                            description = stringResource(R.string.context_window_desc),
                            displayValue = ContextBudget.compactLabel(draft),
                            sliderValue = draftIndex,
                            valueRange = 0f..presets.lastIndex.toFloat(),
                            steps = presets.size - 2,
                            onValueChange = sliderGate::updateFromGesture,
                            onValueChangeFinished = {
                                // After a tap nothing has been drawn yet, so the values above are still the old ones.
                                val index = sliderGate.displayed
                                val committed = presets[index.toInt().coerceIn(0, presets.lastIndex)]
                                if (committed != window) {
                                    sliderGate.expectPersisted(committed, index)
                                    viewModel.settings.setMaxContextWindow(committed)
                                } else {
                                    sliderGate.settleWithoutWrite(window, index)
                                }
                            },
                        )
                    },
                    {
                        SettingsItem(
                            headlineContent = { Text(stringResource(R.string.context_visualize)) },
                            supportingContent = { Text(stringResource(R.string.context_visualize_desc)) },
                            leadingContent = {
                                Icon(
                                    Icons.Rounded.Visibility,
                                    null,
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            },
                            trailingContent = {
                                Switch(
                                    checked = visualize,
                                    onCheckedChange = viewModel.settings::setVisualizeContextRollout,
                                )
                            },
                            modifier = Modifier.clickable {
                                viewModel.settings.setVisualizeContextRollout(!visualize)
                            },
                        )
                    },
                ),
            )
            ContextLimitsGroup(viewModel)
        }
        if (showDocFab) { Spacer(modifier = Modifier.height(80.dp)) }
    }
}

@Composable
internal fun CompactModelItem(
    label: String,
    provider: String?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    SettingsItem(
        headlineContent = { Text(label, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal) },
        supportingContent = provider?.let {
            {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                )
            }
        },
        leadingContent = { RadioButton(selected = selected, onClick = onClick) },
        modifier = Modifier.optionClickable(onClick = onClick),
    )
}

@Composable
internal fun ContextSliderItem(
    icon: ImageVector,
    label: String,
    description: String,
    displayValue: String,
    sliderValue: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 2.dp),
            )
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = displayValue,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Slider(
                    value = sliderValue,
                    onValueChange = onValueChange,
                    valueRange = valueRange,
                    steps = steps,
                    onValueChangeFinished = onValueChangeFinished,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                )
            }
        }
    }
}
