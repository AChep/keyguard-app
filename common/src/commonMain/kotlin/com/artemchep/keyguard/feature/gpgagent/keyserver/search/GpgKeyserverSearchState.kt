package com.artemchep.keyguard.feature.gpgagent.keyserver.search

import androidx.compose.runtime.Immutable
import arrow.core.Either
import com.artemchep.keyguard.common.model.DGpgKeyserverResult
import com.artemchep.keyguard.common.model.GroupableShapeItem
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.feature.search.list.SearchListContent
import com.artemchep.keyguard.feature.search.list.SearchListFilter
import com.artemchep.keyguard.feature.search.list.SearchListState
import com.artemchep.keyguard.ui.ContextItem
import kotlinx.coroutines.flow.StateFlow

data class GpgKeyserverSearchState(
    val keyserverUrl: String,
    override val filter: StateFlow<SearchListFilter>,
    override val content: Either<Throwable, SearchListContent<Item>>,
    val onScanned: (String) -> Unit,
) : SearchListState<GpgKeyserverSearchState.Item> {
    @Immutable
    data class Item(
        val key: String,
        val shapeState: Int = ShapeState.ALL,
        val title: String,
        val description: String,
        val dropdown: List<ContextItem>,
        val result: DGpgKeyserverResult,
    ) : GroupableShapeItem<Item> {
        override fun withShape(shape: Int) = copy(shapeState = shape)
    }
}
