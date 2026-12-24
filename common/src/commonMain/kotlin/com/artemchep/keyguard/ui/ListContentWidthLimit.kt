package com.artemchep.keyguard.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified

/**
 * Limits the width of the items of a lazy list to [maxContentWidth], from the
 * start edge. The rest of the width goes to the end padding of the content, so
 * the list still scrolls and takes the mouse wheel over its full width.
 */
internal class ListContentWidthLimit(private val maxContentWidth: Dp) {
    // Not a state: the list reads its padding when it measures, which
    // is right after the modifier has set the width for that measure.
    private var listWidth: Dp = Dp.Unspecified

    /** Goes on the list, after the modifiers that change its size. */
    val modifier: Modifier = Modifier.layout { measurable, constraints ->
        listWidth = if (constraints.hasBoundedWidth) {
            constraints.maxWidth.toDp()
        } else {
            Dp.Unspecified
        }
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height) {
            placeable.place(0, 0)
        }
    }

    /** The [padding] of the content, plus the width that the items must not take. */
    fun limit(padding: PaddingValues): PaddingValues {
        if (!maxContentWidth.isSpecified) {
            return padding
        }
        return object : PaddingValues {
            override fun calculateTopPadding(): Dp = padding.calculateTopPadding()

            override fun calculateBottomPadding(): Dp = padding.calculateBottomPadding()

            override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp {
                val left = padding.calculateLeftPadding(layoutDirection)
                return if (layoutDirection == LayoutDirection.Rtl) {
                    left + extraWidth(layoutDirection)
                } else {
                    left
                }
            }

            override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp {
                val right = padding.calculateRightPadding(layoutDirection)
                return if (layoutDirection == LayoutDirection.Ltr) {
                    right + extraWidth(layoutDirection)
                } else {
                    right
                }
            }

            private fun extraWidth(layoutDirection: LayoutDirection): Dp {
                if (!listWidth.isSpecified) {
                    return 0.dp
                }
                val contentWidth = listWidth -
                    padding.calculateLeftPadding(layoutDirection) -
                    padding.calculateRightPadding(layoutDirection)
                return (contentWidth - maxContentWidth).coerceAtLeast(0.dp)
            }
        }
    }
}
