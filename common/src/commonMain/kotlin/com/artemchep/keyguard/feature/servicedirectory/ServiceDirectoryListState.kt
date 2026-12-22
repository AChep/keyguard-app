package com.artemchep.keyguard.feature.servicedirectory

import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.AnnotatedString
import arrow.core.Either
import com.artemchep.keyguard.common.model.GroupableShapeItem
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.feature.favicon.FaviconUrl
import com.artemchep.keyguard.feature.search.list.SearchListContent
import com.artemchep.keyguard.feature.search.list.SearchListFilter
import com.artemchep.keyguard.feature.search.list.SearchListState
import kotlinx.coroutines.flow.StateFlow

/** A searchable directory of services, each described by a [Model]. */
data class ServiceDirectoryListState<out Model>(
    override val filter: StateFlow<SearchListFilter>,
    override val content: Either<Throwable, SearchListContent<ServiceDirectoryItem<Model>>>,
) : SearchListState<ServiceDirectoryItem<Model>>

@Immutable
sealed interface ServiceDirectoryItem<out Model> {
    val key: String

    @Immutable
    data class Section(
        override val key: String,
        val name: String,
    ) : ServiceDirectoryItem<Nothing>

    @Immutable
    data class Content<Model>(
        override val key: String,
        val name: AnnotatedString,
        val favicon: FaviconUrl?,
        val data: Model,
        val shapeState: Int = ShapeState.ALL,
        val onClick: () -> Unit,
    ) : ServiceDirectoryItem<Model>,
        GroupableShapeItem<Content<Model>> {
        override fun withShape(shape: Int) = copy(shapeState = shape)
    }
}
