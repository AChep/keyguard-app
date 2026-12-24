package com.artemchep.keyguard.feature.servicedirectory

import androidx.compose.ui.text.AnnotatedString
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.util.UniqueKeyBuilder
import com.artemchep.keyguard.feature.crashlytics.crashlyticsAttempt
import com.artemchep.keyguard.feature.decorator.ItemDecoratorTitle
import com.artemchep.keyguard.feature.decorator.forEachWithDecorUniqueSectionsOnly
import com.artemchep.keyguard.feature.favicon.FaviconUrl
import com.artemchep.keyguard.feature.home.vault.search.sort.AlphabeticalSort
import com.artemchep.keyguard.feature.home.vault.util.AlphabeticalSortMinItemsSize
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.search.keyboard.searchQueryShortcuts
import com.artemchep.keyguard.feature.search.search.indexed
import com.artemchep.keyguard.feature.search.search.mapSearch
import com.artemchep.keyguard.feature.search.search.mapShape
import com.artemchep.keyguard.feature.search.search.searchFilter
import com.artemchep.keyguard.feature.search.search.searchQueryHandle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.map

/**
 * @param tag names the directory in the reports about duplicate sections.
 * @param wrapError describes a failure to load the [source]. Create the exception
 * in the lambda, so its stack trace starts in the directory that failed.
 */
internal suspend fun <Model> RememberStateFlowScope.serviceDirectoryListStateProducer(
    source: IO<List<Model>>,
    nameOf: (Model) -> String,
    keyOf: (Model) -> String,
    faviconUrlOf: (Model) -> String?,
    tag: String,
    wrapError: (Throwable) -> ServiceDirectoryListException,
    onClick: (Model) -> Unit,
): Flow<Loadable<ServiceDirectoryListState<Model>>> {
    val queryHandle = searchQueryHandle("query")
    searchQueryShortcuts(queryHandle)
    val filterFlow = searchFilter(queryHandle)

    fun List<Model>.toItems(): List<ServiceDirectoryItem.Content<Model>> {
        val keyBuilder = UniqueKeyBuilder()
        return this
            .sortedWith { a, b -> AlphabeticalSort.compareStr(nameOf(a), nameOf(b)) }
            .map { model ->
                ServiceDirectoryItem.Content(
                    key = keyBuilder.build(keyOf(model)),
                    name = AnnotatedString(nameOf(model)),
                    favicon = faviconUrlOf(model)?.let { FaviconUrl(url = it) },
                    data = model,
                    onClick = { onClick(model) },
                )
            }
    }

    return source
        .asFlow()
        .map { models ->
            models
                .toItems()
                .indexed { it.name.text }
        }
        .mapSearch(
            handle = queryHandle,
            transform = { item, result -> item.copy(name = result.highlightedText) },
        ) { items, ranked ->
            items.withSections(tag = tag, ranked = ranked)
        }
        .mapShape()
        .crashlyticsAttempt(wrapError)
        .map { content ->
            Loadable.Ok(
                ServiceDirectoryListState(
                    filter = filterFlow,
                    content = content,
                ),
            )
        }
}

private suspend fun <Model> List<ServiceDirectoryItem.Content<Model>>.withSections(
    tag: String,
    ranked: Boolean,
): List<ServiceDirectoryItem<Model>> {
    if (size < AlphabeticalSortMinItemsSize) return this

    val decorator = ItemDecoratorTitle<ServiceDirectoryItem<Model>, ServiceDirectoryItem.Content<Model>>(
        selector = { it.name.text },
        ranked = ranked,
        factory = { id, title, _ ->
            ServiceDirectoryItem.Section(
                key = id,
                name = title,
            )
        },
    )
    return buildList {
        forEachWithDecorUniqueSectionsOnly(
            decorator = decorator,
            tag = tag,
            provideItemId = { it.key },
            onItem = { add(it) },
        )
    }
}
