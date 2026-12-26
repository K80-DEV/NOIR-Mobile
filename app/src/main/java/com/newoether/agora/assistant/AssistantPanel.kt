package com.newoether.agora.assistant

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Screenshot
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.ui.icons.AgoraMicFilledIcon

internal interface AssistantPanelActions {
    fun onClose()
    fun onMicrophone()
    fun onTyping(text: String)
    fun onSend(text: String)
    fun onStop()
    fun onAnswer(question: AssistantQuestion, choices: List<Int>)
    fun onScreen()
    fun onNewChat()
    fun onOpenApp()
    fun onSetup()
    fun onLink(address: String)
}

/** The panel at the bottom of the screen, over whatever app is open. */
@Composable
internal fun AssistantPanel(
    state: AssistantPanelState,
    hint: String?,
    name: String,
    actions: AssistantPanelActions,
) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        // Behind the card, so that only a tap outside it closes the panel.
        Box(
            Modifier.fillMaxSize().testTag(ASSISTANT_OUTSIDE).clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClickLabel = stringResource(R.string.phone_background_close),
                onClick = actions::onClose,
            ),
        )
        val answerHeight = maxHeight * ANSWER_SHARE
        Surface(
            modifier = Modifier
                .safeDrawingPadding()
                .padding(12.dp)
                .widthIn(max = 560.dp)
                .fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
            shadowElevation = 12.dp,
        ) {
            Column(
                Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Header(state, name, actions)
                if (state.status != AssistantStatus.LOCKED) {
                    Exchange(state, Modifier.heightIn(max = answerHeight), actions::onLink)
                    state.question?.let { Question(it, Modifier.heightIn(max = answerHeight), actions::onAnswer) }
                    if (state.microphoneMissing) {
                        FilledTonalButton(onClick = actions::onSetup) {
                            Text(stringResource(R.string.assistant_allow_microphone))
                        }
                    }
                    if (state.screenAvailable) ScreenChip(state.screenAttached, actions::onScreen)
                    if (hint != null) {
                        Text(
                            hint,
                            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (state.bars != null) LevelBars(state.bars)
                    Input(state, actions)
                }
            }
        }
    }
}

@Composable
private fun Header(state: AssistantPanelState, name: String, actions: AssistantPanelActions) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                statusText(state),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium,
                color = if (state.status == AssistantStatus.NOT_READY) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
        if (state.status != AssistantStatus.LOCKED) {
            HeaderButton(Icons.Rounded.Add, R.string.new_chat, actions::onNewChat)
            HeaderButton(Icons.AutoMirrored.Rounded.OpenInNew, R.string.assistant_open_app, actions::onOpenApp)
        }
        HeaderButton(Icons.Rounded.Tune, R.string.assistant_setup, actions::onSetup)
    }
}

@Composable
private fun HeaderButton(icon: ImageVector, @StringRes label: Int, onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(icon, stringResource(label)) }
}

@Composable
private fun Exchange(state: AssistantPanelState, modifier: Modifier, onLink: (String) -> Unit) {
    val (question, answer, failed) = state.exchange
    if (question != null) {
        Text(
            question,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
    }
    if (answer != null) {
        val scroll = rememberScrollState()
        LaunchedEffect(question) { scroll.scrollTo(0) }
        val linkColor = MaterialTheme.colorScheme.primary
        Text(
            remember(answer, linkColor) { plainMarkdown(answer, linkColor, onLink) },
            modifier.verticalScroll(scroll),
            style = MaterialTheme.typography.bodyLarge,
            color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Question(question: AssistantQuestion, modifier: Modifier, onAnswer: (AssistantQuestion, List<Int>) -> Unit) {
    val picked = remember(question) { mutableStateListOf<Int>() }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                question.text,
                modifier.verticalScroll(rememberScrollState()).semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyLarge,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                question.options.forEachIndexed { index, option ->
                    when {
                        question.several -> FilterChip(
                            selected = index in picked,
                            onClick = { if (!picked.remove(index)) picked += index },
                            label = { Text(option) },
                        )
                        index == 0 && question.kind != AssistantQuestion.Kind.OPEN ->
                            Button(onClick = { onAnswer(question, listOf(index)) }) { Text(option) }
                        else -> FilledTonalButton(onClick = { onAnswer(question, listOf(index)) }) { Text(option) }
                    }
                }
                if (question.several) {
                    Button(onClick = { onAnswer(question, picked.sorted()) }, enabled = picked.isNotEmpty()) {
                        Text(stringResource(R.string.send))
                    }
                }
            }
        }
    }
}

@Composable
private fun ScreenChip(attached: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = attached,
        onClick = onClick,
        label = {
            Text(stringResource(if (attached) R.string.assistant_screen_attached else R.string.assistant_ask_screen))
        },
        leadingIcon = {
            Icon(
                if (attached) Icons.Rounded.Check else Icons.Rounded.Screenshot,
                contentDescription = null,
                Modifier.size(18.dp),
            )
        },
    )
}

@Composable
private fun LevelBars(bars: List<Float>) {
    Row(
        Modifier.fillMaxWidth().height(28.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        bars.forEachIndexed { index, level ->
            Box(
                Modifier.size(width = 6.dp, height = (4 + 24 * level.coerceIn(0f, 1f)).dp).background(
                    if (index % 2 == 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
                    CircleShape,
                ),
            )
        }
    }
}

@Composable
private fun Input(state: AssistantPanelState, actions: AssistantPanelActions) {
    var text by rememberSaveable { mutableStateOf("") }
    val send = {
        val typed = text.trim()
        if (typed.isNotEmpty()) {
            text = ""
            actions.onSend(typed)
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it; actions.onTyping(it) },
            modifier = Modifier.weight(1f),
            placeholder = { Text(stringResource(R.string.assistant_type_or_talk)) },
            shape = RoundedCornerShape(24.dp),
            maxLines = 4,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { send() }),
        )
        val (icon, label, action) = when {
            text.isNotBlank() -> Triple(Icons.AutoMirrored.Rounded.Send, R.string.send, send)
            state.canStop -> Triple(Icons.Rounded.Stop, R.string.phone_stop, actions::onStop)
            state.status == AssistantStatus.MUTED ->
                Triple(Icons.Rounded.MicOff, R.string.voice_chat_unmute, actions::onMicrophone)
            state.microphoneOn -> Triple(AgoraMicFilledIcon, R.string.voice_chat_mute, actions::onMicrophone)
            else -> Triple(AgoraMicFilledIcon, R.string.assistant_talk, actions::onMicrophone)
        }
        FilledIconButton(onClick = { action() }, modifier = Modifier.size(52.dp)) {
            Icon(icon, stringResource(label))
        }
    }
}

@Composable
private fun statusText(state: AssistantPanelState): String = stringResource(
    when (state.status) {
        AssistantStatus.STARTING, AssistantStatus.PREPARING -> R.string.assistant_getting_ready
        AssistantStatus.NOT_READY -> R.string.assistant_not_ready
        AssistantStatus.LOCKED -> R.string.assistant_unlock_first
        AssistantStatus.READY -> R.string.assistant_tap_to_talk
        AssistantStatus.LISTENING -> R.string.voice_chat_listening
        AssistantStatus.MUTED -> R.string.voice_chat_muted
        AssistantStatus.THINKING -> R.string.voice_chat_thinking
        AssistantStatus.SPEAKING -> R.string.assistant_speaking
        AssistantStatus.SEARCHING -> R.string.assistant_searching
        AssistantStatus.USING_PHONE -> R.string.assistant_using_phone
        AssistantStatus.REMEMBERING -> R.string.assistant_remembering
        AssistantStatus.USING_TOOL -> R.string.assistant_using_tool
    },
    state.tool.orEmpty().replace('_', ' '),
)

internal const val ASSISTANT_OUTSIDE = "assistant_outside"
private const val ANSWER_SHARE = 0.38f
