package com.newoether.agora.ui.components

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker

/**
 * A foldable that is held like a book, or a device with two screens. Nothing should lie across the
 * middle then: the first pane ends at [start], the second begins at [end].
 */
internal data class BookFold(val start: Dp, val end: Dp)

/** Null while the screen is flat, or when it folds the other way. */
@Composable
internal fun rememberBookFold(): BookFold? {
    val activity = LocalActivity.current ?: return null
    val feature by produceState<FoldingFeature?>(null, activity) {
        WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity).collect { layout ->
            value = layout.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull()
        }
    }
    val fold = feature?.takeIf(::splitsTheWidth) ?: return null
    val width = LocalWindowInfo.current.containerSize.width
    return with(LocalDensity.current) {
        bookFold(fold.bounds.left.toDp(), fold.bounds.right.toDp(), width.toDp(), LocalLayoutDirection.current == LayoutDirection.Rtl)
    }
}

private fun splitsTheWidth(fold: FoldingFeature): Boolean =
    fold.orientation == FoldingFeature.Orientation.VERTICAL &&
        (fold.state == FoldingFeature.State.HALF_OPENED || fold.isSeparating)

/** Null if one side would be too narrow for a page, for example in split screen. */
internal fun bookFold(left: Dp, right: Dp, width: Dp, rtl: Boolean): BookFold? {
    val fold = if (rtl) BookFold(width - right, width - left) else BookFold(left, right)
    return fold.takeIf { it.start >= NARROWEST_PAGE && width - it.end >= NARROWEST_PAGE }
}

private val NARROWEST_PAGE = 280.dp
