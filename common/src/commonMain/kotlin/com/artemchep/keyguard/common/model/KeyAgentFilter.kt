package com.artemchep.keyguard.common.model

/**
 * A user-configured filter narrowing which vault ciphers a key
 * agent/provider surface is allowed to expose.
 */
interface KeyAgentFilter {
    val state: Map<String, Set<DFilter.Primitive>>

    val isActive: Boolean
        get() = state.values.any { it.isNotEmpty() }

    fun toDFilter(): DFilter = state.withoutEmptySections().toCipherFilter()
}

/**
 * Applies this filter to [items], keeping only the entries whose
 * cipher passes; an inactive filter keeps everything. All agent
 * surfaces must share this pipeline so they expose the same key set.
 */
suspend fun <T> KeyAgentFilter.filterCiphers(
    context: CipherFilterContext,
    items: List<T>,
    cipherOf: (T) -> DSecret,
): List<T> {
    if (!isActive) {
        return items
    }

    return toDFilter().filterCiphers(context, items, cipherOf)
}

suspend fun KeyAgentFilter.filterCiphers(
    context: CipherFilterContext,
    ciphers: List<DSecret>,
): List<DSecret> = if (isActive) toDFilter().filterCiphers(context, ciphers) else ciphers
