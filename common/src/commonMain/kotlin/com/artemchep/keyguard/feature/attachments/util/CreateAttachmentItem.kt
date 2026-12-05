package com.artemchep.keyguard.feature.attachments.util

import arrow.core.partially1
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineEntity
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentStatus
import com.artemchep.keyguard.common.service.download.DownloadInfoEntity
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.AttachmentsOfflineAll
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.fileName
import com.artemchep.keyguard.common.model.fileSize
import com.artemchep.keyguard.common.service.download.DownloadManager
import com.artemchep.keyguard.common.usecase.CanPreviewAttachment
import com.artemchep.keyguard.common.util.flow.persistingStateIn
import com.artemchep.keyguard.feature.attachments.FooStatus
import com.artemchep.keyguard.feature.attachments.LaunchViewCipherData
import com.artemchep.keyguard.feature.attachments.SelectableItemState
import com.artemchep.keyguard.feature.attachments.SelectableItemStateRaw
import com.artemchep.keyguard.feature.attachments.foo
import com.artemchep.keyguard.feature.attachments.model.AttachmentItem
import com.artemchep.keyguard.feature.attachments.model.AttachmentOffline
import com.artemchep.keyguard.feature.attachments.model.AttachmentOfflineActions
import com.artemchep.keyguard.feature.attachmentpreview.AttachmentPreviewRouteFactory
import com.artemchep.keyguard.feature.attachmentpreview.createAttachmentPreviewRouteOrNull
import com.artemchep.keyguard.feature.filepicker.humanReadableByteCountSI
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewRouteFactory
import com.artemchep.keyguard.feature.home.vault.screen.verify
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.ui.selection.SelectionHandle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * Reads the setting that keeps attachments offline once for the
 * screen, so that its attachment items share one subscription.
 */
fun RememberStateFlowScope.attachmentOfflineAllFlow(
    offline: AttachmentOffline,
): Flow<AttachmentsOfflineAll> = offline.getPolicy()
    .shareInScreenScope()

suspend fun RememberStateFlowScope.createAttachmentItem(
    attachment: DSecret.Attachment,
    vaultViewRouteFactory: VaultViewRouteFactory,
    tag: DownloadInfoEntity.AttachmentDownloadTag,
    selectionHandle: SelectionHandle,
    sharingScope: CoroutineScope,
    launchViewCipherData: LaunchViewCipherData?,
    downloadManager: DownloadManager,
    canPreviewAttachment: CanPreviewAttachment,
    attachmentPreviewRouteFactory: AttachmentPreviewRouteFactory,
    downloadIo: IO<Unit>,
    removeIo: IO<Unit>,
    verify: ((() -> Unit) -> Unit)? = null,
    offline: AttachmentOffline,
    /** From [attachmentOfflineAllFlow] of the screen. */
    offlineAll: Flow<AttachmentsOfflineAll>,
): AttachmentItem {
    val fileName = attachment.fileName()
    val fileExt = attachment.fileName()
    val fileSize = attachment
        .fileSize()
        ?.let(::humanReadableByteCountSI)

    val downloadStatusState = downloadManager
        .statusByTag(tag)
        .map { downloadStatus ->
            AttachmentItem.Status.of(
                downloadStatus = downloadStatus,
            )
        }
        .persistingStateIn(
            scope = sharingScope,
            started = SharingStarted.WhileSubscribed(1000L),
        )
    val offlineTag = AttachmentOfflineEntity.Tag(
        localCipherId = tag.localCipherId,
        attachmentId = tag.attachmentId,
    )
    val offlineStatusState = offline
        .getStatus(offlineTag)
        .persistingStateIn(
            scope = sharingScope,
            started = SharingStarted.WhileSubscribed(1000L),
        )
    val previewRoute = createAttachmentPreviewRouteOrNull(
        localCipherId = tag.localCipherId,
        remoteCipherId = tag.remoteCipherId,
        attachment = attachment,
        canPreviewAttachment = canPreviewAttachment,
        attachmentPreviewRouteFactory = attachmentPreviewRouteFactory,
    )
    val preview = previewRoute?.let { route ->
        AttachmentItem.Preview(
            onClick = {
                val action = {
                    val intent = NavigationIntent.NavigateToRoute(
                        route = route,
                    )
                    navigate(intent)
                }
                if (verify != null) {
                    verify(action)
                } else {
                    action()
                }
            },
        )
    }
    val pinOfflineIo = offline.pin(offlineTag)
    val unpinOfflineIo = offline.unpin(offlineTag)
    val retryOfflineIo = offline.retry(offlineTag)
    val actionsOfflineStatusFlow = offlineStatusState
        .map { status ->
            // The actions do not depend on the progress.
            if (status is OfflineAttachmentStatus.Saving) {
                OfflineAttachmentStatus.Saving()
            } else {
                status
            }
        }
        .distinctUntilChanged()
    // The setting covers only the synced attachments
    // up to its maximum size.
    val offlineAllSize = (attachment as? DSecret.Attachment.Remote)?.size
    val actionsOfflineAllFlow = offlineAll
        .map { all -> offlineAllSize != null && all.covers(offlineAllSize) }
        .distinctUntilChanged()
    val actionsState = combine(
        downloadStatusState
            .map { attachmentStatus ->
                FooStatus.of(
                    attachmentStatus = attachmentStatus,
                )
            }
            .distinctUntilChanged(),
        actionsOfflineStatusFlow,
        actionsOfflineAllFlow,
    ) { actionsStatus, offlineStatus, offlineAll ->
        val actions = foo(
            translatorScope = this,
            vaultViewRouteFactory = vaultViewRouteFactory,
            fileName = fileName,
            launchViewCipherData = launchViewCipherData,
            previewRoute = previewRoute,
            status = actionsStatus,
            downloadIo = downloadIo,
            removeIo = removeIo,
            offline = AttachmentOfflineActions(
                status = offlineStatus,
                pin = pinOfflineIo,
                unpin = unpinOfflineIo,
                retry = retryOfflineIo,
                byAll = offlineAll,
            ),
            navigate = ::navigate,
        ).verify(verify)
        actions
    }
        .persistingStateIn(
            scope = sharingScope,
            started = SharingStarted.WhileSubscribed(1000L),
        )
    val selectableState = selectionHandle
        .idsFlow
        .map { selectedIds ->
            SelectableItemStateRaw(
                selecting = selectedIds.isNotEmpty(),
                selected = attachment.id in selectedIds,
            )
        }
        .distinctUntilChanged()
        .map { raw ->
            val onClick = if (raw.selecting) {
                // lambda
                selectionHandle::toggleSelection.partially1(
                    attachment.id,
                )
            } else {
                null
            }
            val onLongClick = if (raw.selecting) {
                null
            } else {
                // lambda
                selectionHandle::toggleSelection.partially1(
                    attachment.id,
                )
            }
            SelectableItemState(
                selecting = raw.selecting,
                selected = raw.selected,
                onClick = onClick,
                onLongClick = onLongClick,
            )
        }
        .stateIn(sharingScope)
    return AttachmentItem(
        key = "attachment.${attachment.id}",
        name = fileName,
        extension = fileExt,
        size = fileSize,
        statusState = downloadStatusState,
        actionsState = actionsState,
        selectableState = selectableState,
        preview = preview,
        offlineState = offlineStatusState,
    )
}
