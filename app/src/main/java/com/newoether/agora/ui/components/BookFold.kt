package com.newoether.agora.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.newoether.agora.data.FoldFeature
import com.newoether.agora.ui.fold.LocalFoldState
import com.newoether.agora.ui.fold.LocalInPane
import com.newoether.agora.ui.fold.foldFeature

/**
 * A foldable that is held like a book, or a device with two screens. Nothing should lie across the
 * middle then: the first pane ends at [start], the second begins at [end].
 */
internal data class BookFold(val start: Dp, val end: Dp)

/** Null while the screen is flat, or when it folds the other way. */
@Composable
internal fun rememberBookFold(): BookFold? {
    val state = LocalFoldState.current
    if (LocalInPane.current || !foldFeature(FoldFeature.HINGE)) return null
    val fold = state.hinge?.takeIf { it.vertical && (state.bent || it.separating) } ?: return null
    val width = LocalWindowInfo.current.containerSize.width
    return with(LocalDensity.current) {
        bookFold(fold.left.toDp(), fold.right.toDp(), width.toDp(), LocalLayoutDirection.current == LayoutDirection.Rtl)
    }
}

/** Null if one side would be too narrow for a page, for example in split screen. */
internal fun bookFold(left: Dp, right: Dp, width: Dp, rtl: Boolean): BookFold? {
    val fold = if (rtl) BookFold(width - right, width - left) else BookFold(left, right)
    return fold.takeIf { it.start >= NARROWEST_PAGE && width - it.end >= NARROWEST_PAGE }
}

private val NARROWEST_PAGE = 280.dp
