package com.artemchep.keyguard.feature.home.vault.screen

import com.artemchep.keyguard.common.model.AttachmentsOfflineAll
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DownloadAttachmentRequest
import com.artemchep.keyguard.common.model.GlobalShortcutKey
import com.artemchep.keyguard.common.model.RemoveAttachmentRequest
import com.artemchep.keyguard.common.service.download.DownloadInfoEntity
import com.artemchep.keyguard.common.service.download.DownloadManager
import com.artemchep.keyguard.common.service.dragout.dragOutFileName
import com.artemchep.keyguard.common.usecase.CanPreviewAttachment
import com.artemchep.keyguard.common.usecase.DownloadAttachment
import com.artemchep.keyguard.common.usecase.PrepareAttachmentContent
import com.artemchep.keyguard.common.usecase.RemoveAttachment
import com.artemchep.keyguard.core.store.bitwarden.message
import com.artemchep.keyguard.feature.attachmentpreview.AttachmentPreviewRouteFactory
import com.artemchep.keyguard.feature.attachments.model.AttachmentDragPreparer
import com.artemchep.keyguard.feature.attachments.model.AttachmentItem
import com.artemchep.keyguard.feature.attachments.model.AttachmentOffline
import com.artemchep.keyguard.feature.attachments.util.createAttachmentItem
import com.artemchep.keyguard.feature.attachments.util.createPendingAttachmentItem
import com.artemchep.keyguard.feature.dragout.model.DragOutSource
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherContentContext
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.attachment_drag_error
import com.artemchep.keyguard.res.attachments
import com.artemchep.keyguard.ui.selection.SelectionHandle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import org.koin.core.scope.Scope

internal fun Scope.vaultDetailAttachments() = VaultDetailAttachments(
    downloadManager = get(),
    downloadAttachment = get(),
    prepareAttachmentDrag = AttachmentDragPreparer(get()),
    removeAttachment = get(),
    attachmentOffline = AttachmentOffline(get(), get(), get(), get(), get()),
    canPreviewAttachment = get(),
    attachmentPreviewRouteFactory = get(),
)

internal class VaultDetailAttachments(
    private val downloadManager: DownloadManager,
    private val downloadAttachment: DownloadAttachment,
    private val prepareAttachmentDrag: AttachmentDragPreparer,
    private val removeAttachment: RemoveAttachment,
    val attachmentOffline: AttachmentOffline,
    private val canPreviewAttachment: CanPreviewAttachment,
    private val attachmentPreviewRouteFactory: AttachmentPreviewRouteFactory,
) {
    fun items(
        access: VaultDetailAccess,
        content: CipherContentContext,
        selectionHandle: SelectionHandle,
        offlineAll: Flow<AttachmentsOfflineAll>,
    ) = flow<VaultViewItem> {
        val binding = access.binding
        emit(
            VaultViewItem.Section(
                id = "attachment",
                text = binding.translate(Res.string.attachments),
            ),
        )
        for (attachment in access.cipher.attachments) {
            val item = when (attachment) {
                is DSecret.Attachment.Remote ->
                    binding.remoteItem(content, access, attachment, selectionHandle, offlineAll)

                is DSecret.Attachment.Local -> {
                    val pending =
                        binding.createPendingAttachmentItem(selectionHandle = selectionHandle, attachment = attachment)
                    VaultViewItem.Attachment(id = pending.key, item = pending)
                }
            }
            emit(item)
        }
    }

    private suspend fun RememberStateFlowScope.remoteItem(
        content: CipherContentContext,
        access: VaultDetailAccess,
        attachment: DSecret.Attachment.Remote,
        selectionHandle: SelectionHandle,
        offlineAll: Flow<AttachmentsOfflineAll>,
    ): VaultViewItem.Attachment {
        val cipher = access.cipher
        val item = content.live.attachment(attachment.id) {
            val download = DownloadAttachmentRequest.ByLocalCipherAttachment(cipher, attachment)
            val removal = RemoveAttachmentRequest.ByLocalCipherAttachment(cipher, attachment)
            createAttachmentItem(
                tag = DownloadInfoEntity.AttachmentDownloadTag(
                    localCipherId = cipher.id,
                    remoteCipherId = cipher.service.remote?.id,
                    attachmentId = attachment.id,
                ),
                selectionHandle = selectionHandle,
                vaultViewRouteFactory = content.services.vaultViewRouteFactory,
                sharingScope = content.live.scope,
                startPending = true,
                attachment = attachment,
                launchViewCipherData = null,
                downloadManager = downloadManager,
                canPreviewAttachment = canPreviewAttachment,
                attachmentPreviewRouteFactory = attachmentPreviewRouteFactory,
                downloadIo = downloadAttachment(listOf(download)),
                removeIo = removeAttachment(listOf(removal)),
                verify = access::authorize,
                offline = attachmentOffline,
                offlineAll = offlineAll,
            )
        }
        return VaultViewItem.Attachment(
            id = item.key,
            item = item,
            drag = if (prepareAttachmentDrag.canPrepare(attachment.size)) {
                dragSource(content, cipher, attachment, item)
            } else {
                null
            },
        )
    }

    private fun RememberStateFlowScope.dragSource(
        content: CipherContentContext,
        cipher: DSecret,
        attachment: DSecret.Attachment.Remote,
        item: AttachmentItem,
    ): DragOutSource {
        val dragFileName = dragOutFileName(item.name)
        return DragOutSource(
            scope = content.dragScope,
            label = dragFileName,
            // A re-prompt dialog cannot appear while a native drag is in flight.
            promisedFileName = dragFileName.takeIf { content.secrecy.verify == null },
            errorTitle = TextHolder.Res(Res.string.attachment_drag_error),
            registerCancellation = { cancel ->
                interceptKeyEvent(
                    flowOf { event ->
                        if (event.key == GlobalShortcutKey.Escape) {
                            cancel()
                            true
                        } else {
                            false
                        }
                    },
                )
            },
            prepare = { onProgress ->
                // Native drags cannot wait through an authentication dialog.
                // Remember authorization, then let the user start a fresh gesture.
                var authorized = content.secrecy.verify == null
                content.secrecy.verify?.invoke { authorized = true }
                if (authorized) {
                    val status = item.statusState.value
                    prepareAttachmentDrag(
                        PrepareAttachmentContent.Request(
                            attachment = DownloadAttachmentRequest.ByLocalCipherAttachment(
                                cipher,
                                attachment,
                            ),
                            name = item.name,
                            localUri = (status as? AttachmentItem.Status.Downloaded)?.localUrl,
                        ),
                        onProgress,
                    )
                } else {
                    null
                }
            },
            onError = ::message,
            canStart = content.live::isCurrent,
        )
    }
}
