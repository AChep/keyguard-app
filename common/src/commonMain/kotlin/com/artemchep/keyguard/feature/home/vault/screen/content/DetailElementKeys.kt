package com.artemchep.keyguard.feature.home.vault.screen.content

import com.artemchep.keyguard.core.store.bitwarden.ElementId

/**
 * Native [ElementId] deliberately ignores its value in equality. Use the string only
 * when it is unambiguous. The positional fallback never contains field names, URLs or
 * other user data. Its local state is scoped to the current detail version.
 */
internal fun <T> List<T>.detailElementKeys(elementId: (T) -> ElementId): List<String> {
    val ids = map { elementId(it).value }
    val counts = ids.groupingBy { it }.eachCount()
    return ids.mapIndexed { index, id ->
        if (id.isNotBlank() && counts[id] == 1) "id.$id" else index.toString()
    }
}
