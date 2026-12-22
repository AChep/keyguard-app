package com.artemchep.keyguard.feature.search.search

import com.artemchep.keyguard.common.model.GroupableShapeItem
import com.artemchep.keyguard.common.model.getShapeState
import com.artemchep.keyguard.feature.search.list.SearchListContent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

fun <T> Flow<SearchListContent<T>>.mapShape(
) = this
    .map { content ->
        content.copy(items = content.items.mapListShape())
    }

fun <T> Flow<List<T>>.mapListShape(
) = this
    .map { items ->
        val shapedItems = items
            .mapListShape()
        shapedItems
    }

fun <T> List<T>.mapListShape(
) = kotlin.run {
    val shapedItems = this
        .mapIndexed { index, item ->
            val p = item as? GroupableShapeItem<T>
            if (p != null) {
                val shapeState = getShapeState(
                    list = this,
                    index = index,
                    predicate = { el, offset ->
                        el is GroupableShapeItem<*>
                    },
                )
                p.withShape(shapeState)
            } else {
                item
            }
        }
    shapedItems
}
