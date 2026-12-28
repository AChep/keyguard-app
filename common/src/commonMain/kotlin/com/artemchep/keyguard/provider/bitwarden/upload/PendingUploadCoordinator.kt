package com.artemchep.keyguard.provider.bitwarden.upload

import kotlinx.io.Source
import kotlin.time.Instant

/**
 * Coordinates the lifecycle of encrypted local files that must survive until a
 * later provider sync.
 *
 * A selected source file is staged immediately, before the local cipher/send
 * model is written. Staging encrypts the source bytes with the raw upload
 * encryption key and stores the resulting ciphertext in a deterministic local path
 * derived from [PendingUploadTarget]. The returned [PendingUploadFile] is then
 * embedded into the local model so sync can process it later. Bitwarden can
 * upload the ciphertext directly, while providers such as KeePass can
 * authenticate and decrypt it through [readPlaintext].
 *
 * Call [persist] around the database write that stores the model containing the
 * new pending uploads. If the write fails, [persist] removes newly staged files.
 * If the write succeeds, [persist] removes old staged files that are no longer
 * referenced by the saved model.
 *
 * Example:
 * ```
 * val pendingUpload = pendingUploadCoordinator.stage(
 *     target = PendingUploadTarget.CipherAttachment(
 *         accountId = cipher.accountId,
 *         cipherId = cipher.cipherId,
 *         attachmentId = attachment.id,
 *     ),
 *     sourceUri = attachment.uri.toString(),
 *     fileKey = fileKey,
 * )
 *
 * val updatedCipher = cipher.copy(
 *     attachments = cipher.attachments.add(
 *         attachment.copy(pendingUpload = pendingUpload),
 *     ),
 * )
 *
 * pendingUploadCoordinator.persist(
 *     createdPendingUploads = listOf(pendingUpload),
 *     removedPendingUploads = obsoletePendingUploads,
 * ) {
 *     dao.transaction {
 *         dao.insert(data = updatedCipher)
 *     }
 * }
 * ```
 *
 * @see PendingUploadTarget
 * @see PendingUploadFile
 */
interface PendingUploadCoordinator {
    suspend fun content(
        upload: PendingUploadFile,
        scope: PendingUploadScope,
    ): PendingUploadContent

    /**
     * Encrypts [sourceUri] into a local pending-upload file for [target].
     *
     * The caller remains responsible for saving the returned
     * [PendingUploadFile] into the local cipher/send model and for wrapping
     * that save in [persist].
     *
     * Example:
     * ```
     * val pendingUpload = pendingUploadCoordinator.stage(
     *     target = PendingUploadTarget.SendFile(
     *         accountId = send.accountId,
     *         sendId = send.sendId,
     *     ),
     *     sourceUri = selectedFileUri.toString(),
     *     fileKey = fileKey,
     * )
     * ```
     *
     * @param target Stable local destination for the staged encrypted file.
     * @param sourceUri URI of the plain source file selected by the user. This
     * can be a `content:` URI on Android or a `file:` URI on desktop.
     * @param fileKey Caller-owned, ephemeral raw key used to encrypt the staged
     * bytes. Cipher attachments pass their attachment key; Send files pass the
     * derived Send item key. Implementations must not retain or use this mutable
     * array after the call returns.
     */
    suspend fun stage(
        target: PendingUploadTarget,
        sourceUri: String,
        fileKey: ByteArray,
    ): PendingUploadFile

    /**
     * Stages caller-owned plaintext without creating a temporary plaintext file.
     *
     * Use this instead of [stage] with a `sourceUri` when the bytes already
     * exist as a stream, such as an attachment read out of another vault.
     *
     * @param target Stable local destination for the staged encrypted file.
     * @param source Borrowed plaintext stream. The caller keeps ownership and
     * remains responsible for closing it.
     * @param fileKey Caller-owned, ephemeral raw key used to encrypt the staged
     * bytes. Implementations must not retain or use this mutable array after the
     * call returns.
     */
    suspend fun stage(
        target: PendingUploadTarget,
        source: Source,
        fileKey: ByteArray,
    ): PendingUploadFile

    /**
     * Authenticates and decrypts a staged file for a provider that needs the
     * original bytes during sync, such as a KeePass KDBX attachment write.
     *
     * [fileKey] is caller-owned, ephemeral key material. Implementations must
     * not retain or use this mutable array after the call returns.
     */
    suspend fun readPlaintext(
        pendingUpload: PendingUploadFile,
        fileKey: ByteArray,
    ): ByteArray = throw UnsupportedOperationException(
        "Reading pending uploads is not supported on this platform.",
    )

    /**
     * Deletes a staged upload file and its upload-completion marker.
     *
     * Deletion is best-effort in the default coordinator implementation when it
     * is called from [persist], but direct callers can use this method when they
     * intentionally discard a pending upload outside that flow.
     *
     * Example:
     * ```
     * send.file?.pendingUpload?.let { pendingUpload ->
     *     pendingUploadCoordinator.delete(pendingUpload)
     * }
     * ```
     */
    suspend fun delete(
        pendingUpload: PendingUploadFile,
    )

    suspend fun markUploaded(
        pendingUpload: PendingUploadFile,
    )

    /** Invalidates a previous upload without deleting the encrypted staged file. */
    suspend fun clearUploadMarker(pendingUpload: PendingUploadFile)

    suspend fun isUploaded(
        pendingUpload: PendingUploadFile,
    ): Boolean

    /**
     * Removes stale staged-file artifacts that are no longer referenced by
     * committed local state.
     *
     * The caller must supply references for exactly one [scope]. Recent
     * artifacts are retained to protect the interval between staging a file
     * and committing its metadata.
     */
    suspend fun sweepOrphans(
        scope: PendingUploadScope,
        references: Set<PendingUploadRef>,
        olderThan: Instant,
    )

    /**
     * Runs [block] as the persistence boundary for staged upload metadata.
     *
     * Use this around the database transaction that stores local models
     * containing [createdPendingUploads] and no longer referencing
     * [removedPendingUploads].
     *
     * Cleanup rules:
     *
     * - If [block] succeeds, [removedPendingUploads] are deleted because the new
     *   local state no longer points at them.
     * - If [block] fails, [createdPendingUploads] are deleted because no durable
     *   local state points at them.
     *
     * Example:
     * ```
     * pendingUploadCoordinator.persist(
     *     createdPendingUploads = prepared.createdPendingUploads,
     *     removedPendingUploads = prepared.removedPendingUploads,
     * ) {
     *     dao.transaction {
     *         dao.insert(data = prepared.cipher)
     *     }
     * }
     * ```
     */
    suspend fun <T> persist(
        createdPendingUploads: Collection<PendingUploadFile>,
        removedPendingUploads: Collection<PendingUploadFile> = emptyList(),
        block: suspend () -> T,
    ): T
}
