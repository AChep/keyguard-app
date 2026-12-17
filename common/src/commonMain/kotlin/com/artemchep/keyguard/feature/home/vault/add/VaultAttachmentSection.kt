package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.model.fileName
import com.artemchep.keyguard.common.model.fileSize
import com.artemchep.keyguard.feature.editor.RepeatableRows
import com.artemchep.keyguard.feature.editor.RowActions
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.filepicker.FilePickerIntent
import com.artemchep.keyguard.feature.filepicker.FilePickerResult
import com.artemchep.keyguard.feature.filepicker.humanReadableByteCountSI
import com.artemchep.keyguard.feature.fileupload.isVaultAttachmentFileSizeAllowed
import com.artemchep.keyguard.feature.fileupload.vaultAttachmentFileSizeLimit
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.add.attachment.AttachmentRowFactory
import com.artemchep.keyguard.feature.home.vault.add.attachment.SkeletonAttachment
import com.artemchep.keyguard.feature.home.vault.add.attachment.handleVaultAttachmentSelection
import com.artemchep.keyguard.feature.navigation.state.translate
import com.artemchep.keyguard.platform.isPortable
import com.artemchep.keyguard.platform.leParseUri
import com.artemchep.keyguard.presentation.editor.EditorAction
import com.artemchep.keyguard.res.*
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal suspend fun VaultPage.attachments(): RepeatableRows<EditorItem, SkeletonAttachment> {
    val accountTypes = accounts.combine(owner) { accounts, data ->
        accounts.firstOrNull { it.id.id == data.accountId }?.type
    }.distinctUntilChanged()
    return fields.vaultRows(
        section = VaultSectionRegistry.attachmentRows,
        initial = args.initialValue?.attachments.orEmpty().mapNotNull { it.toSkeleton() },
        initialType = { "attachment" },
        confirmationRouteFactory = dependencies.confirmationRouteFactory,
        factories = listOf(AttachmentRowFactory()),
        afterList = {
            if (isNotEmpty()) {
                add(0, EditorItem.Section("attachment.section", fields.translate(Res.string.attachments)))
            }
        },
        extra = {
            val rows = this
            // Pending uploads persist absolute file paths, which break after a move.
            if (isPortable) {
                flowOf(emptyList())
            } else {
                accountTypes.map { type -> listOf(attachmentPicker(rows, type)) }
            }
        },
    )
}

private fun DSecret.Attachment.toSkeleton(): SkeletonAttachment? {
    val size = fileSize()?.let(::humanReadableByteCountSI).orEmpty()
    return when (this) {
        is DSecret.Attachment.Remote -> SkeletonAttachment.Remote(
            identity = SkeletonAttachment.Remote.Identity(id),
            name = fileName(),
            size = size,
        )

        is DSecret.Attachment.Local -> {
            val uri = runCatching { leParseUri(url) }.getOrNull() ?: return null
            SkeletonAttachment.Local(
                identity = SkeletonAttachment.Local.Identity(id, uri, fileSize(), keyBase64),
                name = fileName(),
                size = size,
            )
        }
    }
}

private suspend fun VaultPage.attachmentPicker(
    rows: RowActions<SkeletonAttachment>,
    accountType: AccountType?,
): EditorItem.AddRow = with(fields) {
    suspend fun addFile(info: FilePickerResult) {
        var added = false
        handleVaultAttachmentSelection(
            result = info,
            accountType = accountType,
            uploadLimitErrorTitle = { maximumBytes ->
                translate(Res.string.error_file_must_be_n_or_smaller, humanReadableByteCountSI(maximumBytes))
            },
            showMessage = dependencies.showMessage::copy,
            addAttachment = { attachment ->
                added = true
                rows.add("attachment", attachment)
            },
        )
        if (!added) attachmentCopies.discard(info.uri.toString())
    }

    fileDrag.value = AddState.FileDrag(
        anchorItemId = "attachment.add",
        text = translate(Res.string.additem_attachments_drop_here),
        onFilesDrop = { infos -> screenScope.launch { infos.forEach { addFile(it) } } },
    )
    val action = EditorAction(
        id = "addItem.attachment.add",
        title = translate(Res.string.attachment),
        onClick = {
            val intent = FilePickerIntent.OpenDocument { info ->
                if (info != null) screenScope.launch { addFile(info) }
            }
            filePickerEvents.emit(intent)
        },
    )
    EditorItem.AddRow(
        id = "attachment.add",
        text = translate(Res.string.list_add),
        actions = persistentListOf(action),
    )
}

/** The destination may have changed since the picker accepted these files. */
internal fun VaultPage.canStoreAttachments(request: CreateRequest): Boolean {
    val type = accounts.value.firstOrNull { it.id.id == request.ownership2?.accountId }?.type
    if (request.attachments.withinUploadLimit(type)) return true
    val limit = vaultAttachmentFileSizeLimit(type)
    fields.screenScope.launch {
        val title = fields.translate(Res.string.error_file_must_be_n_or_smaller, humanReadableByteCountSI(limit))
        dependencies.showMessage.copy(ToastMessage(type = ToastMessage.Type.ERROR, title = title))
    }
    return false
}

internal fun List<CreateRequest.Attachment>.withinUploadLimit(type: AccountType?): Boolean =
    all { it !is CreateRequest.Attachment.Local || isVaultAttachmentFileSizeAllowed(it.size, type) }
