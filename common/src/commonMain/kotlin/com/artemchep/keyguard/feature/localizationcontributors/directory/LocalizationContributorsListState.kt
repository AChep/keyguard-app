package com.artemchep.keyguard.feature.localizationcontributors.directory

import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.AnnotatedString
import arrow.core.Either
import com.artemchep.keyguard.common.model.GroupableShapeItem
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.common.service.localizationcontributors.LocalizationContributor
import com.artemchep.keyguard.feature.search.list.SearchListContent
import com.artemchep.keyguard.feature.search.list.SearchListFilter
import com.artemchep.keyguard.feature.search.list.SearchListState
import kotlinx.coroutines.flow.StateFlow

data class LocalizationContributorsListState(
    override val filter: StateFlow<SearchListFilter>,
    override val content: Either<Throwable, SearchListContent<Item>>,
) : SearchListState<LocalizationContributorsListState.Item> {
    @Immutable
    data class Item(
        val key: String,
        val name: AnnotatedString,
        val score: Int,
        val index: Int,
        val shapeState: Int = ShapeState.ALL,
        val data: LocalizationContributor,
        val onClick: (() -> Unit)? = null,
    ) : GroupableShapeItem<Item> {
        override fun withShape(shape: Int) = copy(shapeState = shape)
    }
}
