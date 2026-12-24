package com.artemchep.keyguard.feature.send.add

import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.util.flow.EventFlow
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.editor.attachment.createAttachmentStateItem
import com.artemchep.keyguard.feature.editor.buildEditorActions
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.filepicker.DroppedFileCopies
import com.artemchep.keyguard.feature.filepicker.FileDrop
import com.artemchep.keyguard.feature.filepicker.FilePickerIntent
import com.artemchep.keyguard.feature.filepicker.FilePickerResult
import com.artemchep.keyguard.feature.filepicker.humanReadableByteCountSI
import com.artemchep.keyguard.feature.fileupload.BITWARDEN_FILE_UPLOAD_MAX_BYTES
import com.artemchep.keyguard.feature.fileupload.isBitwardenUploadFileSizeAllowed
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.translate
import com.artemchep.keyguard.presentation.editor.EditorAction
import com.artemchep.keyguard.res.*
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf

internal suspend fun RememberStateFlowScope.produceFileSection(
    form: SendForm,
    args: SendAddRoute.Args,
    filePickerIntentSink: EventFlow<FilePickerIntent<*>>,
    droppedFiles: DroppedFileCopies,
): List<EditorItem> {
    val existing = args.initialValue
    if (existing != null) {
        return listOfNotNull(existing.file?.let { storedFileItem(it) })
    }
    val limit = translate(
        Res.string.error_file_must_be_n_or_smaller,
        humanReadableByteCountSI(BITWARDEN_FILE_UPLOAD_MAX_BYTES),
    )
    fun tooLarge() = message(ToastMessage(type = ToastMessage.Type.ERROR, title = limit))
    val selected = args.selectedFile
    if (selected != null && !isBitwardenUploadFileSizeAllowed(selected.size)) tooLarge()

    fun syncDroppedFile() {
        droppedFiles.sync(setOfNotNull(form.fileUri.value))
    }
    syncDroppedFile()
    // The copy is either retained by the form or rejected by the size check.
    selected?.let { droppedFiles.discard(it.uri.toString()) }

    fun clearFile() {
        form.fileUri.value = null
        form.fileName.setText("")
        form.fileSize.value = null
        syncDroppedFile()
    }

    fun applyFile(result: FilePickerResult) {
        if (applySelectedSendFile(result, form.fileUri, form.fileName, form.fileSize)) {
            syncDroppedFile()
        } else {
            droppedFiles.discard(result.uri.toString())
            tooLarge()
        }
    }

    fun selectFile() {
        val intent = FilePickerIntent.OpenDocument(mimeTypes = FilePickerIntent.mimeTypesAll) { result ->
            result?.let(::applyFile)
        }
        filePickerIntentSink.emit(intent)
    }
    return listOf(filePickerItem(form, ::applyFile, ::selectFile, ::clearFile))
}

private fun RememberStateFlowScope.storedFileItem(file: DSend.File): EditorItem.Attachment {
    val id = SendFields.attachmentId
    val config = existingSendFileAttachmentConfig(file)
    return EditorItem.Attachment(
        id = id,
        state = createAttachmentStateItem(
            nameHandle = textFieldHandle("$id.name", file.fileName),
            initialConfig = config,
            configFlow = flowOf(config),
        ),
    )
}

private suspend fun RememberStateFlowScope.filePickerItem(
    form: SendForm,
    applyFile: (FilePickerResult) -> Unit,
    selectFile: () -> Unit,
    clearFile: () -> Unit,
) = EditorItem.Attachment(
    id = SendFields.attachmentId,
    options = buildEditorActions {
        this += EditorAction(
            id = "sendAdd.attachment.selectFile",
            title = translate(Res.string.select_file),
            onClick = selectFile,
        )
        this += EditorAction(
            id = "sendAdd.attachment.clearFile",
            title = translate(Res.string.clear_file),
            onClick = clearFile,
        )
    },
    fileDrop = FileDrop(
        text = translate(Res.string.addsend_drop_file_to_replace),
        onFileDrop = applyFile,
    ),
    state = createAttachmentStateItem(
        nameHandle = form.fileName,
        initialConfig = createSendFileAttachmentConfig(form.fileUri.value, form.fileSize.value),
        configFlow = combine(form.fileUri, form.fileSize) { uri, size ->
            createSendFileAttachmentConfig(uri, size)
        },
    ),
)
