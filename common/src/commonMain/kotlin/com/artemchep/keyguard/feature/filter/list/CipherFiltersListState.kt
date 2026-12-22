package com.artemchep.keyguard.feature.filter.list

import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.AnnotatedString
import arrow.core.Either
import com.artemchep.keyguard.common.model.DCipherFilter
import com.artemchep.keyguard.common.model.GroupableShapeItem
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.feature.attachments.SelectableItemState
import com.artemchep.keyguard.feature.home.vault.model.VaultItemIcon
import com.artemchep.keyguard.feature.search.list.SearchListContent
import com.artemchep.keyguard.feature.search.list.SearchListFilter
import com.artemchep.keyguard.feature.search.list.SearchListState
import com.artemchep.keyguard.ui.Selection
import kotlinx.coroutines.flow.StateFlow

data class CipherFiltersListState(
    override val filter: StateFlow<SearchListFilter>,
    val selection: StateFlow<Selection?>,
    override val content: Either<Throwable, SearchListContent<Item>>,
) : SearchListState<CipherFiltersListState.Item> {
    @Immutable
    data class Item(
        val key: String,
        val icon: VaultItemIcon,
        val shapeState: Int = ShapeState.ALL,
        val name: AnnotatedString,
        val data: DCipherFilter,
        val selectableState: StateFlow<SelectableItemState>,
        val onClick: () -> Unit,
    ) : GroupableShapeItem<Item> {
        override fun withShape(shape: Int) = copy(shapeState = shape)
    }
}
