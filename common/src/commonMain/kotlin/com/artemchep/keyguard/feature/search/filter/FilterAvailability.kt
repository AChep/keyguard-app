package com.artemchep.keyguard.feature.search.filter

import com.artemchep.keyguard.common.model.DProfile
import com.artemchep.keyguard.common.model.addAllOrNull
import com.artemchep.keyguard.feature.search.filter.model.FilterItemModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

internal fun <T, V> Flow<List<T>>.filterValuesOf(value: (T) -> V): Flow<Set<V>> =
    map { items -> items.mapTo(mutableSetOf(), value) }
        .distinctUntilChanged()

internal fun <T, V : Any> Flow<List<T>>.filterValuesOrNullOf(values: (T) -> Collection<V>): Flow<Set<V?>> =
    map { items ->
        buildSet<V?> {
            items.forEach { addAllOrNull(values(it)) }
        }
    }.distinctUntilChanged()

internal fun <T> Flow<List<T>>.filterSection(enabled: Boolean): Flow<List<T>> =
    if (enabled) this else flowOf(emptyList())

internal fun <T : Any> Flow<List<DProfile>>.accountFilterItems(
    accountIds: Flow<Set<String>>,
    item: (DProfile) -> T,
): Flow<List<T>> = map { profiles -> profiles.map { it.accountId to item(it) } }
    .combine(accountIds) { items, ids ->
        items.mapNotNull { (id, choice) -> choice.takeIf { id in ids } }
    }

internal inline fun <T : FilterItemModel> List<T>.checkedFilterSections(sectionId: (T) -> String?): Set<String> =
    mapNotNullTo(mutableSetOf()) { item ->
        if (item is FilterItemModel.Item && item.checked) sectionId(item) else null
    }

// A checked section can always be widened. An unindexed primitive may still match.
internal inline fun <P> Set<P>.isFilterEnabled(
    sectionId: String,
    checkedSections: Set<String>,
    exists: (P) -> Boolean?,
): Boolean = sectionId in checkedSections || any { exists(it) != false }
