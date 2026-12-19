package com.artemchep.keyguard.feature.editor

/**
 * The storage adapter is heterogeneous. Only expose comparisons and row order
 * to reconciliation, so it cannot cast a control to a different field type.
 */
internal class DraftEdits(private val values: Map<String, Any?> = emptyMap()) {
    val keys get() = values.keys
    fun isEmpty() = values.isEmpty()
    operator fun contains(key: String) = key in values
    fun matches(
        key: String,
        expected: Any?,
    ) = key in values && values[key] == expected
    fun retain(keys: Set<String>) = DraftEdits(values.filterKeys { it in keys })

    fun order(listKey: String): List<String>? {
        val entries = values[listKey] as? List<*> ?: return null
        return entries.map { (it as RowDescriptor).key }
    }

    fun addedKeys(listKeys: Set<String>) = listKeys.flatMap { key ->
        order(key).orEmpty().filter { ".items." in it }
    }.toSet()

    override fun equals(other: Any?) = other is DraftEdits && values == other.values
    override fun hashCode() = values.hashCode()
    override fun toString() = "DraftEdits([redacted])"
}
