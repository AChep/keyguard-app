package com.artemchep.keyguard.feature.send.add

import com.artemchep.keyguard.common.service.editor.DraftTarget
import com.artemchep.keyguard.common.service.editor.EditorDraftStore
import com.artemchep.keyguard.feature.editor.EditorDraft
import com.artemchep.keyguard.feature.editor.openEditorDraft
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope

internal suspend fun RememberStateFlowScope.openSendDraft(
    args: SendAddRoute.Args,
    drafts: EditorDraftStore,
): EditorDraft? = args.initialValue?.takeIf { args.ownershipRo }?.let { item ->
    val kind = "${item.type.name}:${item.file?.id.orEmpty()}"
    openEditorDraft(drafts, DraftTarget(item.accountId, kind, sendId = item.id))
}
