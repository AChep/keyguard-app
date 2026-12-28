package com.artemchep.keyguard.provider.bitwarden.upload.impl

import com.artemchep.keyguard.provider.bitwarden.upload.EncryptedFilePendingUploadService
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadContent
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadCoordinator
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadFile
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadRef
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadScope
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadTarget
import com.artemchep.keyguard.provider.bitwarden.upload.deleteBestEffort
import kotlin.time.Instant
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.io.Source

class PendingUploadCoordinatorImpl(
    private val encryptedFilePendingUploadService: EncryptedFilePendingUploadService,
) : PendingUploadCoordinator {
    override suspend fun content(
        upload: PendingUploadFile,
        scope: PendingUploadScope,
    ): PendingUploadContent = encryptedFilePendingUploadService.content(upload, scope)

    override suspend fun stage(
        target: PendingUploadTarget,
        sourceUri: String,
        fileKey: ByteArray,
    ): PendingUploadFile = encryptedFilePendingUploadService.stage(
        scope = target.scope,
        fileId = target.fileId,
        sourceUri = sourceUri,
        fileKey = fileKey,
    )

    override suspend fun stage(
        target: PendingUploadTarget,
        source: Source,
        fileKey: ByteArray,
    ): PendingUploadFile = encryptedFilePendingUploadService.stage(
        scope = target.scope,
        fileId = target.fileId,
        source = source,
        fileKey = fileKey,
    )

    override suspend fun readPlaintext(
        pendingUpload: PendingUploadFile,
        fileKey: ByteArray,
    ): ByteArray = encryptedFilePendingUploadService.readPlaintext(
        pendingUpload = pendingUpload,
        fileKey = fileKey,
    )

    override suspend fun delete(
        pendingUpload: PendingUploadFile,
    ) = encryptedFilePendingUploadService.delete(pendingUpload)

    override suspend fun markUploaded(
        pendingUpload: PendingUploadFile,
    ) = encryptedFilePendingUploadService.markUploaded(pendingUpload)

    override suspend fun clearUploadMarker(pendingUpload: PendingUploadFile) =
        encryptedFilePendingUploadService.clearUploadMarker(pendingUpload)

    override suspend fun isUploaded(
        pendingUpload: PendingUploadFile,
    ) = encryptedFilePendingUploadService.isUploaded(pendingUpload)

    override suspend fun sweepOrphans(
        scope: PendingUploadScope,
        references: Set<PendingUploadRef>,
        olderThan: Instant,
    ) = encryptedFilePendingUploadService.sweepOrphans(
        scope = scope,
        references = references,
        olderThan = olderThan,
    )

    override suspend fun <T> persist(
        createdPendingUploads: Collection<PendingUploadFile>,
        removedPendingUploads: Collection<PendingUploadFile>,
        block: suspend () -> T,
    ): T = try {
        block().also {
            deleteBestEffort(removedPendingUploads)
        }
    } catch (e: Throwable) {
        // Also when cancelled: the block failed, so nothing saved points at the files.
        withContext(NonCancellable) {
            deleteBestEffort(createdPendingUploads)
        }
        throw e
    }
}
