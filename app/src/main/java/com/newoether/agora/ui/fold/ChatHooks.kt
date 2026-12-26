package com.newoether.agora.ui.fold

import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.newoether.agora.assistant.plainMarkdown
import com.newoether.agora.viewmodel.VoiceChatPhase
import com.newoether.agora.viewmodel.VoiceChatUiState
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.assistant.lastExchange
import com.newoether.agora.data.FoldFeature
import com.newoether.agora.model.Participant
import com.newoether.agora.ui.chat.bottombar.rememberVoiceChatLaunchers
import com.newoether.agora.ui.icons.VoiceWaveformIcon
import com.newoether.agora.viewmodel.ChatViewModel
import com.newoether.agora.viewmodel.SpeechOutputState
import com.newoether.agora.viewmodel.readAhead

/** How much of the window the chat gives away at the bottom: [bar], or everything below the hinge on a table. */
@Composable
internal fun aboveHinge(desk: DeskFold?, bar: Dp): Dp {
    if (desk == null) return bar
    val height = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    return maxOf(bar, height - desk.top)
}

/** Tells the keyboard, the outer screen and the other chat how to use this chat. */
@Composable
internal fun ChatHooks(
    viewModel: ChatViewModel, ownerId: String, drafted: List<String>, input: TextFieldState,
    focus: () -> Unit, find: () -> Unit, listShown: () -> Boolean, list: () -> Unit,
) {
    val starts = input.text.isNotEmpty()
    LaunchedEffect(ownerId, starts) { if (starts) viewModel.readAhead(ownerId) }
    val actions = LocalChatActions.current ?: return
    val voice = rememberVoiceChatLaunchers(viewModel.voiceChat, ownerId)
    SideEffect {
        actions.input = input
        actions.focusInput = focus
        actions.listShown = listShown
        actions.startVoice = voice.startVoiceChat
        actions.ask = { text ->
            viewModel.conversationComposerSubmission.submit(ownerId = ownerId, text = text, attachmentIds = drafted)
        }
        actions[Shortcut.NEW_CHAT] = { if (!viewModel.isNewChatMode.value) viewModel.createNewChat(); focus() }
        actions[Shortcut.FIND] = find
        actions[Shortcut.STOP] = viewModel::stopGeneration
        actions[Shortcut.LIST] = list
    }
}

/** Sits across the table: the face, and what it says below it. A tap shows the chat instead, another one the face. */
@Composable
private fun FaceAboveHinge(viewModel: ChatViewModel, voice: VoiceChatUiState, height: Dp) {
    var hidden by remember { mutableStateOf(false) }
    val label = stringResource(if (hidden) R.string.fold_face_show else R.string.fold_face_hide)
    if (hidden) {
        Box(Modifier.fillMaxWidth().height(height).padding(16.dp), Alignment.BottomEnd) {
            NoirFace(voice, Modifier.size(72.dp).clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .clickable(onClickLabel = label) { hidden = false }.padding(8.dp))
        }
        return
    }
    val messages by viewModel.messages.collectAsState()
    val said = remember(messages) { lastExchange(messages).answer }
    Surface(Modifier.fillMaxWidth().height(height).clickable(onClickLabel = label) { hidden = true }, color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().statusBarsPadding().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            NoirFace(voice, Modifier.weight(1f).fillMaxWidth(), feeling = rememberFeeling(messages))
            // The end is what is being said, so that is what stays visible.
            if (voice.phase == VoiceChatPhase.AI_SPEAKING && said != null) Text(
                plainMarkdown(said, MaterialTheme.colorScheme.primary) {}, Modifier.widthIn(max = 640.dp),
                style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private val CONTROLS_MIN_HEIGHT = 84.dp

/**
 * Below the hinge of a phone that stands on a table: big buttons, because the lower half lies flat like a remote.
 * [barHeight] is what the field for text takes at the bottom.
 */
@Composable
internal fun ChatDeskControls(viewModel: ChatViewModel, desk: DeskFold?, barHeight: Dp) {
    val actions = LocalChatActions.current
    val voice by viewModel.voiceChat.uiState.collectAsState()
    val canTalk by viewModel.voiceChat.isAvailable.collectAsState()
    val context = LocalContext.current
    val startsVoice = foldFeature(FoldFeature.DESK_VOICE)
    // Only when it is put down, not when NOIR is opened on a phone that stands there already.
    var before by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(desk != null) {
        val stood = before
        before = desk != null
        val allowed = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (stood == false && desk != null && startsVoice && canTalk && allowed && !voice.isSessionOpen) actions?.startVoice?.invoke()
    }
    if (desk == null) return
    if (voice.isSessionOpen && foldFeature(FoldFeature.FACE)) FaceAboveHinge(viewModel, voice, desk.top)
    val height = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    val room = height - desk.bottom - barHeight
    if (room < CONTROLS_MIN_HEIGHT) return
    val working by viewModel.isLoading.collectAsState()
    val speaking by viewModel.speechOutput.state.collectAsState()
    val reader by viewModel.speechOutput.settings.collectAsState()
    val messages by viewModel.messages.collectAsState()
    val last = messages.lastOrNull { it.participant == Participant.MODEL }
    val text = remember(messages) { lastExchange(messages).answer }
    Column(
        Modifier.offset(y = desk.bottom).fillMaxWidth().height(room).padding(12.dp),
        Arrangement.spacedBy(12.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        if (voice.isSessionOpen && room > CONTROLS_MIN_HEIGHT * 1.6f) CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
            VoiceLevel(voice, Modifier.widthIn(max = 480.dp))
        }
        Row(Modifier.widthIn(max = 480.dp).fillMaxWidth(), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
            if (voice.isSessionOpen) {
                BigButton(if (voice.isMuted) Icons.Rounded.MicOff else VoiceWaveformIcon, if (voice.isMuted) R.string.voice_chat_unmute else R.string.voice_chat_mute, main = true) {
                    viewModel.voiceChat.toggleMute()
                }
                if (working) BigButton(Icons.Rounded.Stop, R.string.phone_stop, onClick = viewModel::stopGeneration)
                BigButton(Icons.Rounded.CallEnd, R.string.voice_chat_end, danger = true) { viewModel.voiceChat.stop() }
            } else {
                BigButton(Icons.Rounded.Add, R.string.new_chat) { if (!viewModel.isNewChatMode.value) viewModel.createNewChat() }
                if (working) BigButton(Icons.Rounded.Stop, R.string.phone_stop, main = true, onClick = viewModel::stopGeneration)
                else if (canTalk) BigButton(VoiceWaveformIcon, R.string.voice_chat_start, main = true) { actions?.startVoice?.invoke() }
                if (!working && reader.usable && last != null && text != null) {
                    val reads = speaking != SpeechOutputState.Idle
                    BigButton(if (reads) Icons.Rounded.Stop else Icons.AutoMirrored.Rounded.VolumeUp, if (reads) R.string.phone_stop else R.string.fold_read_aloud) {
                        if (reads) viewModel.speechOutput.stop() else viewModel.speechOutput.toggleSpeak(last.id, text)
                    }
                }
            }
        }
    }
}
