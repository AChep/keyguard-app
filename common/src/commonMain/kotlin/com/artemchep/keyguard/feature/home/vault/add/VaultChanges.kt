package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.feature.editor.rowChanges
import com.artemchep.keyguard.presentation.editor.EditorChange

/**
 * Describe the incoming side of a details conflict in form IDs. A list without
 * durable IDs can only be compared as a whole across revisions. Never match on
 * the text of a custom field or the position of an address.
 */
internal fun DSecret.detailChanges(after: DSecret): List<EditorChange> = buildList {
    for (section in VaultSectionRegistry.all) addAll(section.changes(this@detailChanges, after))
    for (spec in cardFields + identityFields + bankAccountFields + driversLicenseFields + passportFields) {
        if (spec.read(this@detailChanges) != spec.read(after)) add(EditorChange(spec.id))
    }
}

internal fun <T : Any> storedRows(
    id: String,
    before: List<T>,
    after: List<T>,
    elementId: (T) -> String,
    members: List<RowMember<T, *>>,
): List<EditorChange> {
    val original = before.associateBy(elementId)
    val current = after.associateBy(elementId)
    val missingIds = "" in original || "" in current
    if (original.size != before.size || current.size != after.size || missingIds) {
        val unchanged = before == after && before.map(elementId) == after.map(elementId)
        return if (unchanged) emptyList() else listOf(EditorChange(id))
    }
    val structural = rowChanges(id, original.keys.toList(), current.keys.toList()) { key, kind ->
        EditorChange(id, kind, elementId = key)
    }
    return structural + current.flatMap { (key, value) ->
        val old = original[key]
        if (old == null || old == value) return@flatMap emptyList()
        members.filter { it.changed(old, value) }
            .map { EditorChange(id, member = it.name, elementId = key) }
            .ifEmpty { listOf(EditorChange(id, elementId = key)) }
    }
}
