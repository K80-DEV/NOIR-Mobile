package com.newoether.agora.ui.fold

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import com.newoether.agora.data.FoldFeature
import com.newoether.agora.data.FoldSettings
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * How the phone is held. The hinge is given as it lies in the window right now: on a flip it runs across, and
 * from top to bottom once the phone is turned. On a fold it is the other way round.
 */
@Immutable
internal data class FoldState(
    /** Whether this phone has a hinge at all, also while NOIR is on the outer screen. */
    val foldable: Boolean = false,
    /** False until Android said how the window lies on the screen. */
    val known: Boolean = false,
    val hinge: Hinge? = null,
    /** Closed as far as the user wants it before the layout follows the hinge. */
    val bent: Boolean = false,
)

/** In pixels of the window. [separating] is true for two screens beside each other. */
@Immutable
internal data class Hinge(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val vertical: Boolean,
    val separating: Boolean = false,
)

internal val LocalFoldState = compositionLocalOf { FoldState() }
internal val LocalFoldSettings = compositionLocalOf { FoldSettings() }

/** True inside of a part of the window. The hinge is outside of it then. */
internal val LocalInPane = compositionLocalOf { false }

/** True where something lies above the chat, so that the status bar is not over it. */
internal val LocalStartsLower = compositionLocalOf { false }

@Composable
internal fun statusBarOverChat(): Dp =
    if (LocalStartsLower.current) 0.dp else WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

@Composable
internal fun foldFeature(feature: FoldFeature): Boolean = LocalFoldSettings.current.on(feature)

/** Below this angle the phone is shut, or nobody can look into it. */
internal const val SHUT_DEGREES = 25f
private const val FLAT_DEGREES = 180f
/** Without it, a hand that shakes at the border would switch the layout back and forth. */
private const val STEADY_DEGREES = 6f

/** [bend] is the percentage from flat to shut. */
internal fun isBent(degrees: Float, bend: Int, before: Boolean): Boolean {
    val border = FLAT_DEGREES * (1f - bend / 100f)
    return degrees > SHUT_DEGREES && degrees <= border + if (before) STEADY_DEGREES else 0f
}

/**
 * A short nod of the hinge: from flat a little closed and flat again. Slower or deeper is how one folds a phone,
 * so that does not count.
 */
internal class NudgeDetector {
    private var flatAt = Long.MIN_VALUE
    private var lowest = FLAT_DEGREES

    fun nodded(degrees: Float, millis: Long): Boolean {
        if (degrees < NEARLY_FLAT) {
            lowest = minOf(lowest, degrees)
            return false
        }
        val nodded = flatAt != Long.MIN_VALUE && lowest in NOD_DEGREES && millis - flatAt <= NOD_MILLIS
        flatAt = millis
        lowest = FLAT_DEGREES
        return nodded
    }

    private companion object {
        const val NEARLY_FLAT = 168f
        val NOD_DEGREES = 95f..155f
        const val NOD_MILLIS = 1500L
    }
}

/** Standing on a table: the upper part ends at [top], the lower one begins at [bottom]. */
internal data class DeskFold(val top: Dp, val bottom: Dp)

private val LOWEST_PART = 200.dp

/** Null if one of the parts is too low to use. */
internal fun deskFold(top: Dp, bottom: Dp, height: Dp): DeskFold? =
    DeskFold(top, bottom).takeIf { top >= LOWEST_PART && height - bottom >= LOWEST_PART }

@Composable
internal fun rememberDeskFold(): DeskFold? {
    val state = LocalFoldState.current
    val hinge = state.hinge?.takeIf { state.bent && !it.vertical && foldFeature(FoldFeature.DESK) } ?: return null
    // The hinge is counted from the top of the window.
    if (LocalStartsLower.current) return null
    val height = LocalWindowInfo.current.containerSize.height
    return with(LocalDensity.current) { deskFold(hinge.top.toDp(), hinge.bottom.toDp(), height.toDp()) }
}

internal enum class CoverKind { SMALL, TALL }

private val SMALL_COVER = 560.dp
private val TALL_COVER = 600.dp

/**
 * The screen on the outside of a closed phone. That of a flip is small in both directions, that of a fold looks
 * like a normal phone. Turning the phone changes nothing about that. The inner screen always reports a hinge.
 */
internal fun coverKind(state: FoldState, width: Dp, height: Dp, split: Boolean): CoverKind? = when {
    !state.foldable || !state.known || state.hinge != null || split || width <= 0.dp || height <= 0.dp -> null
    width < SMALL_COVER && height < SMALL_COVER -> CoverKind.SMALL
    minOf(width, height) < TALL_COVER -> CoverKind.TALL
    else -> null
}

private fun isFoldable(context: Context): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_SENSOR_HINGE_ANGLE)

/** Null first, and for good on phones that do not tell their angle. */
private fun hingeDegrees(context: Context): Flow<Float?> = callbackFlow {
    trySend(null)
    val sensors = context.getSystemService(SensorManager::class.java)
    val sensor = if (isFoldable(context)) sensors?.getDefaultSensor(Sensor.TYPE_HINGE_ANGLE) else null
    val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) { event.values.firstOrNull()?.let { trySend(it) } }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }
    if (sensor != null) sensors?.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
    awaitClose { sensors?.unregisterListener(listener) }
}.distinctUntilChanged()

private fun FoldingFeature.hinge() = Hinge(
    bounds.left, bounds.top, bounds.right, bounds.bottom,
    vertical = orientation == FoldingFeature.Orientation.VERTICAL, separating = isSeparating,
)

/** [onShut] is called at once when the phone is closed, even if NOIR leaves the screen with it. */
@Composable
internal fun rememberFoldState(bend: Int, onNudge: () -> Unit = {}, onShut: () -> Unit): FoldState {
    val activity: Activity = LocalActivity.current ?: return FoldState()
    val currentBend by rememberUpdatedState(bend)
    val shut by rememberUpdatedState(onShut)
    val nudge by rememberUpdatedState(onNudge)
    var state by remember(activity) { mutableStateOf(FoldState(foldable = isFoldable(activity))) }
    LaunchedEffect(activity, bend) {
        var before: Float? = null
        val nudges = NudgeDetector()
        combine(WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity), hingeDegrees(activity)) { layout, degrees ->
            layout.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull() to degrees
        }.collect { (feature, degrees) ->
            val last = before
            if (degrees != null && last != null && degrees < SHUT_DEGREES && last >= SHUT_DEGREES) shut()
            if (degrees != null && degrees != last && nudges.nodded(degrees, SystemClock.elapsedRealtime())) nudge()
            if (degrees != null) before = degrees
            state = FoldState(
                foldable = state.foldable || feature != null,
                known = true,
                hinge = feature?.hinge(),
                bent = feature != null &&
                    (degrees?.let { isBent(it, currentBend, state.bent) } ?: (feature.state == FoldingFeature.State.HALF_OPENED)),
            )
        }
    }
    return state
}
