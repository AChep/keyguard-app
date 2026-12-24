package com.artemchep.keyguard.feature.send.add

import com.artemchep.keyguard.common.model.create.CreateSendRequest
import com.artemchep.keyguard.feature.auth.common.TextFieldHandle
import com.artemchep.keyguard.feature.editor.attachment.AttachmentItemStateConfig
import com.artemchep.keyguard.feature.filepicker.FilePickerResult
import com.artemchep.keyguard.feature.filepicker.humanReadableByteCountBin
import com.artemchep.keyguard.feature.fileupload.isBitwardenUploadFileSizeAllowed
import com.artemchep.keyguard.feature.fileupload.toAttachmentFileMetadata
import kotlinx.coroutines.flow.MutableStateFlow

internal fun applySelectedSendFile(
    result: FilePickerResult,
    uriSink: MutableStateFlow<String?>,
    nameHandle: TextFieldHandle,
    sizeSink: MutableStateFlow<Long?>,
): Boolean {
    if (!isBitwardenUploadFileSizeAllowed(result.size)) {
        return false
    }

    val metadata = result.toAttachmentFileMetadata()
    uriSink.value = metadata.uriString
    nameHandle.setText(metadata.name)
    sizeSink.value = metadata.size
    return true
}

internal fun createSendFileAttachmentConfig(
    uri: String?,
    size: Long?,
): AttachmentItemStateConfig = AttachmentItemStateConfig(
    id = uri ?: "send.file",
    size = size?.let(::humanReadableByteCountBin),
    synced = false,
)

internal fun CreateSendRequest.withSendFile(
    uri: String?,
    size: Long?,
    name: String,
): CreateSendRequest = copy(
    file = file.copy(
        uri = uri,
        name = name.takeIf { it.isNotBlank() },
        size = size,
    ),
)
