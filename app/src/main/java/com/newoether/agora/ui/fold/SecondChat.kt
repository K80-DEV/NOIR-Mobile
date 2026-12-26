package com.newoether.agora.ui.fold

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.viewmodel.compose.viewModel
import com.newoether.agora.AgoraApplication
import com.newoether.agora.ui.chat.bottombar.LocalSpeechInput
import com.newoether.agora.ui.chat.message.LocalShellMarkdownMedia
import com.newoether.agora.ui.common.LocalSnackbarMessage
import com.newoether.agora.viewmodel.ChatViewModel
import com.newoether.agora.viewmodel.LocalSpeechOutput
import com.newoether.agora.viewmodel.LocalVoiceChat
import androidx.compose.ui.platform.LocalContext

/** What the parts of a chat look up. Each chat on screen speaks and listens for itself. */
@Composable
internal fun ChatLocals(chat: ChatViewModel, content: @Composable () -> Unit) = CompositionLocalProvider(
    LocalShellMarkdownMedia provides chat.shellMarkdownMedia,
    LocalSnackbarMessage provides { message -> chat.emitSnackbar(message) },
    LocalSpeechInput provides chat.speechInput,
    LocalSpeechOutput provides chat.speechOutput,
    LocalVoiceChat provides chat.voiceChat,
    content = content,
)

/** Another chat beside [first], with everything the first one can do. Both can answer at the same time. */
@Composable
internal fun SecondChat(first: ChatViewModel, openFile: (String, String) -> Unit, content: @Composable (ChatViewModel) -> Unit) {
    val application = LocalContext.current.applicationContext as AgoraApplication
    val factory = remember { application.requireContainer().chatViewModelFactory().second() }
    val chat: ChatViewModel = viewModel(key = "second_chat", factory = factory)
    // There is one place for messages in the window.
    LaunchedEffect(chat, first) { chat.snackbarMessage.collect { first.emitSnackbar(it.message, it.actionLabel, it.onAction) } }
    LaunchedEffect(chat, openFile) {
        chat.mediaPreview.fileContent.collect { content ->
            if (content != null) {
                openFile(chat.mediaPreview.fileName.value.orEmpty(), content)
                chat.mediaPreview.clear()
            }
        }
    }
    ChatLocals(chat) { content(chat) }
}
