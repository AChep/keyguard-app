package com.artemchep.keyguard.ui.scrollbar

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import com.artemchep.keyguard.feature.localization.TextHolder

/**
 * The sections of a lazy list. While its thumb is dragged, the
 * scrollbar shows the section of the item at the thumb's place in
 * the list: the top item at the start, the last item at the end.
 */
@Immutable
class ScrollbarSections private constructor(
    /** The ascending indices of the items that start a section. */
    private val indices: List<Int>,
    private val labels: List<TextHolder>,
) {
    companion object {
        private const val MIN_SECTIONS = 2

        /**
         * Returns the sections of the [items], or `null` if there are
         * fewer than two: one label tells nothing about the position.
         * The index of an item in [items] must be its index in the
         * lazy list.
         *
         * @param label the label of an item that starts a section,
         * `null` for any other item
         */
        fun <T> of(
            items: List<T>,
            label: (T) -> TextHolder?,
        ): ScrollbarSections? {
            val indices = mutableListOf<Int>()
            val labels = mutableListOf<TextHolder>()
            items.forEachIndexed { index, item ->
                val text = label(item)
                    ?: return@forEachIndexed
                indices += index
                labels += text
            }
            if (indices.size < MIN_SECTIONS) {
                return null
            }
            return ScrollbarSections(
                indices = indices,
                labels = labels,
            )
        }
    }

    /**
     * Returns the label of the last section that starts at
     * or before the [index], or `null` if there is none.
     */
    fun labelAt(index: Int): TextHolder? {
        val i = indices.binarySearch(index)
        // Not a start: the section before the insertion point.
        val section = if (i >= 0) i else -i - 2
        return labels.getOrNull(section)
    }

    // A list emits new items far more often than new sections:
    // equal sections let the scrollbar skip the recomposition.
    override fun equals(other: Any?): Boolean =
        other is ScrollbarSections &&
                indices == other.indices &&
                labels == other.labels

    override fun hashCode(): Int = 31 * indices.hashCode() + labels.hashCode()
}

/**
 * Remembers the [ScrollbarSections.of] the [items]. The items must
 * be the whole lazy list, so the indices of the two are the same.
 */
@Composable
fun <T> rememberScrollbarSections(
    items: List<T>?,
    label: (T) -> TextHolder?,
): ScrollbarSections? = remember(items) {
    items?.let { ScrollbarSections.of(it, label) }
}
