package com.artemchep.keyguard.provider.bitwarden.upload

import kotlin.time.Instant
import kotlinx.io.Source

/**
 * Test coordinator whose operations fail unless a test overrides the behavior
 * it expects to exercise.
 */
internal object FailingPendingUploadCoordinator : PendingUploadCoordinator {
    override suspend fun content(
        upload: PendingUploadFile,
        scope: PendingUploadScope,
    ): PendingUploadContent = error("Unexpected content request")

    override suspend fun stage(
        target: PendingUploadTarget,
        sourceUri: String,
        fileKey: ByteArray,
    ): PendingUploadFile = unexpectedCall("stage")

    override suspend fun stage(
        target: PendingUploadTarget,
        source: Source,
        fileKey: ByteArray,
    ): PendingUploadFile = unexpectedCall("stage")

    override suspend fun readPlaintext(
        pendingUpload: PendingUploadFile,
        fileKey: ByteArray,
    ): ByteArray = unexpectedCall("readPlaintext")

    override suspend fun delete(
        pendingUpload: PendingUploadFile,
    ): Unit = unexpectedCall("delete")

    override suspend fun markUploaded(
        pendingUpload: PendingUploadFile,
    ): Unit = unexpectedCall("markUploaded")

    override suspend fun clearUploadMarker(pendingUpload: PendingUploadFile): Unit = unexpectedCall("clearUploadMarker")

    override suspend fun isUploaded(
        pendingUpload: PendingUploadFile,
    ): Boolean = unexpectedCall("isUploaded")

    override suspend fun sweepOrphans(
        scope: PendingUploadScope,
        references: Set<PendingUploadRef>,
        olderThan: Instant,
    ): Unit = unexpectedCall("sweepOrphans")

    override suspend fun <T> persist(
        createdPendingUploads: Collection<PendingUploadFile>,
        removedPendingUploads: Collection<PendingUploadFile>,
        block: suspend () -> T,
    ): T = unexpectedCall("persist")

    private fun unexpectedCall(
        operation: String,
    ): Nothing = error("Unexpected pending-upload coordinator call: $operation")
}
