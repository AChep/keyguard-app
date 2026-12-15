package com.artemchep.keyguard.ui.scrollbar

import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import kotlin.math.floor

/**
 * The part of a lazy list between its content paddings,
 * in items. A partly visible item counts by its visible part.
 *
 * At the top of the list the [start] is 0. At its end the
 * [start] plus the [size] is the count of items.
 */
internal data class LazyListWindow(
    /** The index of the item at the start, plus the part of it that is hidden. */
    val start: Float,
    /** The items in the window. */
    val size: Float,
)

/**
 * Returns the [LazyListWindow] of the list, or `null` if
 * the list is empty or not laid out yet.
 *
 * The items before the [firstVisibleItemIndex] do not count: they
 * are inside the start padding, or are pinned sticky headers.
 */
internal fun LazyListLayoutInfo.window(
    firstVisibleItemIndex: Int,
): LazyListWindow? {
    val windowStart = viewportStartOffset + beforeContentPadding
    val windowEnd = viewportEndOffset - afterContentPadding
    val firstItem = visibleItemsInfo
        .firstOrNull { it.index == firstVisibleItemIndex }
    if (totalItemsCount == 0 || windowEnd <= windowStart || firstItem == null) {
        return null
    }

    val hidden = if (firstItem.size == 0) {
        0f
    } else {
        val fraction = (windowStart - firstItem.offset).toFloat() / firstItem.size.toFloat()
        fraction.coerceIn(0f, 1f)
    }
    var size = 0f
    visibleItemsInfo.forEach { item ->
        if (item.index >= firstVisibleItemIndex) {
            size += item.visibleFraction(windowStart, windowEnd)
        }
    }
    return LazyListWindow(
        start = firstVisibleItemIndex + hidden,
        size = size,
    )
}

/**
 * Returns the index of the item at the thumb's place in the list:
 * the top item at the start of the list, the last item at its end.
 */
internal fun LazyListWindow.anchorIndex(totalItemsCount: Int): Int {
    val scrollable = totalItemsCount - size
    val progress = if (scrollable > 0f) {
        (start / scrollable).coerceIn(0f, 1f)
    } else {
        0f
    }
    return floor(progress * totalItemsCount).toInt()
        .coerceIn(0, (totalItemsCount - 1).coerceAtLeast(0))
}

private fun LazyListItemInfo.visibleFraction(
    windowStart: Int,
    windowEnd: Int,
): Float {
    // An empty item at the very end still counts, so at
    // the end of the list the window ends at the count.
    if (size == 0) {
        return if (offset in windowStart..windowEnd) 1f else 0f
    }
    val visible = minOf(offset + size, windowEnd) - maxOf(offset, windowStart)
    return (visible.toFloat() / size.toFloat()).coerceAtLeast(0f)
}
