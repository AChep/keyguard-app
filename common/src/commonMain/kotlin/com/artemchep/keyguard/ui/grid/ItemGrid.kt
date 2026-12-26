package com.artemchep.keyguard.ui.grid

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import com.artemchep.keyguard.feature.home.vault.component.defaultFlatItemPaddingValues
import kotlin.math.roundToInt

/**
 * From four columns on, the grid adds a column only while its cells stay about
 * this much wider than the narrowest ones. So on a wide window the cells grow
 * first.
 */
private const val ROOMY_CELL_RATIO = 1.2f

/**
 * Equal cells next to each other, such as [GridCard]s. Each direct child of the
 * [content] is a cell. A row is as high as its tallest cell, and a short last row
 * keeps the width of the cells.
 *
 * It goes between rows and `Section`s, in a column or in an `item { }` of a lazy
 * list, and lines up with them. It composes all of its cells, so it is not for a
 * list that can grow.
 *
 * ```
 * Section(text = "Tools")
 * ItemGrid {
 *     GridCard(onClick = onEncrypt) { ... }
 *     GridCard(onClick = onDecrypt) { ... }
 * }
 * ```
 *
 * A card inside of another cell, such as a drop target, gets the height of the row
 * only if that cell passes its min constraints on, see `propagateMinConstraints`.
 * The grid asks the cells for their intrinsic height, so a `BoxWithConstraints`
 * or a lazy list inside of a cell crashes.
 *
 * @param padding the space around the cells, by default that of a row. Inside of
 * a card pass `PaddingValues()`.
 * @param minCellWidth the narrowest cell, it sets the number of columns. It grows
 * with the font size of the user.
 * @param maxColumns the most columns on a wide window, for a grid with a fixed
 * number of cells.
 * @param spacing the space between the cells.
 */
@Composable
fun ItemGrid(
    modifier: Modifier = Modifier,
    padding: PaddingValues = defaultFlatItemPaddingValues(),
    minCellWidth: Dp = GridCardMinCellWidth,
    maxColumns: Int = Int.MAX_VALUE,
    spacing: Dp = GridCardSpacing,
    content: @Composable () -> Unit,
) = Layout(
    content = content,
    modifier = modifier,
) { measurables, constraints ->
    if (measurables.isEmpty()) {
        return@Layout layout(constraints.minWidth, constraints.minHeight) {}
    }

    val start = padding.calculateStartPadding(layoutDirection).roundToPx()
    val end = padding.calculateEndPadding(layoutDirection).roundToPx()
    val top = padding.calculateTopPadding().roundToPx()
    val bottom = padding.calculateBottomPadding().roundToPx()
    val gap = spacing.roundToPx()

    val width = if (constraints.hasBoundedWidth) {
        (constraints.maxWidth - start - end).coerceAtLeast(0)
    } else {
        measurables.maxOf { it.maxIntrinsicWidth(Constraints.Infinity) }
    }
    val columns = gridColumnCount(width, gap, minCellWidth).coerceAtMost(maxColumns)
    // Where each column starts. The pixels that do not divide by the
    // number of columns go to some of the cells, so the last one ends
    // where the rows of a list do.
    val offsets = IntArray(columns + 1) { it * (width + gap) / columns }

    val rows = measurables.chunked(columns) { row ->
        val widths = row.indices.map { (offsets[it + 1] - offsets[it] - gap).coerceAtLeast(0) }
        val height = row.indices.maxOf { row[it].minIntrinsicHeight(widths[it]) }
        row.mapIndexed { index, cell ->
            cell.measure(
                Constraints(
                    minWidth = widths[index],
                    maxWidth = widths[index],
                    minHeight = height,
                ),
            )
        }
    }
    val heights = rows.map { row -> row.maxOf { it.height } }

    layout(
        width = constraints.constrainWidth(start + width + end),
        height = constraints.constrainHeight(top + heights.sum() + gap * (rows.size - 1) + bottom),
    ) {
        var y = top
        rows.forEachIndexed { index, row ->
            row.forEachIndexed { column, cell ->
                cell.placeRelative(start + offsets[column], y)
            }
            y += heights[index] + gap
        }
    }
}

/** At least one column, even if the cell is narrower than [minCellWidth]. */
internal fun Density.gridColumnCount(
    width: Int,
    gap: Int,
    minCellWidth: Dp,
): Int {
    val minWidth = (minCellWidth * fontScale.coerceAtLeast(1f))
        .toPx()
        // Rounds down, so the cells that fit exactly still do.
        .toInt()
        .coerceAtLeast(1)
    val fit = (width + gap) / (minWidth + gap)
    val roomy = (width / (minWidth * ROOMY_CELL_RATIO)).roundToInt()
    return minOf(fit, roomy)
        .coerceAtLeast(1)
}
