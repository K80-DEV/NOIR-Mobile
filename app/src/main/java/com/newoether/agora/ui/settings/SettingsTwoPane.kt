package com.newoether.agora.ui.settings

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.ui.components.CircularBackButton
import com.newoether.agora.ui.components.rememberBookFold
import com.newoether.agora.ui.settings.datacontrol.NoirSyncPage
import com.newoether.agora.ui.settings.datacontrol.SettingsDataControlPage
import com.newoether.agora.viewmodel.ChatViewModel

internal val SettingsTwoPaneMinWidth = 700.dp

/** Two fifths of the width, so that the page beside it keeps enough on an unfolded phone. */
internal fun settingsNavigationWidth(window: Dp): Dp = (window * 0.4f).coerceIn(280.dp, 400.dp)
private val SettingsNavigationPaneShape = RoundedCornerShape(
    topEnd = 24.dp,
    bottomEnd = 24.dp,
)

@Composable
internal fun SettingsTwoPaneScreen(
    viewModel: ChatViewModel,
    settingsGroups: List<SettingsGroupData>,
    navigationListState: LazyListState,
    selectedCategory: String,
    query: String,
    onQuery: (String) -> Unit,
    onCategorySelected: (String) -> Unit,
    onBack: () -> Unit,
    width: Dp,
) {
    val fold = rememberBookFold()
    val parentScrollPath = LocalSettingsScrollPath.current
    val retainScroll = LocalSettingsScrollRetentionActive.current
    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        SettingsNavigationPane(
            settingsGroups = settingsGroups,
            listState = navigationListState,
            selectedCategory = selectedCategory,
            query = query,
            onQuery = onQuery,
            onCategorySelected = onCategorySelected,
            onBack = onBack,
            modifier = Modifier
                .width(fold?.start ?: settingsNavigationWidth(width))
                .fillMaxHeight()
                .clip(SettingsNavigationPaneShape),
        )
        fold?.let { Spacer(Modifier.width(it.end - it.start)) }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .padding(horizontal = 16.dp),
            contentAlignment = Alignment.TopCenter,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .widthIn(max = SettingsContentMaxWidth)
                    .fillMaxWidth()
                    .clipToBounds(),
            ) {
                CompositionLocalProvider(LocalSettingsPaneBackButtonVisible provides false) {
                    Crossfade(
                        targetState = selectedCategory,
                        animationSpec = tween(durationMillis = 250),
                        label = "settingsCategory",
                    ) { category ->
                        CompositionLocalProvider(
                            LocalSettingsScrollPath provides (parentScrollPath + category),
                            LocalSettingsScrollRetentionActive provides (retainScroll && category == selectedCategory),
                        ) {
                            SettingsDestination(
                                category = category,
                                viewModel = viewModel,
                                onBack = onBack,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsNavigationPane(
    settingsGroups: List<SettingsGroupData>,
    listState: LazyListState,
    selectedCategory: String,
    query: String,
    onQuery: (String) -> Unit,
    onCategorySelected: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val found = rememberSettingsFound(settingsGroups, query)
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    Column(modifier = modifier.background(MaterialTheme.colorScheme.background)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 20.dp, top = statusBarTop + 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularBackButton(
                onClick = onBack,
                contentDescription = stringResource(R.string.back),
            )
            Spacer(Modifier.width(14.dp))
            Text(
                text = stringResource(R.string.settings_title),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
        }
        SettingsSearchField(query, onQuery, Modifier.padding(horizontal = 12.dp).padding(bottom = 4.dp))
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 12.dp,
                end = 12.dp,
                bottom = 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (found?.isEmpty() == true) item("nothing") { SettingsNothingFound() }
            val shown = found?.let { pages -> listOf(SettingsGroupData(items = pages.map { it.category })) } ?: settingsGroups
            shown.forEach { group ->
                group.titleRes?.let { titleRes ->
                    item("header:$titleRes") {
                        Text(
                            text = stringResource(titleRes),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(start = 12.dp, top = 18.dp, bottom = 6.dp),
                        )
                    }
                }
                group.items.forEach { category ->
                    item(category.key) {
                        SettingsNavigationItem(
                            category = category,
                            selected = category.key == selectedCategory,
                            onClick = { onCategorySelected(category.key) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsNavigationItem(
    category: SettingsCategory,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(24.dp)
    val containerColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            Color.Transparent
        },
        animationSpec = tween(durationMillis = 250),
        label = "settingsNavigationContainer",
    )
    val primaryContentColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.onSecondaryContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        animationSpec = tween(durationMillis = 250),
        label = "settingsNavigationPrimaryContent",
    )
    val iconColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.onSecondaryContainer
        } else {
            MaterialTheme.colorScheme.primary
        },
        animationSpec = tween(durationMillis = 250),
        label = "settingsNavigationIcon",
    )
    val supportingContentColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.75f)
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = tween(durationMillis = 250),
        label = "settingsNavigationSupportingContent",
    )
    Surface(
        color = containerColor,
        shape = shape,
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (category.iconRes != null) {
                Icon(
                    painter = painterResource(category.iconRes),
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = iconColor,
                )
            } else {
                Icon(
                    imageVector = checkNotNull(category.icon),
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = iconColor,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(category.titleRes),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = primaryContentColor,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = stringResource(category.descriptionRes),
                    style = MaterialTheme.typography.bodyMedium,
                    color = supportingContentColor,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
internal fun SettingsCategoryHome(
    settingsGroups: List<SettingsGroupData>,
    listState: androidx.compose.foundation.lazy.LazyListState,
    query: String,
    onQuery: (String) -> Unit,
    onBack: () -> Unit,
    onCategorySelected: (String) -> Unit,
) {
    val found = rememberSettingsFound(settingsGroups, query)
    CollapsingSettingsLazyScaffold(
        title = stringResource(R.string.settings_title),
        onBack = onBack,
        listState = listState,
    ) {
        item("search") { SettingsSearchField(query, onQuery) }
        if (found != null) {
            item("found") {
                Spacer(Modifier.height(20.dp))
                if (found.isEmpty()) SettingsNothingFound()
                found.forEachIndexed { index, page ->
                    SettingsGroupRow(index, found.size) {
                        SettingsCategoryRow(page.category, page.settings) { onCategorySelected(page.category.key) }
                    }
                }
            }
            return@CollapsingSettingsLazyScaffold
        }
        items(settingsGroups.size) { groupIndex ->
            val group = settingsGroups[groupIndex]
            Column(modifier = Modifier.fillMaxWidth()) {
                Spacer(modifier = Modifier.height(if (groupIndex == 0) 12.dp else 20.dp))
                group.titleRes?.let { SettingsGroupLabel(stringResource(it)) }
                group.items.forEachIndexed { index, category ->
                    SettingsGroupRow(index, group.items.size) {
                        SettingsCategoryRow(category) { onCategorySelected(category.key) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsNothingFound() = Text(
    text = stringResource(R.string.settings_search_empty),
    style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
)

@Composable
private fun SettingsCategoryRow(category: SettingsCategory, found: List<String> = emptyList(), onClick: () -> Unit) {
    SettingsItem(
        headlineContent = { Text(stringResource(category.titleRes)) },
        supportingContent = { Text(if (found.isEmpty()) stringResource(category.descriptionRes) else found.joinToString()) },
        leadingContent = {
            val painter = category.iconRes?.let { painterResource(it) }
                ?: rememberVectorPainter(checkNotNull(category.icon))
            Icon(painter, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
        },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
internal fun SettingsDestination(
    category: String,
    viewModel: ChatViewModel,
    onBack: () -> Unit,
) {
    when (category) {
        "provider" -> SettingsProviderPage(viewModel, onBack)
        "prompts" -> SettingsPromptsPage(viewModel, onBack)
        "models" -> SettingsModelsPage(viewModel, onBack)
        "hardware" -> SettingsHardwarePage(viewModel, onBack)
        "generation" -> SettingsGenerationPage(viewModel, onBack)
        "context" -> SettingsContextPage(viewModel, onBack)
        "harness" -> SettingsHarnessPage(viewModel, onBack)
        "websearch" -> SettingsWebSearchPage(viewModel, onBack)
        "imagegen" -> SettingsImageGenPage(viewModel, onBack)
        "voice", "speechrecognition" -> SettingsVoicePage(viewModel, onBack)
        "assistant" -> {
            val app = LocalContext.current.applicationContext as com.newoether.agora.NoirApplication
            val container = app.requireContainer()
            SettingsAssistantPage(
                container.assistantPreferences, viewModel.settings, { container.ears to container.chatRuntime.speechInput.localModels }, viewModel.convRepo.kinds,
                { rules, text -> com.newoether.agora.viewmodel.oneAnswer(viewModel.settings, container.providerRegistry, viewModel.settings.selectedModel.value, rules, text) }, container.helper, onBack,
            )
        }
        "profile" -> SettingsProfilePage((LocalContext.current.applicationContext as com.newoether.agora.NoirApplication).requireContainer().profile, viewModel, onBack)
        "phoneuse" -> SettingsPhoneUsePage(viewModel.settings, onBack)
        "shell" -> SettingsShellPage(viewModel, onBack)
        "interaction" -> SettingsInteractionPage(viewModel, onBack)
        "todo" -> SettingsTodoPage(viewModel, onBack)
        "subagents" -> SettingsSubagentPage(viewModel, onBack)
        "mcp" -> SettingsMcpPage(viewModel, onBack)
        "connections" -> {
            val app = LocalContext.current.applicationContext as com.newoether.agora.NoirApplication
            SettingsConnectorsPage(app.requireContainer().connectors, onBack)
        }
        "automation" -> SettingsAutomationPage(viewModel, onBack)
        "proxy" -> SettingsProxyPage(viewModel, onBack)
        "webui" -> SettingsWebUiPage(viewModel, onBack)
        "sync" -> NoirSyncPage(viewModel, onBack)
        "language" -> SettingsLanguagePage(viewModel, onBack)
        "titlegen" -> SettingsTitleGenPage(viewModel, onBack)
        "transcription" -> SettingsTranscriptionPage(viewModel, onBack)
        "search" -> SettingsSearchPage(viewModel, onBack)
        "memory" -> SettingsMemoryPage(viewModel, onBack)
        "skills" -> SettingsSkillsPage(viewModel, onBack)
        "datacontrol" -> SettingsDataControlPage(viewModel, onBack)
        "usage" -> SettingsUsagePage(viewModel, onBack)
        "appearance" -> SettingsAppearancePage(viewModel, onBack)
        "face" -> SettingsFacePage(viewModel.settings.settingsManager.foldables, onBack)
        "fold" -> SettingsFoldPage(viewModel.settings.settingsManager.foldables, onBack)
        "developer" -> SettingsDeveloperPage(viewModel, onBack, onDisabled = onBack)
        "about" -> SettingsAboutPage(viewModel, onBack)
        else -> SettingsProviderPage(viewModel, onBack)
    }
}
