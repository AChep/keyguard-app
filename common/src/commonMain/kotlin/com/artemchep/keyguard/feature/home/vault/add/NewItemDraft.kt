package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.editor.DraftTarget
import com.artemchep.keyguard.common.service.editor.EditorDraftStore
import com.artemchep.keyguard.feature.editor.EditorDraft
import com.artemchep.keyguard.feature.editor.openEditorDraft
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope

internal val AddRoute.Args.isNewItem: Boolean
    get() = initialValue == null && merge == null && !ownershipRo &&
        editorType != DSecret.Type.None && editorType.hasGenericEditor()

// A save request, generator result or search hint belongs to its own form.
// A later blank form can recover it, but must never splice it into another proposal.
private val AddRoute.Args.prefilled: Boolean
    get() = autofill != null || name != null || username != null || password != null ||
        note != null || keyPair != null || gpgKey != null || gpgKeyValue != null

internal fun AddRoute.Args.draftTarget(accountId: String?): DraftTarget? {
    if (received != null) return null
    val item = initialValue
    return when {
        isNewItem -> accountId?.let { DraftTarget(it, editorType.name, prefilled = prefilled) }

        item != null && ownershipRo && merge == null && item.type.hasGenericEditor() -> {
            val kind = "${item.type.name}:${item.organizationId.orEmpty()}:${item.reprompt}"
            DraftTarget(item.accountId, kind, cipherId = item.id)
        }

        else -> null
    }
}

internal suspend fun RememberStateFlowScope.openVaultDraft(
    args: AddRoute.Args,
    store: EditorDraftStore,
    accountId: String?,
): EditorDraft? {
    val target = args.draftTarget(accountId) ?: return null
    return openEditorDraft(store, target) { data ->
        data.values["details.attachment.keys"]?.contains("attachment.items.") == true
    }
}
