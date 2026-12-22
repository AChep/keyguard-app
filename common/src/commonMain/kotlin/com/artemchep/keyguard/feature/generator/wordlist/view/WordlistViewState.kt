package com.artemchep.keyguard.feature.generator.wordlist.view

import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.AnnotatedString
import arrow.core.Either
import com.artemchep.keyguard.common.model.DGeneratorWordlist
import com.artemchep.keyguard.common.model.GroupableShapeItem
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.feature.search.list.SearchListContent
import com.artemchep.keyguard.feature.search.list.SearchListFilter
import com.artemchep.keyguard.feature.search.list.SearchListState
import com.artemchep.keyguard.ui.ContextItem
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.StateFlow

@Immutable
data class WordlistViewState(
    val wordlist: StateFlow<Wordlist?>,
    override val filter: StateFlow<SearchListFilter>,
    override val content: Either<Throwable, SearchListContent<Item>>,
    /** The actions of a word, built for the rows on screen only: a list may hold a million words. */
    val wordActions: (String) -> ImmutableList<ContextItem>,
) : SearchListState<WordlistViewState.Item> {
    @Immutable
    data class Wordlist(
        val wordlist: DGeneratorWordlist,
        val actions: ImmutableList<ContextItem>,
        val onAddWords: () -> Unit,
    )

    @Immutable
    data class Item(
        val key: String,
        val word: String,
        val name: AnnotatedString,
        val shapeState: Int = ShapeState.ALL,
    ) : GroupableShapeItem<Item> {
        override fun withShape(shape: Int) = copy(shapeState = shape)
    }
}
