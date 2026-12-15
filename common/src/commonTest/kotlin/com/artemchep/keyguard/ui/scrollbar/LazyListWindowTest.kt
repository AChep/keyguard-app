package com.artemchep.keyguard.ui.scrollbar

import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LazyListWindowTest {
    companion object {
        private const val TOLERANCE = 0.0001f

        /** The height of the list between its content paddings. */
        private const val HEIGHT = 1000

        private const val ROW = 100
    }

    private class Item(
        override val index: Int,
        override val offset: Int,
        override val size: Int,
    ) : LazyListItemInfo {
        override val key: Any get() = index
    }

    /** As a lazy list lays out: the offsets start at the end of the [before] padding. */
    private class Layout(
        override val visibleItemsInfo: List<LazyListItemInfo>,
        override val totalItemsCount: Int,
        before: Int = 0,
        after: Int = 0,
    ) : LazyListLayoutInfo {
        override val beforeContentPadding: Int = before
        override val afterContentPadding: Int = after
        override val viewportStartOffset: Int = -before
        override val viewportEndOffset: Int = HEIGHT + after
    }

    /** Rows of the [size], one after the other, from the [offset]. */
    private fun rows(
        indices: IntRange,
        offset: Int,
        size: Int = ROW,
    ) = indices.map { index ->
        Item(
            index = index,
            offset = offset + (index - indices.first) * size,
            size = size,
        )
    }

    private fun assertWindow(
        start: Float,
        size: Float,
        window: LazyListWindow?,
    ) {
        assertNotNull(window)
        assertEquals(start, window.start, TOLERANCE, "start")
        assertEquals(size, window.size, TOLERANCE, "size")
    }

    @Test
    fun topOfTheListStartsAtZero() {
        val layout = Layout(
            visibleItemsInfo = rows(0..9, offset = 0),
            totalItemsCount = 50,
        )
        assertWindow(start = 0f, size = 10f, window = layout.window(0))
    }

    @Test
    fun partlyVisibleItemsCountByTheirVisiblePart() {
        // A quarter of the first item is hidden, a quarter
        // of the last one is visible.
        val layout = Layout(
            visibleItemsInfo = rows(5..15, offset = -25),
            totalItemsCount = 50,
        )
        assertWindow(start = 5.25f, size = 10f, window = layout.window(5))
    }

    @Test
    fun itemsInsideTheContentPaddingsDoNotCount() {
        // Two rows behind the top bar, three behind
        // the bottom bar and the floating action button.
        val layout = Layout(
            visibleItemsInfo = rows(3..17, offset = -200),
            totalItemsCount = 50,
            before = 200,
            after = 300,
        )
        assertWindow(start = 5f, size = 10f, window = layout.window(5))
    }

    @Test
    fun topOfTheListWithPaddingsStartsAtZero() {
        val layout = Layout(
            visibleItemsInfo = rows(0..12, offset = 0),
            totalItemsCount = 50,
            before = 200,
            after = 300,
        )
        assertWindow(start = 0f, size = 10f, window = layout.window(0))
    }

    @Test
    fun endOfTheListEndsAtTheCount() {
        // The last item ends at the end of the content,
        // and the first one is partly hidden.
        val size = 150
        val layout = Layout(
            visibleItemsInfo = rows(12..19, offset = -200, size = size),
            totalItemsCount = 20,
            before = 200,
            after = 300,
        )
        val window = assertNotNull(layout.window(13))
        assertEquals(13f + 1f / 3f, window.start, TOLERANCE)
        assertEquals(20f, window.start + window.size, TOLERANCE)
    }

    @Test
    fun pinnedStickyHeaderDoesNotCount() {
        // A lazy list puts the pinned header first.
        val header = Item(index = 2, offset = 0, size = 40)
        val layout = Layout(
            visibleItemsInfo = listOf(header) + rows(7..17, offset = -40),
            totalItemsCount = 50,
        )
        assertWindow(start = 7.4f, size = 10f, window = layout.window(7))
    }

    @Test
    fun emptyItemAtTheEndCounts() {
        // Nineteen rows and an empty item, scrolled to the end.
        val size = 120
        val layout = Layout(
            visibleItemsInfo = rows(10..18, offset = -80, size = size) +
                    Item(index = 19, offset = HEIGHT, size = 0),
            totalItemsCount = 20,
            after = 300,
        )
        val window = assertNotNull(layout.window(10))
        assertEquals(10f + 2f / 3f, window.start, TOLERANCE)
        assertEquals(20f, window.start + window.size, TOLERANCE)
    }

    @Test
    fun emptyListHasNoWindow() {
        val layout = Layout(
            visibleItemsInfo = emptyList(),
            totalItemsCount = 0,
        )
        assertNull(layout.window(0))
    }

    @Test
    fun listNotLaidOutYetHasNoWindow() {
        val layout = Layout(
            visibleItemsInfo = rows(0..9, offset = 0),
            totalItemsCount = 50,
        )
        assertNull(layout.window(20))
    }

    @Test
    fun anchorAtTheTopIsTheFirstItem() {
        val window = LazyListWindow(start = 0f, size = 10f)
        assertEquals(0, window.anchorIndex(50))
    }

    @Test
    fun anchorAtTheEndIsTheLastItem() {
        assertEquals(49, LazyListWindow(start = 40f, size = 10f).anchorIndex(50))
        // As the window of a list with rows of different heights.
        val start = 13f + 1f / 3f
        assertEquals(19, LazyListWindow(start = start, size = 20f - start).anchorIndex(20))
    }

    @Test
    fun anchorInTheMiddleIsOnScreen() {
        // Halfway through the list: halfway down the screen.
        val window = LazyListWindow(start = 20f, size = 10f)
        val anchor = window.anchorIndex(50)
        assertEquals(25, anchor)
        assertTrue(anchor.toFloat() in window.start..(window.start + window.size))
    }

    @Test
    fun anchorOfAListThatDoesNotScrollIsTheFirstItem() {
        assertEquals(0, LazyListWindow(start = 0f, size = 5f).anchorIndex(5))
        assertEquals(0, LazyListWindow(start = 0f, size = 8f).anchorIndex(5))
    }

    @Test
    fun anchorIsNeverPastTheLastItem() {
        // An overscroll moves the window past the end.
        assertEquals(49, LazyListWindow(start = 45f, size = 10f).anchorIndex(50))
        for (i in 0..160) {
            val window = LazyListWindow(start = i / 4f, size = 10f)
            assertTrue(window.anchorIndex(50) in 0..49, "start = ${window.start}")
        }
    }
}
