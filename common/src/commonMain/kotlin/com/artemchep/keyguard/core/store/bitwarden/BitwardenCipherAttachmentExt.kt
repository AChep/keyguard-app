package com.artemchep.keyguard.core.store.bitwarden

import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadFile

internal data class PendingLocalAttachmentReconciliationResult(
    val cipher: BitwardenCipher,
    val obsoletePendingUploads: List<PendingUploadFile>,
    val replacementsByLocalId: Map<String, BitwardenCipher.Attachment.Remote>,
)

fun BitwardenCipher.pendingLocalAttachments() = attachments
    .filterIsInstance<BitwardenCipher.Attachment.Local>()
    .filter { it.pendingUpload != null }

fun BitwardenCipher.pendingRemoteAttachmentDeletionIds(): Set<String> {
    val baseRemoteIds = remoteEntity
        ?.attachments
        .orEmpty()
        .asSequence()
        .filterIsInstance<BitwardenCipher.Attachment.Remote>()
        .map { it.id }
        .toSet()
    if (baseRemoteIds.isEmpty()) {
        return emptySet()
    }

    val currentIds = attachments
        .asSequence()
        .map { it.id }
        .toMutableSet()
    // A completed upload can still be pending locally until the next reconciliation.
    pendingLocalAttachments().mapNotNullTo(currentIds) { it.pendingUpload?.remoteId }
    return baseRemoteIds - currentIds
}

fun BitwardenCipher.hasPendingAttachmentMutations(): Boolean =
    pendingLocalAttachments().isNotEmpty() ||
            pendingRemoteAttachmentDeletionIds().isNotEmpty()

internal fun BitwardenCipher.pendingAttachmentUploads(): Set<PendingUploadFile> =
    pendingLocalAttachments()
        .mapNotNull { it.pendingUpload }
        .toSet()

internal fun BitwardenCipher.withPendingAttachmentRemoteId(
    localAttachmentId: String,
    remoteAttachmentId: String,
): BitwardenCipher = copy(
    attachments = attachments.map { attachment ->
        val localAttachment = attachment as? BitwardenCipher.Attachment.Local
            ?: return@map attachment
        if (localAttachment.id != localAttachmentId) {
            return@map attachment
        }
        val pendingUpload = localAttachment.pendingUpload
            ?: return@map attachment
        localAttachment.copy(
            pendingUpload = pendingUpload.copy(
                remoteId = remoteAttachmentId,
            ),
        )
    },
)

internal fun BitwardenCipher.mergePendingAttachmentRemoteIdsFrom(
    other: BitwardenCipher,
): BitwardenCipher {
    val otherLocalAttachmentsById =
        other.attachments
            .asSequence()
            .filterIsInstance<BitwardenCipher.Attachment.Local>()
            .associateBy { it.id }
    return copy(
        attachments = attachments.map { attachment ->
            val localAttachment = attachment as? BitwardenCipher.Attachment.Local
                ?: return@map attachment
            val otherAttachment = otherLocalAttachmentsById[localAttachment.id]
                ?: return@map attachment
            val remoteId = otherAttachment.pendingUpload?.remoteId
                ?: return@map attachment
            val pendingUpload = localAttachment.pendingUpload
                ?: return@map attachment
            // Adopt a replacement for a missing slot only for the same staged bytes and key.
            val updated = pendingUpload.copy(remoteId = remoteId)
            if (updated != otherAttachment.pendingUpload || localAttachment.keyBase64 != otherAttachment.keyBase64) {
                return@map attachment
            }
            localAttachment.copy(pendingUpload = updated)
        },
    )
}

internal fun findRemoteAttachmentReplacement(
    localAttachment: BitwardenCipher.Attachment.Local,
    remoteAttachments: List<BitwardenCipher.Attachment.Remote>,
    preferredRemoteAttachmentId: String? = null,
    excludedRemoteAttachmentIds: Set<String> = emptySet(),
): BitwardenCipher.Attachment.Remote? {
    if (preferredRemoteAttachmentId != null) {
        return remoteAttachments.firstOrNull { attachment ->
            attachment.id == preferredRemoteAttachmentId &&
                    attachment.id !in excludedRemoteAttachmentIds
        }
    }

    val localKeyBase64 = localAttachment.keyBase64
        ?: return null
    val pendingUpload = localAttachment.pendingUpload
        ?: return null
    return remoteAttachments.firstOrNull { attachment ->
        attachment.id !in excludedRemoteAttachmentIds &&
                attachment.keyBase64 == localKeyBase64 &&
                attachment.size == pendingUpload.encryptedSize &&
                attachment.fileName == localAttachment.fileName
    }
}

internal fun BitwardenCipher.reconcilePendingLocalAttachments(
    remoteAttachments: List<BitwardenCipher.Attachment.Remote> = attachments
        .filterIsInstance<BitwardenCipher.Attachment.Remote>(),
    uploadedRemoteAttachmentIdsByLocalId: Map<String, String> = emptyMap(),
): PendingLocalAttachmentReconciliationResult {
    if (remoteAttachments.isEmpty()) {
        return PendingLocalAttachmentReconciliationResult(
            cipher = this,
            obsoletePendingUploads = emptyList(),
            replacementsByLocalId = emptyMap(),
        )
    }

    val obsoletePendingUploads = mutableListOf<PendingUploadFile>()
    val replacementsByLocalId = linkedMapOf<String, BitwardenCipher.Attachment.Remote>()
    val usedRemoteAttachmentIds = mutableSetOf<String>()
    attachments.forEach { attachment ->
        val localAttachment = attachment as? BitwardenCipher.Attachment.Local
            ?: return@forEach
        val pendingUpload = localAttachment.pendingUpload
            ?: return@forEach
        val preferredRemoteAttachmentId = uploadedRemoteAttachmentIdsByLocalId[localAttachment.id]
        if (pendingUpload.remoteId != null && preferredRemoteAttachmentId == null) {
            return@forEach
        }
        val replacement = findRemoteAttachmentReplacement(
            localAttachment = localAttachment,
            remoteAttachments = remoteAttachments,
            preferredRemoteAttachmentId = preferredRemoteAttachmentId,
            excludedRemoteAttachmentIds = usedRemoteAttachmentIds,
        ) ?: return@forEach

        usedRemoteAttachmentIds += replacement.id
        obsoletePendingUploads += pendingUpload
        replacementsByLocalId[localAttachment.id] = replacement
    }

    if (replacementsByLocalId.isEmpty()) {
        return PendingLocalAttachmentReconciliationResult(
            cipher = this,
            obsoletePendingUploads = emptyList(),
            replacementsByLocalId = emptyMap(),
        )
    }

    val reconciledAttachments = attachments.mapNotNull { attachment ->
        when (attachment) {
            is BitwardenCipher.Attachment.Local -> {
                replacementsByLocalId[attachment.id]
                    ?: attachment
            }

            is BitwardenCipher.Attachment.Remote -> {
                attachment.takeUnless {
                    attachment.id in usedRemoteAttachmentIds
                }
            }
        }
    }

    return PendingLocalAttachmentReconciliationResult(
        cipher = copy(
            attachments = reconciledAttachments,
        ),
        obsoletePendingUploads = obsoletePendingUploads,
        replacementsByLocalId = replacementsByLocalId,
    )
}
