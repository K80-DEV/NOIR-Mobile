package com.newoether.agora.ui.fold

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CallSplit
import androidx.compose.material.icons.rounded.CloseFullscreen
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VerticalSplit
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.newoether.agora.MainActivity
import com.newoether.agora.R
import com.newoether.agora.data.FoldFeature
import com.newoether.agora.data.FoldSettings
import com.newoether.agora.ui.components.AgoraDropdownMenuItem
import com.newoether.agora.ui.components.BookFold
import com.newoether.agora.ui.components.rememberBookFold

/** What the panel beside the chat shows. */
internal sealed interface SidePreview {
    data class File(val name: String, val content: String) : SidePreview
    data class Media(val urls: List<String>, val index: Int, val pdf: Boolean = false) : SidePreview
    data class Web(val title: String?, val code: String) : SidePreview
}

/** The second part of the window. A file lies over the screen of the AI, and both lie over the second chat, which comes back. */
@Stable
internal class SidePanes(second: Boolean = false) {
    /** Whether there is room beside the chat, as of the last layout. */
    var fits by mutableStateOf(false)
    var settings by mutableStateOf(FoldSettings())
    var second by mutableStateOf(second)
    var preview by mutableStateOf<SidePreview?>(null)
    /** What is sent in the first chat also goes to the second. Off again when the second chat is closed. */
    var both by mutableStateOf(false)

    /** The AI works on its background screen. */
    var phoneRuns by mutableStateOf(false)
    /** What the user chose for this time, or null, see `PhoneUseRuntime.dockWish`. */
    var phoneWish by mutableStateOf<Boolean?>(null)
    /** Tells the phone about a new choice. */
    var wishPhone: (Boolean) -> Unit = { phoneWish = it }
    /** Where there is room for it in this window. */
    var phonePlace by mutableStateOf<PhonePlace?>(null)

    /** The outer screen, if NOIR is on it. */
    var cover by mutableStateOf<CoverKind?>(null)
    /** The user wants the normal chat there. Until the phone is opened. */
    var coverLeft by mutableStateOf(false)
    var coverTyping by mutableStateOf(false)
    /** The steps of the AI are shown instead of the chat. */
    var following by mutableStateOf(false)
    var canFollow by mutableStateOf(false)

    val showsCover: Boolean get() = !coverLeft && when (cover) {
        CoverKind.SMALL -> settings.on(FoldFeature.COVER)
        CoverKind.TALL -> settings.on(FoldFeature.COVER_TALL)
        null -> false
    }
    val showsFollow: Boolean get() = following && canFollow && !showsCover && !(phoneWish == true && offersPhone)

    val offersPanel: Boolean get() = fits && settings.on(FoldFeature.PANEL)
    val offersSecond: Boolean get() = fits && settings.on(FoldFeature.SECOND_CHAT)
    val showsSecond: Boolean get() = second && offersSecond
    val offersPhone: Boolean get() = phoneRuns && phonePlace != null
    /** By itself only on a wide screen. On any other phone the user has to ask for it. */
    val showsPhone: Boolean get() = offersPhone && preview == null && !showsCover && !showsFollow &&
        (phoneWish ?: (fits && settings.on(FoldFeature.PHONE_SCREEN)))
    val asksBoth: Boolean get() = both && showsSecond && settings.on(FoldFeature.ASK_BOTH)

    /** False if it has to be shown over the whole screen instead. */
    fun show(content: SidePreview): Boolean {
        if (offersPanel) preview = content
        return offersPanel
    }

    /** Closes what lies on top. False if nothing was open. */
    fun close(): Boolean = when {
        preview != null -> { preview = null; true }
        showsPhone -> { wishPhone(false); true }
        showsSecond -> { closeSecond(); true }
        else -> false
    }

    fun closeSecond() {
        second = false
        both = false
    }

    fun toggleSecond() {
        if (second) closeSecond() else if (offersSecond) {
            second = true
            preview = null
            // It would lie over the chat that was just opened.
            wishPhone(false)
        }
    }
}

internal val LocalSidePanes = staticCompositionLocalOf<SidePanes?> { null }

private val PANES_MIN_WIDTH = 700.dp
private val PANES_MIN_HEIGHT = 480.dp
private val PANE_MIN_WIDTH = 300.dp

/**
 * An unfolded phone or a tablet. A normal phone that is held sideways is too low. A foldable is not: there the user
 * chose a big screen, and a flip that is turned has its hinge in the middle.
 */
internal fun panesFit(width: Dp, height: Dp, foldable: Boolean): Boolean =
    width >= PANES_MIN_WIDTH && (foldable || height >= PANES_MIN_HEIGHT)

/** A phone that is held upright has room above the chat, one that is turned has room beside it. */
internal enum class PhonePlace { BESIDE, ABOVE }

internal fun phonePlace(width: Dp, height: Dp, panes: Boolean): PhonePlace? = when {
    panes || (width >= PANE_MIN_WIDTH * 2 && width > height) -> PhonePlace.BESIDE
    height >= ABOVE_MIN_HEIGHT -> PhonePlace.ABOVE
    else -> null
}

private val ABOVE_MIN_HEIGHT = 600.dp
/** What the screen of the AI gets of the height above the chat. While the user writes, only its bar stays. */
private const val ABOVE_SHARE = 0.4f
private val ABOVE_BAR = 56.dp
/** The chat needs more of a turned phone than the upright screen of the AI does. */
private const val TURNED_SHARE = 0.64f

/** Where the left part ends and the right one begins. [share] belongs to the chat, which is right if [swapped]. */
internal fun paneSplit(width: Dp, share: Float, swapped: Boolean, fold: BookFold?): BookFold {
    if (fold != null) return fold
    val least = minOf(PANE_MIN_WIDTH, width / 2)
    val start = (width * if (swapped) 1f - share else share).coerceIn(least, width - least)
    return BookFold(start, start)
}

/** A part of the window that says it is a window of its own size, so what is in it uses the layout for that size. */
private class PaneInfo(private val window: WindowInfo, override val containerSize: IntSize, override val containerDpSize: DpSize) : WindowInfo {
    override val isWindowFocused: Boolean get() = window.isWindowFocused
    override val keyboardModifiers get() = window.keyboardModifiers
}

@Composable
private fun Pane(modifier: Modifier, width: Dp, whole: Boolean, height: Dp? = null, content: @Composable () -> Unit) {
    val window = LocalWindowInfo.current
    val density = LocalDensity.current
    val info = if (whole) window else remember(window, width, height, density, window.containerSize) {
        with(density) {
            val high = height?.roundToPx() ?: window.containerSize.height
            PaneInfo(window, IntSize(width.roundToPx(), high), DpSize(width, high.toDp()))
        }
    }
    Box(modifier.width(width).then(if (height == null) Modifier.fillMaxHeight() else Modifier.height(height)).clipToBounds()) {
        CompositionLocalProvider(LocalWindowInfo provides info, LocalInPane provides !whole, content = content)
    }
}

/** Remembers which of the two chats is used, for the keyboard. */
private fun Modifier.marksActive(hub: ShortcutHub?, actions: ChatActions?): Modifier = if (hub == null || actions == null) this else
    onFocusEvent { if (it.hasFocus) hub.active = actions }.pointerInput(hub, actions) {
        awaitPointerEventScope { while (true) { awaitPointerEvent(PointerEventPass.Initial); hub.active = actions } }
    }

/** [chat] stays the same composition whether something is beside it or not, so it keeps its place and its text. */
@Composable
internal fun ChatPanes(
    panes: SidePanes,
    hub: ShortcutHub?,
    saveShare: (Float) -> Unit,
    second: @Composable () -> Unit,
    panel: @Composable (SidePreview, wholeScreen: Boolean) -> Unit,
    phone: @Composable () -> Unit,
    chat: @Composable () -> Unit,
) {
    val window = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val width = with(density) { window.width.toDp() }
    val preview = panes.preview
    val beside = (panes.fits && (preview != null || panes.showsSecond)) || (panes.showsPhone && panes.phonePlace == PhonePlace.BESIDE)
    val screenHeight = if (panes.showsPhone && panes.phonePlace == PhonePlace.ABOVE) rememberAboveHeight(with(density) { window.height.toDp() }) else null
    val chatHeight = screenHeight?.let { with(density) { window.height.toDp() } - it }
    val fold = rememberBookFold()
    val swapped = panes.settings.on(FoldFeature.SWAP)
    var dragged by remember(panes.settings.share, swapped) { mutableFloatStateOf(panes.settings.share) }
    val split = paneSplit(width, if (panes.fits) dragged else TURNED_SHARE, swapped, fold)
    val sideWidth = when { !beside -> width; swapped -> split.start; else -> width - split.end }
    val sideOffset = if (beside && !swapped) split.end else 0.dp

    Box(Modifier.fillMaxSize()) {
        Pane(
            Modifier.offset(x = if (beside && swapped) split.end else 0.dp, y = screenHeight ?: 0.dp).marksActive(hub, hub?.main)
                .consumeWindowInsets(if (screenHeight == null) WindowInsets(0) else WindowInsets.statusBars),
            width = when { !beside -> width; swapped -> width - split.end; else -> split.start },
            whole = !beside && screenHeight == null, height = chatHeight,
        ) { CompositionLocalProvider(LocalChatActions provides hub?.main, LocalStartsLower provides (screenHeight != null), content = chat) }
        if (panes.showsSecond) {
            Pane(Modifier.offset(x = sideOffset).marksActive(hub, hub?.second), sideWidth, whole = false) {
                CompositionLocalProvider(LocalChatActions provides hub?.second, content = second)
            }
        }
        // Folded while it was open, it goes back to its floating window.
        if (screenHeight != null) {
            Pane(Modifier.consumeWindowInsets(WindowInsets.navigationBars), width, whole = false, height = screenHeight, content = phone)
        } else if (panes.showsPhone) Pane(Modifier.offset(x = sideOffset), sideWidth, whole = false, content = phone)
        // Folded while it was open: it goes on over the whole screen.
        if (preview != null) Pane(Modifier.offset(x = sideOffset), sideWidth, whole = !beside) { panel(preview, !beside) }
        if (beside) {
            Divider(
                Modifier.offset(x = (split.start + split.end) / 2 - DIVIDER_TOUCH / 2), movable = fold == null && panes.fits, share = dragged,
                move = { px -> dragged = (dragged + with(density) { px.toDp() } / width * if (swapped) -1f else 1f).coerceIn(FoldSettings.SHARES) },
                save = { saveShare(dragged) },
            )
        }
    }
}

/** Writing needs the room, so only the bar stays while the keyboard is open. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun rememberAboveHeight(window: Dp): Dp {
    val bar = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + ABOVE_BAR
    return if (WindowInsets.isImeVisible) bar else window * ABOVE_SHARE
}

private val DIVIDER_TOUCH = 24.dp

@Composable
private fun Divider(modifier: Modifier, movable: Boolean, share: Float, move: (Float) -> Unit, save: () -> Unit) {
    val touch = remember { MutableInteractionSource() }
    val dragging by touch.collectIsDraggedAsState()
    val hovered by touch.collectIsHoveredAsState()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val label = stringResource(R.string.fold_divider)
    val drag = rememberDraggableState { move(if (rtl) -it else it) }
    val colors = MaterialTheme.colorScheme
    val change = if (!movable) Modifier else Modifier
        .draggable(drag, Orientation.Horizontal, interactionSource = touch, onDragStopped = { save() })
        .hoverable(touch)
        .semantics {
            contentDescription = label
            progressBarRangeInfo = ProgressBarRangeInfo(share, FoldSettings.SHARES)
        }
    Box(modifier.width(DIVIDER_TOUCH).fillMaxHeight().then(change), contentAlignment = Alignment.Center) {
        Box(Modifier.width(1.dp).fillMaxHeight().background(colors.primary.copy(alpha = 0.4f)))
        if (movable) Box(
            Modifier.size(width = if (dragging || hovered) 6.dp else 4.dp, height = 48.dp)
                .background(if (dragging || hovered) colors.primary else colors.outline, CircleShape),
        )
    }
}

/** NOIR in a second window, beside the first one where Android allows it. It has its own chat. */
internal fun openSecondWindow(activity: Activity) {
    activity.startActivity(
        Intent(activity, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_SECOND_WINDOW, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT),
    )
}

/** On a normal phone two windows are too small to be of use, unless the user split the screen already. */
@Composable
private fun offersWindow(activity: Activity?): Boolean =
    activity != null && foldFeature(FoldFeature.WINDOW) &&
        (LocalFoldState.current.foldable || activity.isInMultiWindowMode ||
            activity.resources.configuration.smallestScreenWidthDp.let { it != Configuration.SMALLEST_SCREEN_WIDTH_DP_UNDEFINED && it >= 600 })

/** In the menu of a chat. The second chat has its own way to close it. */
@Composable
internal fun SideMenuItems(dismiss: () -> Unit) {
    val panes = LocalSidePanes.current ?: return
    val activity = LocalActivity.current
    if (panes.coverLeft && panes.cover != null) AgoraDropdownMenuItem(
        text = { Text(stringResource(R.string.fold_cover_back)) },
        leadingIcon = { Icon(Icons.Rounded.CloseFullscreen, null) },
        onClick = { dismiss(); panes.coverLeft = false },
    )
    if (panes.canFollow) AgoraDropdownMenuItem(
        text = { Text(stringResource(R.string.fold_follow_open)) },
        leadingIcon = { Icon(Icons.Rounded.Visibility, null) },
        onClick = { dismiss(); panes.following = true },
    )
    if (panes.offersPhone && !panes.showsPhone) AgoraDropdownMenuItem(
        text = { Text(stringResource(R.string.fold_screen_dock)) },
        leadingIcon = { Icon(Icons.Rounded.Smartphone, null) },
        onClick = { dismiss(); panes.preview = null; panes.wishPhone(true) },
    )
    if (panes.offersSecond) AgoraDropdownMenuItem(
        text = { Text(stringResource(if (panes.second) R.string.fold_second_close else R.string.fold_second_open)) },
        leadingIcon = { Icon(Icons.Rounded.VerticalSplit, null) },
        onClick = { dismiss(); panes.toggleSecond() },
    )
    if (panes.showsSecond && panes.settings.on(FoldFeature.ASK_BOTH)) AgoraDropdownMenuItem(
        text = { Text(stringResource(if (panes.both) R.string.fold_both_stop else R.string.fold_both_start)) },
        leadingIcon = { Icon(Icons.Rounded.CallSplit, null) },
        onClick = { dismiss(); panes.both = !panes.both },
    )
    if (offersWindow(activity)) AgoraDropdownMenuItem(
        text = { Text(stringResource(R.string.fold_window_open)) },
        leadingIcon = { Icon(Icons.Rounded.OpenInNew, null) },
        onClick = { dismiss(); activity?.let(::openSecondWindow) },
    )
}
