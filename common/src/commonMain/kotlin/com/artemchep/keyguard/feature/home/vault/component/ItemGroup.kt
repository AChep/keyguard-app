package com.artemchep.keyguard.feature.home.vault.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.common.model.getShapeState

/**
 * The [ShapeState] of a row that is not given one. [ItemGroup] and [itemGroup]
 * set it. A row resets it for its own content, so a row inside of a row, a menu
 * or a dialog starts with all of its corners round.
 */
val LocalItemShapeState = compositionLocalOf { ShapeState.ALL }

/** The rows of an [ItemGroup]. */
interface ItemGroupScope {
    /**
     * Adds a row.
     *
     * @param key a stable ID of the row. Without it the row loses its state
     * when a row above it comes or goes.
     */
    fun item(
        key: Any? = null,
        content: @Composable () -> Unit,
    )
}

/**
 * Draws rows as one block: only the first and the last one have large outer
 * corners. Use it for `FlatItem*Expressive`, `FlatDropdown*Expressive`,
 * [FlatSurfaceExpressive] and text fields that belong together, and leave their
 * `shapeState` out. A text field has no padding of its own: give it the
 * horizontal one, and a 3 dp spacer above it. In a lazy list use [itemGroup].
 *
 * ```
 * ItemGroup {
 *     item { FlatItemSimpleExpressive(...) }
 *     if (advanced) item { FlatItemSimpleExpressive(...) }
 * }
 * ```
 */
@Composable
fun ItemGroup(
    modifier: Modifier = Modifier,
    content: ItemGroupScope.() -> Unit,
) {
    val items = ItemGroupScopeImpl()
        .apply(content)
        .items
    Column(
        modifier = modifier,
    ) {
        items.forEachIndexed { index, item ->
            key(item.key ?: index) {
                ItemGroupRow(
                    shapeState = getShapeState(items, index) { _, _ -> true },
                    content = item.content,
                )
            }
        }
    }
}

/**
 * The [items] of a lazy list as one block, see [ItemGroup].
 *
 * If the list has other items between its rows, such as section titles, tell
 * them apart with [isRow]. An item that is not a row is drawn as is, and the
 * rows above and below it are separate blocks.
 */
fun <T> LazyListScope.itemGroup(
    items: List<T>,
    key: ((T) -> Any)? = null,
    contentType: (T) -> Any? = { null },
    isRow: (T) -> Boolean = { true },
    itemContent: @Composable LazyItemScope.(T) -> Unit,
) {
    itemsIndexed(
        items = items,
        key = if (key != null) {
            // lambda
            { _, item -> key(item) }
        } else {
            null
        },
        contentType = { _, item -> contentType(item) },
    ) { index, item ->
        if (isRow(item)) {
            ItemGroupRow(
                shapeState = getShapeState(items, index) { el, _ -> isRow(el) },
            ) {
                itemContent(item)
            }
        } else {
            itemContent(item)
        }
    }
}

/** A row of a group, where [shapeState] is its place in the group, see [getShapeState]. */
@Composable
internal fun ItemGroupRow(
    shapeState: Int,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        // A group that is a row of another group
        // is large only where that row is.
        LocalItemShapeState provides (LocalItemShapeState.current and shapeState),
        content = content,
    )
}

private class ItemGroupScopeImpl : ItemGroupScope {
    class Item(
        val key: Any?,
        val content: @Composable () -> Unit,
    )

    val items = mutableListOf<Item>()

    override fun item(
        key: Any?,
        content: @Composable () -> Unit,
    ) {
        items += Item(key, content)
    }
}
