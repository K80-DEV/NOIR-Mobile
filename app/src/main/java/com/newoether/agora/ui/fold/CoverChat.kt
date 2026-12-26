package com.newoether.agora.ui.fold

import android.content.pm.ActivityInfo
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.newoether.agora.R
import com.newoether.agora.assistant.AssistantAnswer
import com.newoether.agora.assistant.AssistantQuestion
import com.newoether.agora.assistant.Question
import com.newoether.agora.data.FoldFeature
import com.newoether.agora.automation.link
import com.newoether.agora.data.local.TaskEntity
import com.newoether.agora.model.ChatConversation
import com.newoether.agora.ui.icons.VoiceWaveformIcon
import com.newoether.agora.ui.tasks.rememberTaskSaver
import com.newoether.agora.viewmodel.ChatViewModel
import com.newoether.agora.viewmodel.VoiceChatPhase
import com.newoether.agora.viewmodel.VoiceChatUiState
import com.newoether.agora.viewmodel.runningTaskIds
import com.newoether.agora.viewmodel.tasks
import kotlinx.coroutines.launch

private enum class CoverPage { NOW, CHATS, TASKS }
private const val RECENT_CHATS = 15

/**
 * The outer screen of a closed phone. One thing at a time, with buttons that a thumb finds without looking.
 * It is the same chat as inside: the text that was started here is in the field when the phone is opened.
 */
@Composable
internal fun CoverChat(
    viewModel: ChatViewModel, actions: ChatActions, live: LiveChat, width: Dp, height: Dp,
    panes: SidePanes, openChat: () -> Unit,
) {
    val voice by viewModel.voiceChat.uiState.collectAsState()
    val pager = rememberPagerState { CoverPage.entries.size }
    val scope = rememberCoroutineScope()
    val now: () -> Unit = { scope.launch { pager.animateScrollToPage(0) } }
    val typing = panes.coverTyping
    // It also stands on its edges like a tent. Then the outer screen is upside down.
    val activity = LocalActivity.current
    DisposableEffect(activity) {
        val before = activity?.requestedOrientation
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_USER
        onDispose { if (before != null) activity.requestedOrientation = before }
    }
    // Nobody touches the screen while talking.
    val view = LocalView.current
    DisposableEffect(view, voice.isSessionOpen) {
        view.keepScreenOn = voice.isSessionOpen
        onDispose { view.keepScreenOn = false }
    }
    BackHandler(enabled = typing || pager.currentPage != 0) { if (typing) panes.coverTyping = false else now() }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(8.dp)) {
            if (typing) {
                CoverInput(actions, live.question?.takeIf { it.kind == AssistantQuestion.Kind.OPEN }, close = { panes.coverTyping = false }) { question, text ->
                    if (question != null) viewModel.answer(scope, question, AssistantAnswer(text = text)) else actions.run(Shortcut.SEND)
                }
                return@Box
            }
            val pages: @Composable (Modifier) -> Unit = { modifier ->
                HorizontalPager(pager, modifier) { page ->
                    when (CoverPage.entries[page]) {
                        CoverPage.NOW -> NowPage(viewModel, live, voice, Modifier.fillMaxSize())
                        CoverPage.CHATS -> ChatsPage(viewModel) { id -> viewModel.selectConversation(id); now() }
                        CoverPage.TASKS -> TasksPage(viewModel)
                    }
                }
            }
            val buttons: @Composable () -> Unit = { CoverButtons(viewModel, actions, live, voice, type = { panes.coverTyping = true }, now) }
            // Turned sideways, height is what is missing.
            if (width > height * 1.15f) Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    CoverTitle(viewModel, pager.currentPage, openChat)
                    pages(Modifier.weight(1f).fillMaxWidth())
                }
                Column(Modifier.fillMaxHeight(), Arrangement.SpaceEvenly, Alignment.CenterHorizontally) { buttons() }
            } else Column(Modifier.fillMaxSize()) {
                CoverTitle(viewModel, pager.currentPage, openChat)
                pages(Modifier.weight(1f).fillMaxWidth())
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.SpaceEvenly, Alignment.CenterVertically) { buttons() }
            }
        }
    }
}

@Composable
private fun CoverTitle(viewModel: ChatViewModel, page: Int, openChat: () -> Unit) {
    val chat by viewModel.currentConversation.collectAsState()
    val isNew by viewModel.isNewChatMode.collectAsState()
    Row(Modifier.fillMaxWidth().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            when (CoverPage.entries[page]) {
                CoverPage.NOW -> chat?.title?.takeIf { !isNew && it.isNotBlank() } ?: stringResource(R.string.new_chat)
                CoverPage.CHATS -> stringResource(R.string.fold_cover_chats)
                CoverPage.TASKS -> stringResource(R.string.tasks)
            },
            Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        // Tells that there is more to the side.
        CoverPage.entries.forEach {
            Box(
                Modifier.padding(horizontal = 2.dp).size(if (it.ordinal == page) 8.dp else 5.dp)
                    .background(if (it.ordinal == page) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape),
            )
        }
        IconButton(onClick = openChat) { Icon(Icons.Rounded.OpenInFull, stringResource(R.string.fold_open_chat)) }
    }
}

@Composable
private fun NowPage(viewModel: ChatViewModel, live: LiveChat, voice: VoiceChatUiState, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    val hides = foldFeature(FoldFeature.COVER_PRIVATE)
    var shown by remember { mutableStateOf(false) }
    // Whoever looks at the phone later has to tap again.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { shown = false }
    Column(modifier.padding(horizontal = 8.dp), Arrangement.spacedBy(6.dp)) {
        if (voice.isSessionOpen) {
            if (foldFeature(FoldFeature.FACE)) NoirFace(voice, Modifier.fillMaxWidth().weight(1.2f), feeling = rememberFeeling(viewModel.messages.collectAsState().value))
            VoiceLevel(voice, Modifier.fillMaxWidth())
        }
        val step = live.steps.lastOrNull()
        if (live.working && step != null && step.toolResult == null) LiveStep(step, running = true, lines = 2)
        val question = live.question
        when {
            question != null -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                Question(question, Modifier.heightIn(max = 160.dp)) { asked, choices -> viewModel.answer(scope, asked, AssistantAnswer(choices)) }
            }
            live.exchange.answer == null -> Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
                if (live.working) CircularProgressIndicator() else if (!voice.isSessionOpen) Text(
                    stringResource(R.string.fold_cover_hello), textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            hides && !shown -> Column(
                Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable { shown = true },
                Arrangement.Center, Alignment.CenterHorizontally,
            ) {
                Icon(Icons.Rounded.VisibilityOff, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(R.string.fold_cover_show), style = MaterialTheme.typography.bodyLarge)
            }
            else -> Answer(live, Modifier.weight(1f).fillMaxWidth())
        }
    }
}

/** Status of the call, and how loud it is. */
@Composable
internal fun VoiceLevel(voice: VoiceChatUiState, modifier: Modifier) {
    Row(modifier.heightIn(min = 40.dp), Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
        voice.spectrumBars.forEachIndexed { index, level ->
            Box(
                Modifier.size(width = 6.dp, height = (6 + 30 * level.coerceIn(0f, 1f)).dp).background(
                    if (index % 2 == 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary, CircleShape,
                ),
            )
        }
        Text(
            stringResource(
                when {
                    voice.isMuted -> R.string.voice_chat_muted
                    voice.phase == VoiceChatPhase.CONNECTING -> R.string.assistant_getting_ready
                    voice.phase == VoiceChatPhase.THINKING -> R.string.voice_chat_thinking
                    voice.phase == VoiceChatPhase.AI_SPEAKING -> R.string.voice_chat_ai_speaking
                    else -> R.string.voice_chat_listening
                },
            ),
            Modifier.padding(start = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.labelLarge, maxLines = 1,
        )
    }
}

@Composable
private fun CoverButtons(viewModel: ChatViewModel, actions: ChatActions, live: LiveChat, voice: VoiceChatUiState, type: () -> Unit, now: () -> Unit) {
    val canTalk by viewModel.voiceChat.isAvailable.collectAsState()
    if (voice.isSessionOpen) {
        BigButton(if (voice.isMuted) Icons.Rounded.MicOff else VoiceWaveformIcon, if (voice.isMuted) R.string.voice_chat_unmute else R.string.voice_chat_mute) {
            viewModel.voiceChat.toggleMute()
        }
        if (live.working) BigButton(Icons.Rounded.Stop, R.string.phone_stop, onClick = viewModel::stopGeneration)
        BigButton(Icons.Rounded.CallEnd, R.string.voice_chat_end, danger = true) { viewModel.voiceChat.stop() }
        return
    }
    BigButton(Icons.Rounded.Keyboard, R.string.fold_cover_type, onClick = type)
    if (live.working) BigButton(Icons.Rounded.Stop, R.string.phone_stop, main = true, onClick = viewModel::stopGeneration)
    else if (canTalk) BigButton(VoiceWaveformIcon, R.string.voice_chat_start, main = true) { now(); actions.startVoice() }
    BigButton(Icons.Rounded.Add, R.string.new_chat) { viewModel.createNewChat(); now() }
}

@Composable
internal fun BigButton(icon: ImageVector, label: Int, main: Boolean = false, danger: Boolean = false, onClick: () -> Unit) {
    val content: @Composable () -> Unit = { Icon(icon, stringResource(label), Modifier.size(if (main) 32.dp else 24.dp)) }
    if (main || danger) FilledIconButton(
        onClick, Modifier.size(width = if (main) 84.dp else 64.dp, height = if (main) 64.dp else 56.dp),
        colors = if (danger) IconButtonDefaults.filledIconButtonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError)
        else IconButtonDefaults.filledIconButtonColors(),
        content = content,
    ) else FilledTonalIconButton(onClick, Modifier.size(width = 64.dp, height = 56.dp), content = content)
}

/** The keyboard takes most of a small screen. What is left belongs to the text. */
@Composable
private fun CoverInput(actions: ChatActions, question: AssistantQuestion?, close: () -> Unit, send: (AssistantQuestion?, String) -> Unit) {
    val focus = remember { FocusRequester() }
    // An answer to a question is no message, so it must not end up in the draft of one.
    val own = remember(question?.id) { TextFieldState() }
    val field = if (question != null) own else actions.input ?: own
    LaunchedEffect(Unit) { focus.requestFocus() }
    val submit = { if (field.text.isNotBlank()) { send(question, field.text.toString().trim()); close() } }
    Row(Modifier.fillMaxSize(), Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(
            state = field, modifier = Modifier.weight(1f).fillMaxHeight().focusRequester(focus),
            placeholder = { Text(question?.text ?: stringResource(R.string.fold_cover_type), maxLines = 3, overflow = TextOverflow.Ellipsis) },
            shape = RoundedCornerShape(20.dp), lineLimits = TextFieldLineLimits.MultiLine(),
        )
        Column(Modifier.fillMaxHeight(), Arrangement.SpaceBetween) {
            FilledIconButton(submit, Modifier.size(52.dp), enabled = field.text.isNotBlank()) { Icon(Icons.AutoMirrored.Rounded.Send, stringResource(R.string.send)) }
            IconButton(close, Modifier.size(52.dp)) { Icon(Icons.Rounded.Close, stringResource(R.string.provider_close)) }
        }
    }
}

@Composable
private fun ChatsPage(viewModel: ChatViewModel, open: (String) -> Unit) {
    val all by viewModel.conversations.collectAsState()
    val recent = remember(all) { all.orEmpty().filter { it.parentConversationId == null && it.taskId == null }.take(RECENT_CHATS) }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(recent, key = ChatConversation::id) { chat ->
            CoverRow(chat.title.ifBlank { stringResource(R.string.new_chat) }, bold = chat.hasUnreadGeneration, onClick = { open(chat.id) })
        }
    }
}

/** Runs what was set up inside, such as a morning report. */
@Composable
private fun TasksPage(viewModel: ChatViewModel) {
    val tasks by viewModel.tasks.collectAsState()
    val running by viewModel.runningTaskIds.collectAsState()
    val saver = rememberTaskSaver(viewModel)
    if (tasks.isEmpty()) Box(Modifier.fillMaxSize(), Alignment.Center) {
        Text(stringResource(R.string.task_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(tasks, key = TaskEntity::id) { task ->
            CoverRow(task.name.ifBlank { stringResource(R.string.task_name_hint) }) {
                if (task.id in running || task.link.task.running) CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), strokeWidth = 2.dp)
                else IconButton(onClick = { saver.run(task, preservePersistedEnabled = true) }) {
                    Icon(Icons.Rounded.PlayArrow, stringResource(R.string.fold_cover_run), tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

@Composable
private fun CoverRow(text: String, bold: Boolean = false, onClick: (() -> Unit)? = null, end: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).heightIn(min = 52.dp).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
        )
        end()
    }
}
