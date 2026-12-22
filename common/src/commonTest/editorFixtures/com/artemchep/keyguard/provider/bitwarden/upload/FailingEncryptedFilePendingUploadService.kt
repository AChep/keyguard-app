package com.artemchep.keyguard.provider.bitwarden.upload

import kotlinx.io.Source
import kotlin.time.Instant

/**
 * Test staging service whose operations fail unless a test overrides the
 * behavior it expects to exercise.
 */
internal object FailingEncryptedFilePendingUploadService : EncryptedFilePendingUploadService {
    override suspend fun stage(
        accountId: String,
        namespace: String,
        fileId: String,
        sourceUri: String,
        fileKey: ByteArray,
    ): PendingUploadFile = unexpectedCall("stage")

    override suspend fun stage(
        accountId: String,
        namespace: String,
        fileId: String,
        source: Source,
        fileKey: ByteArray,
    ): PendingUploadFile = unexpectedCall("stage")

    override suspend fun readPlaintext(
        pendingUpload: PendingUploadFile,
        fileKey: ByteArray,
    ): ByteArray = unexpectedCall("readPlaintext")

    override suspend fun markUploaded(pendingUpload: PendingUploadFile): Unit = unexpectedCall("markUploaded")

    override suspend fun clearUploadMarker(pendingUpload: PendingUploadFile): Unit = unexpectedCall("clearUploadMarker")

    override suspend fun isUploaded(pendingUpload: PendingUploadFile): Boolean = unexpectedCall("isUploaded")

    override suspend fun delete(pendingUpload: PendingUploadFile): Unit = unexpectedCall("delete")

    override suspend fun sweepOrphans(
        accountId: String,
        namespace: String,
        referencedPaths: Set<String>,
        olderThan: Instant,
    ): Unit = unexpectedCall("sweepOrphans")

    private fun unexpectedCall(operation: String): Nothing = error("Unexpected pending-upload staging call: $operation")
}
