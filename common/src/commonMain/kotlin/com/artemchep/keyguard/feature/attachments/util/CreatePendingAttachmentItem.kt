package com.artemchep.keyguard.feature.attachments.util

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.fileName
import com.artemchep.keyguard.common.model.fileSize
import com.artemchep.keyguard.feature.attachments.model.AttachmentItem
import com.artemchep.keyguard.feature.filepicker.humanReadableByteCountSI
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.selection.SelectionHandle
import com.artemchep.keyguard.ui.selection.selectableState
import kotlinx.coroutines.flow.MutableStateFlow

fun RememberStateFlowScope.createPendingAttachmentItem(
    attachment: DSecret.Attachment.Local,
    selectionHandle: SelectionHandle,
): AttachmentItem {
    val fileName = attachment.fileName()
    val fileExt = attachment.fileName()
    val fileSize = attachment
        .fileSize()
        ?.let(::humanReadableByteCountSI)

    val statusState = MutableStateFlow<AttachmentItem.Status>(
        value = AttachmentItem.Status.PendingUpload,
    )
    val actionsState = MutableStateFlow(
        value = emptyList<ContextItem>(),
    )
    return AttachmentItem(
        key = "attachment.${attachment.id}",
        name = fileName,
        extension = fileExt,
        size = fileSize,
        statusState = statusState,
        actionsState = actionsState,
        selectableState = selectionHandle.selectableState(attachment.id),
    )
}
