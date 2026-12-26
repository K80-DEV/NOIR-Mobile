@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.newoether.agora.ui.chat

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.snapTo
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DrawerDefaults
import androidx.compose.material3.DrawerValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.newoether.agora.data.ChatListStore
import com.newoether.agora.data.FoldFeature
import com.newoether.agora.ui.components.rememberBookFold
import com.newoether.agora.ui.fold.foldFeature
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import com.newoether.agora.ui.motion.AgoraMotionPolicy
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** From here on the list and the chat fit beside each other: tablets, and phones that are unfolded. */
internal val WIDE_CHAT_MIN_WIDTH = 700.dp
/** Below this height, on a phone held sideways, the list does not open by itself. */
internal val WIDE_CHAT_MIN_HEIGHT = 480.dp
private const val WIDEST_LIST = 0.4f
/** Closes the list beside the chat. Null while it lies over the chat, where a tap next to it is enough. */
internal val LocalCloseChatList = compositionLocalOf<(() -> Unit)?> { null }
internal const val DRAWER_TWEEN_DURATION_MILLIS = 300

internal fun usesSideBySideDrawer(screenWidth: Dp): Boolean = screenWidth >= WIDE_CHAT_MIN_WIDTH

/** Beside the chat, the list takes at most two fifths of the width, so that the chat keeps enough of it. */
internal fun drawerWidthFor(screenWidth: Dp, preferredWidth: Dp): Dp =
    minOf(if (usesSideBySideDrawer(screenWidth)) screenWidth * WIDEST_LIST else screenWidth, preferredWidth)

internal fun resolveDrawerSettleTarget(
    velocity: Float,
    revealedPosition: Float,
    drawerWidth: Float,
): DrawerValue = when {
    velocity > 0f -> DrawerValue.Open
    velocity < 0f -> DrawerValue.Closed
    revealedPosition >= drawerWidth / 2f -> DrawerValue.Open
    else -> DrawerValue.Closed
}

@Stable
internal class ChatDrawerState internal constructor(
    private val anchoredState: AnchoredDraggableState<DrawerValue>,
) {
    private var drawerWidthPx by mutableFloatStateOf(0f)
    private var drawerEnabled by mutableStateOf(true)

    var sideBySide by mutableStateOf(false)
        private set

    /** Told when the user opens or closes the list beside the chat. */
    var onWideToggle: (Boolean) -> Unit = {}

    val offsetPx: Float
        get() = anchoredState.offset.takeUnless(Float::isNaN)
            ?: if (anchoredState.currentValue == DrawerValue.Open) 0f else -drawerWidthPx

    val progress: Float
        get() = if (drawerWidthPx > 0f) {
            ((offsetPx + drawerWidthPx) / drawerWidthPx).coerceIn(0f, 1f)
        } else {
            0f
        }

    val isVisible: Boolean
        get() = progress > 0f

    val shouldHandleBack: Boolean
        get() = !sideBySide && isVisible

    val isAnimationRunning: Boolean
        get() = anchoredState.isAnimationRunning

    fun updateLayout(drawerWidthPx: Float, sideBySide: Boolean, drawerEnabled: Boolean) {
        if (drawerWidthPx <= 0f) return
        this.drawerWidthPx = drawerWidthPx
        this.sideBySide = sideBySide
        this.drawerEnabled = drawerEnabled
        anchoredState.updateAnchors(
            DraggableAnchors {
                DrawerValue.Closed at -drawerWidthPx
                DrawerValue.Open at 0f
            },
            anchoredState.targetValue,
        )
    }

    fun dispatchRawDelta(delta: Float) {
        if (drawerEnabled && !sideBySide) anchoredState.dispatchRawDelta(delta)
    }

    /**
     * Claim the drawer at user-input priority so a touch during a settle animation stops it.
     *
     * The running animation writes the offset from its own coroutine, so raw drag deltas alone are
     * overwritten every frame and the drawer cannot be caught mid-flight. Claiming the drag cancels
     * that animation and leaves the offset exactly where the finger arrived; the drag then steers
     * from there and the usual release settles it.
     */
    suspend fun takeOverAnimation() {
        if (!drawerEnabled || sideBySide) return
        anchoredState.anchoredDrag(MutatePriority.UserInput) { }
    }

    suspend fun settle(velocity: Float, motionPolicy: AgoraMotionPolicy) {
        if (!drawerEnabled || sideBySide || drawerWidthPx <= 0f) return
        animateTo(
            resolveDrawerSettleTarget(
                velocity = velocity,
                revealedPosition = offsetPx + drawerWidthPx,
                drawerWidth = drawerWidthPx,
            ),
            motionPolicy,
        )
    }

    suspend fun toggle(motionPolicy: AgoraMotionPolicy) {
        if (!drawerEnabled) return
        val target = if (anchoredState.targetValue == DrawerValue.Open) {
            DrawerValue.Closed
        } else {
            DrawerValue.Open
        }
        if (sideBySide) onWideToggle(target == DrawerValue.Open)
        animateTo(target, motionPolicy)
    }

    suspend fun closeFromContent(motionPolicy: AgoraMotionPolicy) {
        if (!sideBySide) animateTo(DrawerValue.Closed, motionPolicy)
    }

    suspend fun closeFromBack(motionPolicy: AgoraMotionPolicy) {
        if (shouldHandleBack) animateTo(DrawerValue.Closed, motionPolicy)
    }

    suspend fun forceClosed(motionPolicy: AgoraMotionPolicy) {
        animateTo(DrawerValue.Closed, motionPolicy)
    }
    suspend fun openImmediately() {
        if (drawerEnabled) anchoredState.snapTo(DrawerValue.Open)
    }

    suspend fun closeImmediately() = anchoredState.snapTo(DrawerValue.Closed)

    private suspend fun animateTo(target: DrawerValue, motionPolicy: AgoraMotionPolicy) {
        if (target == DrawerValue.Open && !drawerEnabled) return
        if (motionPolicy.allowSpatialTransitions) {
            anchoredState.animateTo(
                target,
                tween(
                    durationMillis = DRAWER_TWEEN_DURATION_MILLIS,
                    easing = LinearOutSlowInEasing,
                ),
            )
        } else {
            anchoredState.snapTo(target)
        }
    }
}

@Composable
internal fun rememberChatDrawerState(): ChatDrawerState = remember {
    ChatDrawerState(AnchoredDraggableState(DrawerValue.Closed))
}

/** What the user chose for the list on a wide screen. [open] is null until it was read. */
internal class WideChatList(val open: Boolean?, val save: (Boolean) -> Unit)

@Composable
internal fun rememberWideChatList(store: ChatListStore): WideChatList {
    val open by store.open.collectAsState(null)
    val scope = rememberCoroutineScope()
    return WideChatList(open) { scope.launch { store.save(it) } }
}

@Composable
internal fun ChatDrawerHost(
    state: ChatDrawerState,
    preferredWidth: Dp,
    wideList: WideChatList,
    drawerEnabled: Boolean,
    motionPolicy: AgoraMotionPolicy,
    onDrawerProgress: (Float) -> Unit,
    drawerContent: @Composable (drawerWidth: Dp, closeFromContent: suspend () -> Unit) -> Unit,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val scrimInteractionSource = remember { MutableInteractionSource() }
    val window = LocalWindowInfo.current.containerSize
    val screenWidth = with(density) { window.width.toDp() }
    val roomy = with(density) { window.height.toDp() } >= WIDE_CHAT_MIN_HEIGHT
    val sideBySide = usesSideBySideDrawer(screenWidth) && foldFeature(FoldFeature.LIST)
    val fold = rememberBookFold().takeIf { sideBySide }
    val otherSide = panelOnOtherSide()
    val drawerWidth = fold?.let { if (otherSide) screenWidth - it.end else it.start } ?: drawerWidthFor(screenWidth, preferredWidth)
    /** What the panel and the fold take from the chat. */
    val taken = fold?.let { if (otherSide) screenWidth - it.start else it.end } ?: drawerWidth
    val drawerWidthPx = with(density) { drawerWidth.toPx() }

    SideEffect {
        state.updateLayout(
            drawerWidthPx = drawerWidthPx,
            sideBySide = sideBySide,
            drawerEnabled = drawerEnabled,
        )
        state.onWideToggle = wideList.save
    }
    // Unfolding shows the list beside the chat. Folding puts it away, or it would cover the chat.
    var wasWide by remember { mutableStateOf(false) }
    LaunchedEffect(sideBySide, roomy, drawerEnabled, wideList.open == null) {
        if (wideList.open == null || !drawerEnabled) return@LaunchedEffect
        if (sideBySide && roomy && wideList.open) state.openImmediately()
        else if (wasWide && !sideBySide) state.closeImmediately()
        wasWide = sideBySide
    }
    LaunchedEffect(drawerEnabled, motionPolicy.allowSpatialTransitions) {
        if (!drawerEnabled) state.forceClosed(motionPolicy)
    }

    val progress = state.progress
    LaunchedEffect(progress) { onDrawerProgress(progress) }
    val dragState = rememberDraggableState(state::dispatchRawDelta)
    val dragModifier = if (drawerEnabled && !sideBySide) {
        Modifier.draggable(
            state = dragState,
            orientation = Orientation.Horizontal,
            enabled = true,
            // One pulls it out from the side where it is.
            reverseDirection = otherSide != (LocalLayoutDirection.current == LayoutDirection.Rtl),
            startDragImmediately = state.isAnimationRunning,
            onDragStarted = { state.takeOverAnimation() },
            onDragStopped = { velocity -> state.settle(velocity, motionPolicy) },
        )
    } else {
        Modifier
    }

    Box(modifier = Modifier.fillMaxSize().then(dragModifier)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (sideBySide) {
                        if (otherSide) Modifier.padding(end = taken * progress) else Modifier.padding(start = taken * progress)
                    } else {
                        Modifier
                    }
                ),
        ) {
            content()
        }

        if (!sideBySide && progress > 0f) {
            val scrimColor = DrawerDefaults.scrimColor
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .zIndex(1f)
                    .background(scrimColor.copy(alpha = scrimColor.alpha * progress))
                    .clickable(
                        interactionSource = scrimInteractionSource,
                        indication = null,
                        onClick = {
                            scope.launch { state.closeFromContent(motionPolicy) }
                        },
                    ),
            )
        }

        Box(
            modifier = Modifier
                .align(if (otherSide) Alignment.TopEnd else Alignment.TopStart)
                .fillMaxHeight()
                .width(drawerWidth)
                .offset { IntOffset(state.offsetPx.roundToInt() * if (otherSide) -1 else 1, 0) }
                .zIndex(2f),
        ) {
            CompositionLocalProvider(
                LocalCloseChatList provides if (sideBySide) ({ scope.launch { state.toggle(motionPolicy) }; Unit }) else null,
            ) { drawerContent(drawerWidth) { state.closeFromContent(motionPolicy) } }
        }
    }
}
