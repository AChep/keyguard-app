package com.artemchep.keyguard.common.model

/** A partially selected group becomes fully selected. Keep the section even when cleared. */
internal fun <T> Map<String, Set<T>>.toggleFilterGroup(
    sectionId: String,
    choices: Set<T>,
): Map<String, Set<T>> {
    val selected = this[sectionId].orEmpty()
    val updated = if (selected.containsAll(choices)) selected - choices else selected + choices
    return this + (sectionId to updated)
}

internal fun <T> Map<String, Set<T>>.withoutEmptySections(): Map<String, Set<T>> = filterValues { it.isNotEmpty() }

internal inline fun <T, Group, Result> Map<String, Set<T>>.groupedFilter(
    or: (Set<T>) -> Group,
    and: (List<Group>) -> Result,
): Result = and(values.map(or))

internal fun Map<String, Set<DFilter.Primitive>>.toCipherFilter(): DFilter.And =
    groupedFilter(or = DFilter::Or, and = DFilter::And)

internal inline fun <T> Map<String, Set<T>>.filterRevision(key: (T) -> String): Int =
    values.fold(0) { revision, choices ->
        choices.fold(revision) { hash, choice -> hash xor key(choice).hashCode() }
    }

// Empty sections impose no restriction, including an OR with no choices.
internal fun <T> List<(T) -> Boolean>.orPredicate(): (T) -> Boolean = { item ->
    isEmpty() || any { it(item) }
}

internal fun <T> List<(T) -> Boolean>.andPredicate(): (T) -> Boolean = { item ->
    all { it(item) }
}
