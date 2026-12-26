package com.newoether.agora.ui.fold

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.assistant.AssistantAnswer
import com.newoether.agora.assistant.Question
import com.newoether.agora.assistant.plainMarkdown
import com.newoether.agora.viewmodel.ChatViewModel

/** Too low for a title, a chat and a field to write in. Each half is like that once the phone is turned. */
private val FOLLOW_MAX_HEIGHT = 500.dp

internal fun followFits(height: Dp, split: Boolean): Boolean = split && height < FOLLOW_MAX_HEIGHT

@Composable
internal fun isSplitScreen(): Boolean {
    // Read so that a change is noticed.
    LocalConfiguration.current
    return LocalActivity.current?.isInMultiWindowMode == true
}

/** What the AI does, step by step, with the whole window for it. For following along beside another app. */
@Composable
internal fun FollowView(viewModel: ChatViewModel, live: LiveChat, width: Dp, height: Dp, showChat: () -> Unit) {
    BackHandler(onBack = showChat)
    val scope = rememberCoroutineScope()
    val answer: (com.newoether.agora.assistant.AssistantQuestion, List<Int>) -> Unit =
        { question, choices -> viewModel.answer(scope, question, AssistantAnswer(choices)) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    live.exchange.question.orEmpty(), Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                IconButton(onClick = showChat) { Icon(Icons.Rounded.Forum, stringResource(R.string.fold_open_chat)) }
                if (live.working) FilledTonalIconButton(onClick = viewModel::stopGeneration) {
                    Icon(Icons.Rounded.Stop, stringResource(R.string.phone_stop))
                }
            }
            // Beside each other if there is more width than height. Every line counts here.
            if (width > height * 1.2f && live.exchange.answer != null) {
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (live.steps.isNotEmpty()) Steps(live, Modifier.weight(1f).fillMaxHeight())
                    Answer(live, Modifier.weight(1f).fillMaxHeight())
                }
            } else {
                if (live.steps.isNotEmpty()) Steps(live, Modifier.weight(1f).fillMaxWidth())
                if (live.exchange.answer != null) Answer(live, Modifier.weight(1f).fillMaxWidth())
            }
            live.question?.let { Question(it, Modifier, answer) }
        }
    }
}

@Composable
private fun Steps(live: LiveChat, modifier: Modifier) {
    val scroll = rememberScrollState()
    LaunchedEffect(live.steps.size, scroll.maxValue) { scroll.animateScrollTo(scroll.maxValue) }
    Column(modifier.verticalScroll(scroll).semantics { liveRegion = LiveRegionMode.Polite }) {
        live.steps.takeLast(SHOWN_STEPS).let { shown ->
            shown.forEachIndexed { index, step ->
                val now = live.working && index == shown.lastIndex
                LiveStep(step, running = now && step.toolResult == null, lines = if (now) 3 else 1)
            }
        }
    }
}

/** Follows what is written, unless the user scrolls up. */
@Composable
internal fun Answer(live: LiveChat, modifier: Modifier) {
    val scroll = rememberScrollState()
    val links = LocalUriHandler.current
    val color = MaterialTheme.colorScheme.primary
    val text = live.exchange.answer.orEmpty()
    LaunchedEffect(live.exchange.question) { scroll.scrollTo(0) }
    LaunchedEffect(scroll.maxValue) {
        if (live.working && scroll.maxValue - scroll.value < NEAR_END_PX) scroll.scrollTo(scroll.maxValue)
    }
    Text(
        remember(text, color) { plainMarkdown(text, color) { runCatching { links.openUri(it) } } },
        modifier.verticalScroll(scroll),
        style = MaterialTheme.typography.bodyLarge,
        color = if (live.exchange.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
    )
}

private const val SHOWN_STEPS = 60
private const val NEAR_END_PX = 300
