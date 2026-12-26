package com.newoether.agora.ui.fold

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.newoether.agora.applock.AppLock
import com.newoether.agora.applock.AppLockActivity
import com.newoether.agora.data.FoldFeature
import com.newoether.agora.data.FoldSettings
import com.newoether.agora.data.FoldSettingsStore
import com.newoether.agora.phone.PhoneBeside
import com.newoether.agora.ui.theme.WithLargerChatText
import com.newoether.agora.viewmodel.ChatViewModel
import com.newoether.agora.widget.QuickStart
import com.newoether.agora.widget.setWidgetsOffered
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private const val DESK_TEXT_FACTOR = 1.25f

/** Tells everything inside how the phone is held and what the user wants NOIR to do about it. */
@Composable
internal fun FoldHost(viewModel: ChatViewModel, store: FoldSettingsStore, hub: ShortcutHub, content: @Composable () -> Unit) {
    val activity = LocalActivity.current
    val settings by store.settings.collectAsState(FoldSettings())
    val panes = rememberSaveable(saver = Saver(save = { it.second }, restore = { SidePanes(it) })) { SidePanes() }
    val state = rememberFoldState(
        settings.bend,
        onNudge = {
            if (settings.on(FoldFeature.NUDGE)) {
                if (viewModel.voiceChat.uiState.value.isSessionOpen) viewModel.voiceChat.stop() else hub.main.startVoice()
            }
        },
    ) {
        if (settings.on(FoldFeature.CLOSE_VOICE)) {
            if (viewModel.voiceChat.uiState.value.isSessionOpen) viewModel.voiceChat.stop()
            viewModel.speechOutput.stop()
        }
        if (settings.on(FoldFeature.CLOSE_LOCK) && activity != null) {
            val lock = AppLock.get(activity)
            if (lock.settings.value.enabled) {
                lock.close()
                // On a phone that goes on outside. If the screen goes off instead, coming back asks as always.
                activity.startActivity(AppLockActivity.over(activity))
            }
        }
    }
    val window = LocalWindowInfo.current.containerSize
    val (width, height) = with(LocalDensity.current) { window.width.toDp() to window.height.toDp() }
    val split = isSplitScreen()
    val resumed = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value == Lifecycle.State.RESUMED
    SideEffect {
        panes.settings = settings
        panes.fits = panesFit(width, height, state.foldable)
        panes.phonePlace = phonePlace(width, height, panes.fits)
        panes.canFollow = settings.on(FoldFeature.FOLLOW) && followFits(height, split)
        val cover = coverKind(state, width, height, split)
        // Opening the phone starts over, so the small view is there again the next time it is closed.
        if (cover == null) { panes.coverLeft = false; panes.coverTyping = false }
        panes.cover = cover
        if (resumed) PhoneBeside.wanted = settings.on(FoldFeature.PHONE) && (split || panes.fits)
    }
    LaunchedEffect(activity) {
        // An import or a reset can change it as well.
        store.settings.collect { stored -> activity?.let { setWidgetsOffered(it, stored.on(FoldFeature.WIDGET)) } }
    }
    CompositionLocalProvider(LocalFoldState provides state, LocalFoldSettings provides settings, LocalSidePanes provides panes) {
        val desk = rememberDeskFold()
        val view = LocalView.current
        val awake = desk != null && settings.on(FoldFeature.DESK_AWAKE)
        if (!panes.showsCover) DisposableEffect(view, awake) {
            view.keepScreenOn = awake
            onDispose { view.keepScreenOn = false }
        }
        Box(Modifier.fillMaxSize()) {
            WithLargerChatText(if (desk != null && settings.on(FoldFeature.DESK_TEXT)) DESK_TEXT_FACTOR else 1f, content)
            FoldFlash(state)
        }
    }
}

/** Waits until it is known whether this is the outer screen. The keyboard would cover it. */
@Composable
internal fun mayFocusAtStart(): Boolean {
    val state = LocalFoldState.current
    val panes = LocalSidePanes.current ?: return true
    return (!state.foldable || state.known) && !panes.showsCover
}

/** The chat, or in its place what is easier to use on a small screen. The chat stays as it is underneath. */
@Composable
internal fun ChatOrLive(viewModel: ChatViewModel, hub: ShortcutHub, chat: @Composable () -> Unit) {
    val panes = LocalSidePanes.current ?: return chat()
    val window = LocalWindowInfo.current.containerSize
    val (width, height) = with(LocalDensity.current) { window.width.toDp() to window.height.toDp() }
    val covered = panes.showsCover || panes.showsFollow
    val focus = LocalFocusManager.current
    LaunchedEffect(covered) { if (covered) focus.clearFocus() }
    QuickStarts(viewModel, panes, hub)
    Box(Modifier.fillMaxSize()) {
        Box(if (covered) Modifier.fillMaxSize().clearAndSetSemantics { } else Modifier.fillMaxSize()) { chat() }
        if (panes.cover != null || panes.canFollow) Live(viewModel, panes, hub.main, width, height)
    }
}

@Composable
private fun Live(viewModel: ChatViewModel, panes: SidePanes, actions: ChatActions, width: Dp, height: Dp) {
    val live = rememberLiveChat(viewModel)
    // Once per answer, and only if there is something to follow. Whoever goes back to the chat stays there.
    val acting = live.working && live.steps.isNotEmpty()
    LaunchedEffect(acting) { if (acting) panes.following = true }
    when {
        panes.showsCover -> CoverChat(viewModel, actions, live, width, height, panes) { panes.coverLeft = true }
        panes.showsFollow -> FollowView(viewModel, live, width, height) { panes.following = false }
    }
}

/** Does what a widget was tapped for, in the window that comes to the front and only once it is unlocked. */
@Composable
private fun QuickStarts(viewModel: ChatViewModel, panes: SidePanes, hub: ShortcutHub) {
    val wanted by QuickStart.wanted.collectAsState()
    val resumed = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value == Lifecycle.State.RESUMED
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(wanted, resumed) {
        val kind = wanted ?: return@LaunchedEffect
        if (!resumed || activity == null || AppLock.get(activity).locked) return@LaunchedEffect
        if (!QuickStart.wanted.compareAndSet(kind, null)) return@LaunchedEffect
        // Taking it ends this effect.
        scope.launch {
            if (!viewModel.isNewChatMode.value) viewModel.createNewChat()
            viewModel.isNewChatMode.first { it }
            repeat(2) { withFrameNanos { } }
            when (kind) {
                QuickStart.Kind.ASK -> if (panes.showsCover) panes.coverTyping = true else hub.main.focusInput()
                QuickStart.Kind.VOICE -> hub.main.startVoice()
            }
        }
    }
}
