package com.newoether.agora.ui.fold

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.newoether.agora.AgoraApplication
import com.newoether.agora.R
import com.newoether.agora.phone.FullScreenMode
import com.newoether.agora.phone.PhoneBackgroundTouches
import com.newoether.agora.phone.PhoneUseRuntime
import com.newoether.agora.phone.PhoneVirtualScreen
import com.newoether.agora.phone.fitInside
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Tells [panes] whether the AI works on its background screen. Null until there is one to show. */
@Composable
internal fun rememberPhoneScreen(panes: SidePanes, inFront: Boolean): Pair<PhoneUseRuntime, PhoneVirtualScreen>? {
    val context = LocalContext.current.applicationContext
    val runtime by produceState<PhoneUseRuntime?>(null) { value = (context as? AgoraApplication)?.awaitContainer()?.phoneUse }
    val phone = runtime ?: return null
    val screen by phone.background.collectAsState()
    val closed by phone.previewClosed.collectAsState()
    val running = screen != null && !closed
    val wish by phone.dockWish.collectAsState()
    SideEffect {
        panes.phoneRuns = running && inFront
        panes.phoneWish = wish
        panes.wishPhone = { phone.dockWish.value = it }
    }
    // A file is in the way of what was just asked for.
    LaunchedEffect(wish) { if (wish == true) panes.preview = null }
    return screen?.let { phone to it }
}

/** The screen that the AI works on, beside the chat and in place of the floating window. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun PhonePane(runtime: PhoneUseRuntime, screen: PhoneVirtualScreen, float: () -> Unit) {
    val action by runtime.actionName.collectAsState()
    val config by runtime.settings.phoneUse.collectAsState()
    val mode = FullScreenMode.fromId(config.backgroundFullscreenMode)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val view = LocalView.current
    // Behind another app the floating window is needed again.
    val visible = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.STARTED)
    if (visible) DisposableEffect(runtime) {
        runtime.docked.update { it + 1 }
        onDispose { runtime.docked.update { it - 1 } }
    }
    val touches = remember(runtime, screen) { PhoneBackgroundTouches(screen.width, screen.height, runtime::touchBackground) }
    DisposableEffect(touches, mode) { onDispose { touches.cancel(SystemClock.uptimeMillis()) } }
    // Where the screen is in this window, for the way to the full screen and back.
    val place = remember { IntArray(2) }

    val operating = mode == FullScreenMode.OPERATE
    val status: @Composable (Modifier) -> Unit = { modifier ->
        Text(
            action ?: stringResource(R.string.phone_thinking),
            modifier.padding(horizontal = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
    val touch: @Composable () -> Unit = {
        IconButton(onClick = {
            val next = if (operating) FullScreenMode.PREVIEW else FullScreenMode.OPERATE
            scope.launch { runtime.settings.phoneUseStore.setBackgroundFullscreenMode(next.id) }
        }) {
            Icon(
                if (operating) Icons.Rounded.TouchApp else Icons.Rounded.Visibility, stringResource(mode.label),
                tint = if (operating) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    val window: @Composable () -> Unit = {
        IconButton(onClick = float) { Icon(Icons.Rounded.PictureInPictureAlt, stringResource(R.string.fold_screen_float)) }
    }
    val full: @Composable () -> Unit = {
        IconButton(onClick = {
            val at = IntArray(2).also(view::getLocationOnScreen)
            val shown = fitInside(Size(touches.viewport.width.toFloat(), touches.viewport.height.toFloat()), screen.width, screen.height)
            runtime.openFullscreen(context, android.graphics.Rect(
                shown.left.roundToInt(), shown.top.roundToInt(), shown.right.roundToInt(), shown.bottom.roundToInt(),
            ).apply { offset(at[0] + place[0], at[1] + place[1]) })
        }) { Icon(Icons.Rounded.Fullscreen, stringResource(R.string.phone_background_fullscreen)) }
    }
    val stop: @Composable () -> Unit = {
        IconButton(onClick = runtime::stopByUser) {
            Icon(Icons.Rounded.Stop, stringResource(R.string.phone_stop), tint = MaterialTheme.colorScheme.error)
        }
    }
    val image: @Composable (Modifier) -> Unit = { modifier ->
        ScreenImage(
            screen,
            modifier.onSizeChanged { touches.viewport = it }
                .onGloballyPositioned { at -> at.positionInRoot().let { place[0] = it.x.roundToInt(); place[1] = it.y.roundToInt() } }
                .pointerInteropFilter { event ->
                    if (operating) touches.handle(event)
                    true
                },
        )
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().displayCutoutPadding()) {
            if (maxHeight in LOW_BAR..<LOW) {
                // An upright screen is narrow, so there is room beside it.
                val wide = maxWidth >= LOW_WIDE
                Row(Modifier.fillMaxSize().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    image(Modifier.weight(1f).fillMaxHeight())
                    Column(Modifier.width(if (wide) 144.dp else 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        if (wide) {
                            status(Modifier.fillMaxWidth().padding(bottom = 8.dp))
                            Row { touch(); window() }
                            Row { full(); stop() }
                        } else { touch(); window(); full(); stop() }
                    }
                }
            } else Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    status(Modifier.weight(1f)); touch(); window(); full(); stop()
                }
                if (this@BoxWithConstraints.maxHeight >= LOW) {
                    image(Modifier.weight(1f).fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp))
                }
            }
        }
    }
}

private val LOW = 480.dp
private val LOW_BAR = 140.dp
private val LOW_WIDE = 320.dp

@Composable
private fun ScreenImage(screen: PhoneVirtualScreen, modifier: Modifier) {
    val frame by screen.frame.collectAsState()
    val image = remember(frame) { frame?.asImageBitmap() }
    val label = stringResource(R.string.phone_background)
    val edge = MaterialTheme.colorScheme.outlineVariant
    Box(modifier.semantics { contentDescription = label }) {
        Canvas(Modifier.fillMaxSize()) {
            val bounds = fitInside(size, screen.width, screen.height)
            val outline = Path().apply { addRoundRect(RoundRect(bounds, CornerRadius(SCREEN_CORNER.toPx()))) }
            clipPath(outline) {
                drawRect(Color.Black, bounds.topLeft, bounds.size)
                if (image != null) drawImage(
                    image, dstOffset = IntOffset(bounds.left.roundToInt(), bounds.top.roundToInt()),
                    dstSize = IntSize(bounds.width.roundToInt(), bounds.height.roundToInt()), filterQuality = FilterQuality.Medium,
                )
            }
            drawPath(outline, edge, style = Stroke(1.dp.toPx()))
        }
    }
}

private val SCREEN_CORNER = 14.dp
