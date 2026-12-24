package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.feature.editor.DraftFieldScope
import com.artemchep.keyguard.feature.editor.DraftPayload
import com.artemchep.keyguard.feature.editor.FieldSpec
import com.artemchep.keyguard.feature.editor.restoreFields
import com.artemchep.keyguard.feature.editor.saveFields
import kotlinx.coroutines.flow.first

internal fun VaultInput.withDraft(
    values: Map<String, String?>,
    scalars: List<FieldSpec<VaultInput, *>>,
) = scalars.restoreFields(this, values)

internal fun VaultInput.newItemDraft(
    edited: Set<String>,
    page: DraftFieldScope,
    scalars: List<FieldSpec<VaultInput, *>>,
): DraftPayload? {
    val section = page.checkpoint(details.edits)
    val account = (section["ownership"] as? VaultOwnershipData)?.accountId ?: return null
    val values = if (edited.isEmpty()) {
        emptyMap()
    } else {
        draftValues(scalars.mapTo(mutableSetOf()) { it.id }, section, scalars)
    }
    return DraftPayload(null, edited, emptySet(), values, newAccountId = account)
}

internal fun VaultInput.draftValues(
    edited: Set<String>,
    section: Map<String, Any?>,
    scalars: List<FieldSpec<VaultInput, *>>,
): Map<String, String?> = buildMap {
    putAll(scalars.saveFields(this@draftValues, edited))
    for ((key, value) in section) {
        val codec = VaultSectionRegistry.codec(key) ?: continue
        put("details.$key", codec.encode(value))
    }
}

internal fun decodeVaultSection(values: Map<String, String?>): Map<String, Any?> = buildMap {
    for ((id, text) in values) {
        if (!id.startsWith("details.")) continue
        val key = id.removePrefix("details.")
        val codec = requireNotNull(VaultSectionRegistry.codec(key)) { "Unknown draft control" }
        this[key] = codec.decode(text)
    }
}

internal const val UNMATCHED = "draft.unmatched"

/**
 * A control such as field.initial.0.text has no identity outside its original page.
 * A hidden value must never inherit another row's visibility, even for one frame.
 * Keep unmatched controls in their own encrypted patch until explicitly dismissed.
 */
internal class VaultDraftRestoration {
    var unmatched = false
    private var held = emptyMap<String, String?>()
    private var withheld = false
    private var controls = emptyMap<String, Any?>()

    fun prepareNewItem(data: DraftPayload) {
        controls = decodeVaultSection(data.values)
    }

    suspend fun prepare(
        data: DraftPayload,
        target: DSecret,
        getCiphers: GetCiphers,
    ) {
        held = data.values.filterKeys { it.startsWith("$UNMATCHED.") }
        if ("details" in data.groups) {
            val current = runCatchingUnlessCancelled {
                getCiphers.observeForEdit(target.accountId, target.id).first()
            }.getOrNull()
            val verified = current != null && current.version.counter == data.revision &&
                "details" !in data.pending && current.value.isEditableFrom(target) &&
                current.value.editorInput(target).details == target.editorInput(target).details
            val decoded = if (verified) {
                runCatchingUnlessCancelled {
                    decodeVaultSection(data.values)
                }.getOrNull()
            } else {
                null
            }
            if (decoded != null) {
                controls = decoded
            } else {
                withheld = true
                val patch = data.values.filterKeys { it.startsWith("details.") }
                held = held + patch.mapKeys { "$UNMATCHED.${it.key}" }
            }
        }
        unmatched = held.isNotEmpty() || withheld
    }

    fun verified(data: DraftPayload): DraftPayload {
        if (!unmatched) return data
        val groups = if (withheld) data.groups - "details" else data.groups
        return data.copy(groups = groups + UNMATCHED, pending = data.pending + UNMATCHED)
    }

    fun controls() = controls

    fun checkpoint() = if (unmatched) held else emptyMap()
}
