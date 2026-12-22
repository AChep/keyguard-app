package com.artemchep.keyguard.feature.search.list

import androidx.compose.runtime.Immutable
import arrow.core.Either
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import kotlinx.coroutines.flow.StateFlow

/** The state of a screen with a searchable list. */
interface SearchListState<out Item> {
    val filter: StateFlow<SearchListFilter>
    val content: Either<Throwable, SearchListContent<Item>>
}

/** The query of a searchable list. */
@Immutable
data class SearchListFilter(
    val revision: Int,
    val query: TextFieldModel,
)

/**
 * The rows of a searchable list. The [revision] equals the revision of
 * the [filter][SearchListFilter] once the rows match the query.
 */
@Immutable
data class SearchListContent<out Item>(
    val revision: Int,
    val items: List<Item>,
)
