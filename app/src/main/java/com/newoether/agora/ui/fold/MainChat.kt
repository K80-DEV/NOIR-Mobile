package com.newoether.agora.ui.fold

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import com.newoether.agora.TopLevelPresentation
import com.newoether.agora.data.FoldFeature
import com.newoether.agora.ui.chat.ChatApp
import com.newoether.agora.viewmodel.ChatViewModel
import kotlinx.coroutines.launch

/** The chat of the window with everything that can be beside it or in its place. [inFront] is false below the settings. */
@Composable
internal fun MainChat(
    viewModel: ChatViewModel,
    hub: ShortcutHub,
    inFront: Boolean,
    openFile: (String, String) -> Unit,
    openMedia: (List<String>, Int) -> Unit,
    openPdf: (List<String>, Int) -> Unit,
    autoWrapCodeBlocks: Boolean,
    hapticsEnabled: Boolean,
    openSettings: () -> Unit,
    chat: @Composable (focusReady: Boolean) -> Unit,
) {
    val panes = LocalSidePanes.current
    if (panes == null) {
        ChatLocals(viewModel) { chat(true) }
        return
    }
    val scope = rememberCoroutineScope()
    val activity = LocalActivity.current
    SideEffect {
        hub.enabled = inFront && panes.settings.on(FoldFeature.KEYS)
        if (!panes.showsSecond) hub.active = hub.main
        hub.main.sent = { if (panes.asksBoth) hub.second.ask(it) }
        hub.window[Shortcut.SECOND_CHAT] = { panes.toggleSecond() }
        hub.window[Shortcut.CLOSE] = {
            when {
                panes.close() -> Unit
                panes.showsFollow -> panes.following = false
                // The first window stays. Android closes that one.
                activity?.intent?.getBooleanExtra(com.newoether.agora.MainActivity.EXTRA_SECOND_WINDOW, false) == true -> activity.finish()
            }
        }
        hub.window[Shortcut.SETTINGS] = openSettings
        hub.window[Shortcut.SEARCH] = {
            if (!hub.main.listShown()) hub.main.run(Shortcut.LIST)
            hub.main.searchChats()
        }
    }
    val focusReady = mayFocusAtStart()
    val phone = rememberPhoneScreen(panes, inFront)
    ChatPanes(
        panes, hub, saveShare = { share -> scope.launch { viewModel.settings.settingsManager.foldables.change { it.copy(share = share) } } },
        second = {
            SecondChat(viewModel, openFile) { second -> SecondPane(second, openMedia, openFile, openPdf, openSettings, panes::closeSecond) }
        },
        panel = { preview, whole ->
            SidePanel(
                preview, whole, autoWrapCodeBlocks, hapticsEnabled,
                onNavigate = { index -> (panes.preview as? SidePreview.Media)?.let { panes.preview = it.copy(index = index) } },
                onMessage = { viewModel.emitSnackbar(it) }, onClose = { panes.preview = null },
            )
        },
        phone = { phone?.let { (runtime, screen) -> PhonePane(runtime, screen) { runtime.dockWish.value = false } } },
    ) { ChatLocals(viewModel) { ChatOrLive(viewModel, hub) { chat(focusReady) } } }
}

/** Everything that belongs to the whole window, such as tasks, is reached from the first chat. */
@Composable
private fun SecondPane(
    chat: ChatViewModel, openMedia: (List<String>, Int) -> Unit, openFile: (String, String) -> Unit,
    openPdf: (List<String>, Int) -> Unit, openSettings: () -> Unit, close: () -> Unit,
) {
    var pages by remember { mutableStateOf(emptySet<Int>()) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize()) {
            CompositionLocalProvider(LocalCloseChat provides close) { ChatApp(
                viewModel = chat, onOpenSettings = openSettings, onOpenTasks = {}, onOpenRemote = {},
                onMediaClick = openMedia, onFileContentClick = openFile, onPdfPagesClick = openPdf, onPdfPreviewSelect = openPdf,
                topLevelPresentation = TopLevelPresentation.CHAT, initialComposerFocusReady = false,
                pdfViewerSelection = pages, onInitPdfSelection = { pages = it },
                onTogglePdfSelection = { page -> pages = if (page in pages) pages - page else pages + page },
            ) }
        }
    }
}
