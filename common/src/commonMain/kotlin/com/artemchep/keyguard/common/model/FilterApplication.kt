package com.artemchep.keyguard.common.model

/** Prepare against the complete source list, then retain the original rows in order. */
private suspend fun <Row, Source> List<Row>.filterBySource(
    sourceOf: (Row) -> Source,
    prepare: suspend (List<Source>) -> (Source) -> Boolean,
): List<Row> {
    val sources = map(sourceOf)
    val matches = prepare(sources)
    return filterIndexed { index, _ -> matches(sources[index]) }
}

internal suspend fun <T> DFilter?.filterCiphers(
    context: CipherFilterContext,
    items: List<T>,
    cipherOf: (T) -> DSecret,
): List<T> {
    if (this == null) return items
    return items.filterBySource(cipherOf) { prepare(context, it) }
}

internal suspend fun DFilter?.filterCiphers(
    context: CipherFilterContext,
    ciphers: List<DSecret>,
): List<DSecret> = if (this == null) ciphers else ciphers.filter(prepare(context, ciphers))

internal suspend fun DFilter?.filterFolders(
    context: CipherFilterContext,
    folders: List<DFolder>,
): List<DFolder> = if (this == null) folders else folders.filter(prepareFolders(context, folders))

suspend fun <T> DSendFilter?.filterSends(
    items: List<T>,
    sendOf: (T) -> DSend,
): List<T> {
    if (this == null) return items
    return items.filterBySource(sendOf) { prepare(it) }
}
