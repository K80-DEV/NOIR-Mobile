package com.newoether.agora.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.data.FoldFeature
import com.newoether.agora.data.agentName
import com.newoether.agora.model.Participant
import com.newoether.agora.ui.fold.ChatMood
import com.newoether.agora.ui.fold.NoirFace
import com.newoether.agora.ui.fold.chatMood
import com.newoether.agora.ui.fold.foldFeature
import com.newoether.agora.ui.fold.rememberFeeling
import com.newoether.agora.ui.settings.PillTabSwitcher
import com.newoether.agora.viewmodel.ChatViewModel
import com.newoether.agora.viewmodel.SpeechOutputState
import com.newoether.agora.viewmodel.VoiceChatPhase
import com.newoether.agora.viewmodel.VoiceChatUiState
import kotlinx.coroutines.CoroutineScope
import androidx.compose.ui.focus.FocusRequester

/** The list is on the other side: right, or left where one reads from the right. */
@Composable
internal fun panelOnOtherSide(): Boolean = foldFeature(FoldFeature.OTHER_SIDE)

/** The corners that point to the chat are round. */
@Composable
internal fun panelShape(): RoundedCornerShape = if (panelOnOtherSide()) RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp) else RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp)

@Composable
internal fun panelInsets(): WindowInsets = WindowInsets.systemBars.only(WindowInsetsSides.Vertical + if (panelOnOtherSide()) WindowInsetsSides.End else WindowInsetsSides.Start)

/** Beside or over the chat: the chats, or the face of the AI in their place. */
@Composable
internal fun ChatSidePanel(
    viewModel: ChatViewModel,
    drawerWidth: Dp,
    scope: CoroutineScope,
    inputFocusRequester: FocusRequester,
    drawerVisible: Boolean,
    onRequestClose: suspend () -> Unit,
    onSettingsButtonTop: (Float) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenTasks: () -> Unit,
    onOpenRemote: () -> Unit,
    onRequestRename: (String, String) -> Unit,
    onRequestDelete: (String) -> Unit,
) {
    val list: @Composable () -> Unit = {
        ChatDrawerContent(
            viewModel, drawerWidth, scope, inputFocusRequester, drawerVisible, onRequestClose, onSettingsButtonTop,
            onOpenSettings, onOpenTasks, onOpenRemote, onRequestRename, onRequestDelete,
        )
    }
    if (!foldFeature(FoldFeature.FACE_TAB)) return list()
    var face by rememberSaveable { mutableStateOf(false) }
    Surface(Modifier.width(drawerWidth).fillMaxHeight(), shape = panelShape(), tonalElevation = 1.dp) {
        Column {
            PillTabSwitcher(
                listOf(stringResource(R.string.panel_chats), stringResource(R.string.panel_face)), if (face) 1 else 0, { face = it == 1 },
                Modifier.statusBarsPadding().padding(start = 16.dp, end = 16.dp, top = 12.dp), tabHeight = 40.dp,
            )
            Box(Modifier.weight(1f).consumeWindowInsets(WindowInsets.statusBars)) { if (face) FacePanel(viewModel, drawerVisible) else list() }
        }
    }
}

/** What the face shows: a running call, else a voice that reads aloud, else the work on an answer. */
internal fun panelVoice(call: VoiceChatUiState, output: SpeechOutputState, levels: List<Float>?, mood: ChatMood?): VoiceChatUiState? = when {
    call.isSessionOpen -> call
    output is SpeechOutputState.Loading -> VoiceChatUiState(VoiceChatPhase.THINKING)
    output is SpeechOutputState.Speaking -> VoiceChatUiState(VoiceChatPhase.AI_SPEAKING, spectrumBars = levels ?: List(5) { 0.4f })
    mood == ChatMood.THINKS -> VoiceChatUiState(VoiceChatPhase.THINKING)
    mood == ChatMood.WORKS -> VoiceChatUiState(VoiceChatPhase.LISTENING)
    mood == ChatMood.WRITES -> VoiceChatUiState(VoiceChatPhase.AI_SPEAKING, spectrumBars = List(5) { 0.25f })
    else -> null
}

@Composable
private fun FacePanel(viewModel: ChatViewModel, visible: Boolean) {
    // The drawing goes on all the time, so not while nobody sees it.
    if (!visible) return
    val messages by viewModel.messages.collectAsState()
    val loading by viewModel.isLoading.collectAsState()
    val call by viewModel.voiceChat.uiState.collectAsState()
    val output by viewModel.speechOutput.state.collectAsState()
    val levels by viewModel.speechOutput.levels.collectAsState()
    val name by remember { viewModel.settings.settingsManager.agentName }.collectAsState("")
    val answer = messages.lastOrNull { it.participant == Participant.MODEL }
    val mood = if (loading && answer != null) chatMood(answer) else null
    val voice = panelVoice(call, output, levels, mood)
    val state = when {
        call.isSessionOpen || output !is SpeechOutputState.Idle -> null
        mood == ChatMood.THINKS -> R.string.panel_thinks
        mood == ChatMood.WORKS -> R.string.panel_works
        mood == ChatMood.WRITES -> R.string.panel_writes
        else -> R.string.panel_idle
    }
    Column(Modifier.fillMaxSize().navigationBarsPadding().padding(16.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        NoirFace(voice ?: VoiceChatUiState(), Modifier.weight(1f).fillMaxWidth(), feeling = rememberFeeling(messages))
        if (name.isNotBlank()) Text(name, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (state != null) Text(stringResource(state), Modifier.padding(8.dp).semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (output !is SpeechOutputState.Idle) TextButton(viewModel.speechOutput::stop) { Text(stringResource(R.string.translator_stop)) }
    }
}
