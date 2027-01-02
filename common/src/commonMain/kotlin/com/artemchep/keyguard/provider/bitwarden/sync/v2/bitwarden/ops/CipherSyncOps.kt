package com.artemchep.keyguard.provider.bitwarden.sync.v2.bitwarden.ops

import com.artemchep.keyguard.common.exception.HttpException
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.io.throwIfCancellation
import com.artemchep.keyguard.common.io.throwIfFatalOrCancellation
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.crypto.GpgCertificateMaterialReconciler
import com.artemchep.keyguard.common.service.crypto.GpgKeyMetadataResolver
import com.artemchep.keyguard.common.service.logging.LogLevel
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.usecase.GetPasswordStrength
import com.artemchep.keyguard.common.util.causeChain
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.core.store.bitwarden.hasPendingAttachmentMutations
import com.artemchep.keyguard.core.store.bitwarden.mergePendingAttachmentRemoteIdsFrom
import com.artemchep.keyguard.core.store.bitwarden.pendingAttachmentUploads
import com.artemchep.keyguard.core.store.bitwarden.pendingLocalAttachments
import com.artemchep.keyguard.core.store.bitwarden.pendingRemoteAttachmentDeletionIds
import com.artemchep.keyguard.core.store.bitwarden.reconcilePendingLocalAttachments
import com.artemchep.keyguard.core.store.bitwarden.withPendingAttachmentRemoteId
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.platform.recordException
import com.artemchep.keyguard.provider.bitwarden.ServerEnv
import com.artemchep.keyguard.provider.bitwarden.api.builder.ServerEnvApi
import com.artemchep.keyguard.provider.bitwarden.api.builder.uploadCipherAttachment
import com.artemchep.keyguard.provider.bitwarden.api.builder.create
import com.artemchep.keyguard.provider.bitwarden.api.builder.delete
import com.artemchep.keyguard.provider.bitwarden.api.builder.get
import com.artemchep.keyguard.provider.bitwarden.api.builder.post
import com.artemchep.keyguard.provider.bitwarden.api.builder.postV2
import com.artemchep.keyguard.provider.bitwarden.api.builder.put
import com.artemchep.keyguard.provider.bitwarden.api.builder.renew
import com.artemchep.keyguard.provider.bitwarden.api.builder.restore
import com.artemchep.keyguard.provider.bitwarden.api.builder.trash
import com.artemchep.keyguard.provider.bitwarden.api.builder.unarchive
import com.artemchep.keyguard.provider.bitwarden.api.merge
import com.artemchep.keyguard.provider.bitwarden.codec.CipherContentMissingException
import com.artemchep.keyguard.provider.bitwarden.codec.CipherCodec
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenAccountCrypto
import com.artemchep.keyguard.provider.bitwarden.entity.CipherAttachmentUploadEntity
import com.artemchep.keyguard.provider.bitwarden.entity.CipherEntity
import com.artemchep.keyguard.provider.bitwarden.entity.FolderEntity
import com.artemchep.keyguard.provider.bitwarden.entity.request.CipherAttachmentCreateRequest
import com.artemchep.keyguard.provider.bitwarden.entity.request.CipherDeleteRequest
import com.artemchep.keyguard.provider.bitwarden.entity.request.CipherRestoreRequest
import com.artemchep.keyguard.provider.bitwarden.entity.request.CipherUpdate
import com.artemchep.keyguard.provider.bitwarden.entity.request.CipherUnarchiveRequest
import com.artemchep.keyguard.provider.bitwarden.sync.v2.CipherConflictResolution
import com.artemchep.keyguard.provider.bitwarden.sync.v2.bitwarden.BitwardenSyncDiagnostics
import com.artemchep.keyguard.provider.bitwarden.sync.v2.bitwarden.hasHttpStatusCode
import com.artemchep.keyguard.provider.bitwarden.sync.v2.core.SyncDiffer
import com.artemchep.keyguard.provider.bitwarden.sync.v2.pipeline.BulkRemoteOps
import com.artemchep.keyguard.provider.bitwarden.sync.v2.pipeline.EntitySyncOps
import com.artemchep.keyguard.provider.bitwarden.sync.v2.pipeline.LocalUpdateEntry
import com.artemchep.keyguard.provider.bitwarden.sync.v2.pipeline.LocalUpdateResult
import com.artemchep.keyguard.provider.bitwarden.sync.v2.pipeline.RemoteWriteOutcome
import com.artemchep.keyguard.provider.bitwarden.sync.v2.pipeline.writeIfCurrent
import com.artemchep.keyguard.provider.bitwarden.sync.v2.resolveCipherConflict
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadCoordinator
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadFile
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadScope
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadTarget
import com.artemchep.keyguard.provider.bitwarden.upload.deleteBestEffort
import com.artemchep.keyguard.provider.bitwarden.upload.deleteObsoletePendingUploads
import com.artemchep.keyguard.provider.bitwarden.transport.BitwardenHttpClientProvider
import com.artemchep.keyguard.provider.bitwarden.transport.clientForUrl
import io.ktor.client.HttpClient
import io.ktor.client.call.NoTransformationFoundException
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Sync operations for Bitwarden ciphers.
 *
 * Ciphers are the most complex entity type: they support
 * **dual-key crypto** (per-item key + org/user key),
 * **three-way merge** via [resolveCipherConflict],
 * and **bulk server operations** ([BulkRemoteOps]).
 *
 * **Push flow** for modifications (restore → PUT → unarchive → trash → GET):
 * 1. If the cipher was trashed, restore it first.
 * 2. If data changed, PUT the updated cipher.
 * 3. If the cipher should be unarchived, unarchive it.
 * 4. If the cipher should be trashed, trash it.
 * 5. Final GET to refresh local state.
 *
 * **Push flow** for creations (POST → attachments → trash → GET): the
 * create calls ignore the trash state, so a cipher created as trashed, e.g.
 * by an import, is trashed once its attachments are uploaded.
 *
 * Intermediate server responses are captured as [partialRemoteLocal]
 * so that metadata can be preserved even if a later step fails.
 *
 * **Bulk operations** separate soft-delete (trash) from hard-delete
 * based on [BitwardenService.deleted] and use [CipherDeleteRequest]
 * / [CipherRestoreRequest] request models.
 *
 * @param encryptedFor the Bitwarden profile ID used for the
 *   `encryptedFor` field in cipher create/update requests.
 * @param remoteToLocalFolders maps remote folder IDs to local IDs.
 * @param localToRemoteFolders maps local folder IDs to remote IDs.
 * @param serverFolders the folder list from the sync response,
 *   used to verify folder existence during decoding.
 */
class CipherSyncOps(
    private val accountId: String,
    private val db: Database,
    crypto: BitwardenAccountCrypto,
    private val cryptoGenerator: CryptoGenerator,
    private val getPasswordStrength: GetPasswordStrength,
    private val logRepository: LogRepository,
    private val httpClient: HttpClient,
    private val httpClientProvider: BitwardenHttpClientProvider = BitwardenHttpClientProvider { httpClient },
    private val env: ServerEnv,
    private val token: String,
    private val ciphersApi: ServerEnvApi.Ciphers,
    private val encryptedFor: String,
    private val remoteToLocalFolders: Map<String, String>,
    private val localToRemoteFolders: Map<String, String?>,
    private val serverFolders: List<FolderEntity>,
    private val pendingUploadCoordinator: PendingUploadCoordinator,
    private val diagnostics: BitwardenSyncDiagnostics = BitwardenSyncDiagnostics.NoOp,
    private val gpgCertificateMaterialReconciler: GpgCertificateMaterialReconciler,
    private val gpgKeyMetadataResolver: GpgKeyMetadataResolver? = null,
) : EntitySyncOps<BitwardenCipher, CipherEntity>,
    BulkRemoteOps<BitwardenCipher> {
    companion object {
        private const val TAG = "CipherSyncOps"
    }

    private val pendingUploadScope = PendingUploadScope(accountId, PendingUploadTarget.CipherAttachment.NAMESPACE)

    private val codec = CipherCodec(
        crypto = crypto,
        cryptoGenerator = cryptoGenerator,
    )

    override suspend fun readLocal(localId: String): BitwardenCipher? =
        db.cipherQueries
            .getByCipherId(cipherId = localId)
            .executeAsOneOrNull()
            ?.data_

    override suspend fun insertOrUpdateLocally(entries: List<Pair<CipherEntity, BitwardenCipher?>>) {
        val now = Clock.System.now()
        val decoded =
            entries.map { (server, local) ->
                decodeServerCipherOrFallback(
                    server = server,
                    local = local,
                    now = now,
                )
            }
        saveCiphersLocally(decoded)
    }

    override suspend fun updateLocally(
        entries: List<LocalUpdateEntry<CipherEntity, BitwardenCipher>>,
    ): LocalUpdateResult {
        val now = Clock.System.now()
        val decoded =
            entries.map { entry ->
                entry to decodeServerCipherOrFallback(
                    server = entry.server,
                    local = entry.initialLocal,
                    now = now,
                )
            }
        return updateCiphersLocally(decoded)
    }

    private suspend fun decodeServerCipherOrFallback(
        server: CipherEntity,
        local: BitwardenCipher?,
        now: Instant,
    ): BitwardenCipher =
        decodeRemoteOrFallback(
            decode = {
                decodeServerCipher(server, local)
            },
            fallback = { e ->
                recordCipherDecodeFailure(
                    server = server,
                    error = e,
                    isMerge = false,
                )
                val service = server.toDecodingFailedService(now, e)
                val model =
                    local?.copy(service = service)
                        ?: unsupportedCipher(
                            server = server,
                            service = service,
                        )
                merge(
                    remote = model,
                    local = local,
                    getPasswordStrength = getPasswordStrength,
                    gpgKeyMetadataResolver = gpgKeyMetadataResolver,
                )
            },
        )

    private fun CipherEntity.toDecodingFailedService(
        now: Instant,
        error: Throwable,
    ) = createDecodingFailedService(
        now = now,
        remoteId = id,
        revisionDate = revisionDate,
        deletedDate = deletedDate,
        code = if (error is CipherContentMissingException) {
            BitwardenService.Error.CODE_CONTENT_MISSING
        } else {
            BitwardenService.Error.CODE_DECODING_FAILED
        },
    )

    private fun unsupportedCipher(
        server: CipherEntity,
        service: BitwardenService,
    ): BitwardenCipher =
        BitwardenCipher(
            accountId = accountId,
            cipherId = cryptoGenerator.uuid(),
            folderId = server.folderId?.let { remoteToLocalFolders[it] },
            organizationId = server.organizationId,
            revisionDate = server.revisionDate,
            archivedDate = server.archivedDate,
            deletedDate = server.deletedDate,
            service = service,
            name = "⚠️ Unsupported Item",
            notes = null,
            favorite = false,
            reprompt = BitwardenCipher.RepromptType.None,
            type = BitwardenCipher.Type.Card,
        )

    private fun recordCipherDecodeFailure(
        server: CipherEntity,
        error: Throwable,
        isMerge: Boolean,
    ) {
        val logObj = mapOf("name" to server.name?.take(2))
        val message =
            if (isMerge) {
                "Failed to decrypt a cipher during merge. Structure: $logObj"
            } else {
                "Failed to decrypt a cipher. Structure: $logObj"
        }
        val logE =
            DecodeVaultException(
                message = message,
                e = error,
            )
        recordException(logE)
    }

    private fun updateCiphersLocally(
        decoded: List<Pair<LocalUpdateEntry<CipherEntity, BitwardenCipher>, BitwardenCipher>>,
    ): LocalUpdateResult {
        var applied = 0
        var skipped = 0
        db.cipherQueries.transaction {
            decoded.forEach { (entry, cipher) ->
                val current =
                    db.cipherQueries
                        .getByCipherId(cipherId = entry.localId)
                        .executeAsOneOrNull()
                        ?.data_
                if (entry.writeIfCurrent(current) { insertCipher(cipher) }) {
                    applied++
                } else {
                    skipped++
                }
            }
        }
        return LocalUpdateResult(
            applied = applied,
            skipped = skipped,
        )
    }

    private fun saveCiphersLocally(ciphers: List<BitwardenCipher>) {
        db.cipherQueries.transaction {
            ciphers.forEach(::insertCipher)
        }
    }

    private fun insertCipher(cipher: BitwardenCipher) {
        db.cipherQueries.insert(
            cipherId = cipher.cipherId,
            accountId = cipher.accountId,
            folderId = cipher.folderId,
            data = cipher,
            updatedAt = cipher.revisionDate,
        )
    }

    override suspend fun deleteLocally(localIds: List<String>) {
        val pendingUploadsToDelete = mutableListOf<PendingUploadFile>()
        db.cipherQueries.transaction {
            localIds.forEach { cipherId ->
                val cipher =
                    db.cipherQueries
                        .getByCipherId(cipherId = cipherId)
                        .executeAsOneOrNull()
                        ?.data_
                if (cipher != null) {
                    pendingUploadsToDelete += cipher.pendingAttachmentUploads()
                }
                db.cipherQueries.deleteByCipherId(
                    cipherId = cipherId,
                )
            }
        }
        pendingUploadCoordinator.deleteBestEffort(pendingUploadsToDelete)
    }

    override suspend fun saveLocal(
        local: BitwardenCipher,
        previousLocal: BitwardenCipher?,
    ) {
        saveCipherLocally(local)
        deleteObsoletePendingUploadsAfterSave(
            previous = previousLocal,
            saved = local,
        )
    }

    override suspend fun pushToServer(
        local: BitwardenCipher,
        server: CipherEntity?,
        force: Boolean,
    ): RemoteWriteOutcome<BitwardenCipher> {
        val now = Clock.System.now()
        var partialRemoteLocal: BitwardenCipher? = null
        val update =
            try {
                local.withUploadedAttachmentRenames(server).toCipherUpdate(server)
            } catch (e: Throwable) {
                e.throwIfFatalOrCancellation()
                return RemoteWriteOutcome.Failure(partialRemoteLocal, e)
            }
        val cipherResponse =
            try {
                pushCipherUpdate(
                    update = update,
                    local = local,
                    server = server,
                    force = force,
                    updatePartialRemoteLocal = { partialRemoteLocal = it },
                )
            } catch (e: Throwable) {
                e.throwIfFatalOrCancellation()
                return RemoteWriteOutcome.Failure(partialRemoteLocal, e)
            }

        var decodedResponse =
            try {
                decodeServerCipherForPush(
                    server = cipherResponse,
                    local = local,
                )
            } catch (e: Throwable) {
                e.throwIfFatalOrCancellation()
                val partial =
                    partialRemoteLocal
                        ?: buildDecodeFailurePartial(
                            now = now,
                            server = cipherResponse,
                            local = local,
                            error = e,
                        )
                return RemoteWriteOutcome.Failure(partial, e)
            }
        partialRemoteLocal = decodedResponse
        try {
            decodedResponse = syncPendingAttachmentMutations(
                local = decodedResponse,
                updatePartialRemoteLocal = { partialRemoteLocal = it },
            )
            decodedResponse = trashCreatedCipher(
                update = update,
                local = decodedResponse,
            )
        } catch (e: Throwable) {
            e.throwIfFatalOrCancellation()
            return RemoteWriteOutcome.Failure(partialRemoteLocal, e)
        }
        return RemoteWriteOutcome.Upsert(decodedResponse)
    }

    // A rename made during upload can still be on a pending local attachment.
    // Only remote attachments are included in a cipher update.
    private suspend fun BitwardenCipher.withUploadedAttachmentRenames(server: CipherEntity?): BitwardenCipher {
        val pending = pendingLocalAttachments()
        if (pending.isEmpty()) return this
        val remoteById = remoteEntity?.attachments.orEmpty().associateBy { it.id }
        // Cancellation after upload can leave the saved snapshot one slot behind.
        val latestById by lazy(LazyThreadSafetyMode.NONE) {
            server?.takeUnless { it.attachments.isNullOrEmpty() }
                ?.let { decodeServerCipherRaw(it, cipherId) }
                ?.attachments.orEmpty()
                .associateBy { it.id }
        }
        val renamed = pending.mapNotNull { attachment ->
            val upload = attachment.pendingUpload ?: return@mapNotNull null
            val id = upload.remoteId ?: return@mapNotNull null
            if (!pendingUploadCoordinator.isUploaded(upload)) return@mapNotNull null
            val remote = (remoteById[id] ?: latestById[id]) as? BitwardenCipher.Attachment.Remote
                ?: return@mapNotNull null
            if (remote.fileName == attachment.fileName || remote.keyBase64 != attachment.keyBase64) {
                return@mapNotNull null
            }
            remote.copy(fileName = attachment.fileName)
        }
        return if (renamed.isEmpty()) {
            this
        } else {
            val renamedIds = renamed.mapTo(mutableSetOf()) { it.id }
            copy(attachments = attachments.filterNot { it.id in renamedIds } + renamed)
        }
    }

    private fun BitwardenCipher.toCipherUpdate(server: CipherEntity?): CipherUpdate =
        codec.encode(
            cipher = this,
            server = server,
            folders = localToRemoteFolders,
            encryptedFor = this@CipherSyncOps.encryptedFor,
        )

    private suspend fun pushCipherUpdate(
        update: CipherUpdate,
        local: BitwardenCipher,
        server: CipherEntity?,
        force: Boolean,
        updatePartialRemoteLocal: (BitwardenCipher) -> Unit,
    ): CipherEntity =
        when (update) {
            is CipherUpdate.Modify ->
                pushModifiedCipher(
                    update = update,
                    local = local,
                    server = server,
                    force = force,
                    updatePartialRemoteLocal = updatePartialRemoteLocal,
                )

            is CipherUpdate.Create ->
                createUserCipher(update)

            is CipherUpdate.CreateInOrg ->
                createOrganizationCipher(update)
        }

    private suspend fun pushModifiedCipher(
        update: CipherUpdate.Modify,
        local: BitwardenCipher,
        server: CipherEntity?,
        force: Boolean,
        updatePartialRemoteLocal: (BitwardenCipher) -> Unit,
    ): CipherEntity {
        val cipherApi = ciphersApi.focus(update.cipherId)
        var cipherRequest = update.cipherRequest

        suspend fun handleIntermediateResponse(cipherEntity: CipherEntity) {
            cipherRequest =
                update.cipherRequest.copy(
                    lastKnownRevisionDate = cipherEntity.revisionDate,
                )
            updatePartialRemoteLocal(
                decodeServerCipherForPush(
                    server = cipherEntity,
                    local = local,
                ),
            )
        }

        val isTrashed = update.source.deletedDate != null
        val wasTrashed = update.source.service.remote?.deletedDate != null
        val shouldUnarchive = server?.archivedDate != null && update.source.archivedDate == null
        val hasChanged = update.hasChanged(force)
        if (isTrashed == wasTrashed && !shouldUnarchive && !hasChanged) {
            return getCipher(cipherApi)
        }

        if (wasTrashed) {
            val restoredCipher =
                cipherApi.restore(
                    httpClient = httpClient,
                    env = env,
                    token = token,
                    cipherRequest = cipherRequest,
                )
            handleIntermediateResponse(restoredCipher)
        }

        val putCipher =
            if (hasChanged) {
                cipherApi.put(
                    httpClient = httpClient,
                    env = env,
                    token = token,
                    body = cipherRequest,
                )
            } else {
                null
            }

        if (putCipher != null && (shouldUnarchive || isTrashed)) {
            handleIntermediateResponse(putCipher)
        }
        if (shouldUnarchive) {
            ciphersApi.unarchive(
                httpClient = httpClient,
                env = env,
                token = token,
                body = CipherUnarchiveRequest(ids = listOf(update.cipherId)),
            )
        }
        if (isTrashed) {
            trashCipher(cipherApi)
        }
        return getCipher(cipherApi)
    }

    private fun CipherUpdate.Modify.hasChanged(force: Boolean): Boolean =
        source.service.remote?.revisionDate != source.revisionDate || force

    private suspend fun getCipher(cipherApi: ServerEnvApi.Ciphers.Cipher): CipherEntity =
        cipherApi.get(
            httpClient = httpClient,
            env = env,
            token = token,
        )

    private suspend fun trashCipher(cipherApi: ServerEnvApi.Ciphers.Cipher) {
        try {
            cipherApi.trash(
                httpClient = httpClient,
                env = env,
                token = token,
            )
        } catch (e: HttpException) {
            if (
                e.statusCode.value !in 200..299 ||
                e.cause !is NoTransformationFoundException
            ) {
                throw e
            }
        }
    }

    /**
     * Moves a cipher just created as trashed to the trash. Runs after its
     * attachments are uploaded, as those of a trashed cipher are not synced.
     * If it fails, the cipher keeps its local trash state and the next sync
     * trashes it the way it trashes any existing cipher.
     */
    private suspend fun trashCreatedCipher(
        update: CipherUpdate,
        local: BitwardenCipher,
    ): BitwardenCipher {
        if (update is CipherUpdate.Modify || update.source.deletedDate == null) {
            return local
        }
        val remoteCipherId =
            requireNotNull(local.service.remote?.id) {
                "Bitwarden cipher id must be available after create."
            }
        val cipherApi = ciphersApi.focus(remoteCipherId)
        trashCipher(cipherApi)
        return decodeServerCipherForPush(
            server = getCipher(cipherApi),
            local = local,
        )
    }

    private suspend fun createUserCipher(update: CipherUpdate.Create): CipherEntity {
        require(update.cipherRequest.organizationId == null) {
            "To create a cipher in the organization, you must use a special API call."
        }
        return ciphersApi.post(
            httpClient = httpClient,
            env = env,
            token = token,
            body = update.cipherRequest,
        )
    }

    private suspend fun createOrganizationCipher(update: CipherUpdate.CreateInOrg): CipherEntity {
        require(update.cipherRequest.cipher.organizationId != null) {
            "To create a cipher in the user's vault, you must use a special API call."
        }
        return ciphersApi.create(
            httpClient = httpClient,
            env = env,
            token = token,
            body = update.cipherRequest,
        )
    }

    private class AttachmentReservation(
        val id: String,
        val response: CipherAttachmentUploadEntity,
        val created: Boolean,
    )

    private suspend fun reserveAttachment(
        attachments: ServerEnvApi.Ciphers.Attachments,
        pendingUpload: PendingUploadFile,
        request: CipherAttachmentCreateRequest,
    ): AttachmentReservation {
        val remoteId = pendingUpload.remoteId
        if (remoteId != null) {
            val renewed = runCatchingNonFatal {
                attachments.focus(remoteId).renew(
                    httpClient = httpClient,
                    env = env,
                    token = token,
                )
            }.getOrElse { e ->
                if (!e.hasHttpStatusCode(HttpStatusCode.NotFound)) throw e
                null
            }
            if (renewed != null) {
                return AttachmentReservation(remoteId, renewed, created = false)
            }
        }

        // Markers are keyed by staged path. An old slot's marker must never
        // make an empty replacement look complete if upload and cleanup fail.
        pendingUploadCoordinator.clearUploadMarker(pendingUpload)
        val response = attachments.postV2(
            httpClient = httpClient,
            env = env,
            token = token,
            body = request,
        )
        return AttachmentReservation(response.requiredAttachmentId, response, created = true)
    }

    private suspend fun syncPendingAttachmentMutations(
        local: BitwardenCipher,
        updatePartialRemoteLocal: (BitwardenCipher) -> Unit,
    ): BitwardenCipher {
        if (local.deletedDate != null || !local.hasPendingAttachmentMutations()) {
            return local
        }

        var currentLocal = local
        val remoteCipherId =
            requireNotNull(currentLocal.service.remote?.id) {
                "Bitwarden cipher id must be available before attachment sync."
            }
        val cipherApi = ciphersApi.focus(remoteCipherId)

        currentLocal.pendingRemoteAttachmentDeletionIds()
            .forEach { attachmentId ->
                diagnostics.cipherAttachmentRemoteDeletionStarted(
                    cipherLocalId = currentLocal.cipherId,
                    cipherRemoteId = remoteCipherId,
                    attachmentRemoteId = attachmentId,
                )
                cipherApi.attachments.delete(
                    httpClient = httpClient,
                    env = env,
                    token = token,
                    id = attachmentId,
                )
                diagnostics.cipherAttachmentRemoteDeletionCompleted(
                    cipherLocalId = currentLocal.cipherId,
                    cipherRemoteId = remoteCipherId,
                    attachmentRemoteId = attachmentId,
                )
                val refreshedResponse =
                    runCatchingNonFatal {
                        cipherApi.get(
                            httpClient = httpClient,
                            env = env,
                            token = token,
                        )
                    }.getOrElse { e ->
                        if (e.hasHttpStatusCode(HttpStatusCode.NotFound)) {
                            return@forEach
                        }
                        throw e
                    }
                currentLocal =
                    decodeServerCipherForPush(
                        server = refreshedResponse,
                        local = currentLocal,
                    )
                updatePartialRemoteLocal(currentLocal)
            }

        val uploadedRemoteAttachmentIdsByLocalId = mutableMapOf<String, String>()
        currentLocal.pendingLocalAttachments()
            .forEach { attachment ->
                val pendingUpload = attachment.pendingUpload
                    ?: return@forEach
                val remoteId = pendingUpload.remoteId
                    ?: return@forEach
                if (pendingUploadCoordinator.isUploaded(pendingUpload)) {
                    uploadedRemoteAttachmentIdsByLocalId[attachment.id] = remoteId
                }
            }
        if (uploadedRemoteAttachmentIdsByLocalId.isNotEmpty()) {
            val remoteAttachments =
                currentLocal.attachments
                    .filterIsInstance<BitwardenCipher.Attachment.Remote>()
            val reconciliation =
                currentLocal.reconcilePendingLocalAttachments(
                    remoteAttachments = remoteAttachments,
                    uploadedRemoteAttachmentIdsByLocalId = uploadedRemoteAttachmentIdsByLocalId,
                )
            currentLocal = reconciliation.cipher
            updatePartialRemoteLocal(currentLocal)
        }

        while (true) {
            val localAttachment =
                currentLocal.pendingLocalAttachments()
                    .firstOrNull()
                    ?: break
            val pendingUpload =
                requireNotNull(localAttachment.pendingUpload) {
                    "A pending local cipher attachment must contain staged upload metadata."
                }
            val content = pendingUploadCoordinator.content(pendingUpload, pendingUploadScope)
            val attachmentCreateRequest =
                codec.encodeAttachment(
                    cipher = currentLocal,
                    attachment = localAttachment,
                )
            val reservation =
                try {
                    diagnostics.cipherAttachmentSlotRequested(
                        cipherLocalId = currentLocal.cipherId,
                        cipherRemoteId = remoteCipherId,
                        attachmentLocalId = localAttachment.id,
                        requestedRemoteId = pendingUpload.remoteId,
                    )
                    reserveAttachment(
                        attachments = cipherApi.attachments,
                        pendingUpload = pendingUpload,
                        request = attachmentCreateRequest,
                    )
                } catch (e: Throwable) {
                    if (e.isNonRetryableCipherAttachmentUploadError()) {
                        currentLocal = currentLocal.withoutPendingLocalAttachmentUpload(localAttachment.id)
                        updatePartialRemoteLocal(currentLocal)
                    }
                    throw e
                }
            try {
                if (reservation.created) {
                    currentLocal = currentLocal.withAttachmentReservation(localAttachment, reservation.id)
                    updatePartialRemoteLocal(currentLocal)
                    // Cancellation bypasses failure persistence. Keep the slot
                    // recoverable even if the server refuses cleanup.
                    saveAttachmentReservation(currentLocal, localAttachment, reservation.id)
                }
                diagnostics.cipherAttachmentSlotReserved(
                    cipherLocalId = currentLocal.cipherId,
                    cipherRemoteId = remoteCipherId,
                    attachmentLocalId = localAttachment.id,
                    attachmentRemoteId = reservation.id,
                )
                diagnostics.cipherAttachmentUploadStarted(
                    cipherLocalId = currentLocal.cipherId,
                    cipherRemoteId = remoteCipherId,
                    attachmentLocalId = localAttachment.id,
                    attachmentRemoteId = reservation.id,
                    encryptedSize = pendingUpload.encryptedSize,
                )
                val target = reservation.response.uploadTarget
                uploadCipherAttachment(
                    httpClient = httpClientProvider.clientForUrl(env, target.resolveUrl(env)),
                    env = env,
                    token = token,
                    target = target,
                    fileName = attachmentCreateRequest.fileName,
                    content = content,
                )
            } catch (e: Throwable) {
                val cleanupSucceeded =
                    if (reservation.created) {
                        withContext(NonCancellable) {
                            // This sync reserved a new remote attachment slot. Always
                            // try to remove it before honoring cancellation so retries
                            // do not accumulate orphaned attachment placeholders.
                            runCatchingNonFatal {
                                cipherApi.attachments.delete(
                                    httpClient = httpClient,
                                    env = env,
                                    token = token,
                                    id = reservation.id,
                                )
                            }
                        }.fold(
                            onSuccess = { true },
                            onFailure = { cleanupError ->
                                cleanupError.hasHttpStatusCode(HttpStatusCode.NotFound)
                            },
                        )
                    } else {
                        true
                    }
                if (e.isNonRetryableCipherAttachmentUploadError() && cleanupSucceeded) {
                    currentLocal = currentLocal.withoutPendingLocalAttachmentUpload(localAttachment.id)
                    updatePartialRemoteLocal(currentLocal)
                }
                diagnostics.cipherAttachmentUploadFailed(
                    cipherLocalId = currentLocal.cipherId,
                    cipherRemoteId = remoteCipherId,
                    attachmentLocalId = localAttachment.id,
                    attachmentRemoteId = reservation.id,
                    cleanupSucceeded = cleanupSucceeded,
                    error = e,
                )
                e.throwIfCancellation()
                coroutineContext.ensureActive()
                throw e
            }

            // The server accepted the bytes. Record completion before any
            // suspending diagnostics and never run failed-upload cleanup again.
            withContext(NonCancellable) {
                pendingUploadCoordinator.markUploaded(pendingUpload.copy(remoteId = reservation.id))
            }
            coroutineContext.ensureActive()
            diagnostics.cipherAttachmentUploadCompleted(
                cipherLocalId = currentLocal.cipherId,
                cipherRemoteId = remoteCipherId,
                attachmentLocalId = localAttachment.id,
                attachmentRemoteId = reservation.id,
            )
            diagnostics.cipherAttachmentMarkedUploaded(
                cipherLocalId = currentLocal.cipherId,
                cipherRemoteId = remoteCipherId,
                attachmentLocalId = localAttachment.id,
                attachmentRemoteId = reservation.id,
            )

            val refreshedResponse =
                runCatchingNonFatal {
                    cipherApi.get(
                        httpClient = httpClient,
                        env = env,
                        token = token,
                    )
                }.getOrElse { e ->
                    reservation.response.cipherResponse
                        ?: reservation.response.cipherMiniResponse
                        ?: throw e
                }
            val refreshedRemote =
                decodeServerCipherRawForPush(
                    server = refreshedResponse,
                    local = currentLocal,
                )
            val reconciliation =
                currentLocal.reconcilePendingLocalAttachments(
                    remoteAttachments =
                        refreshedRemote.attachments
                            .filterIsInstance<BitwardenCipher.Attachment.Remote>(),
                    uploadedRemoteAttachmentIdsByLocalId = mapOf(localAttachment.id to reservation.id),
                )
            requireNotNull(reconciliation.replacementsByLocalId[localAttachment.id]) {
                "Failed to locate the uploaded cipher attachment on remote."
            }
            diagnostics.cipherAttachmentReconciled(
                cipherLocalId = currentLocal.cipherId,
                cipherRemoteId = remoteCipherId,
                attachmentLocalId = localAttachment.id,
                attachmentRemoteId = reservation.id,
            )
            currentLocal =
                merge(
                    remote = refreshedRemote,
                    local = reconciliation.cipher,
                    getPasswordStrength = getPasswordStrength,
                    gpgKeyMetadataResolver = gpgKeyMetadataResolver,
                )
            updatePartialRemoteLocal(currentLocal)
        }

        return currentLocal
    }

    override suspend fun deleteOnServer(
        local: BitwardenCipher,
        serverId: String,
    ): RemoteWriteOutcome<BitwardenCipher> {
        ciphersApi.focus(serverId).delete(
            httpClient = httpClient,
            env = env,
            token = token,
        )
        return RemoteWriteOutcome.DeleteLocal
    }

    override suspend fun mergeConflict(
        local: BitwardenCipher,
        server: CipherEntity,
    ): RemoteWriteOutcome<BitwardenCipher> {
        val now = Clock.System.now()

        diagnostics.cipherMergeStarted(
            localId = local.cipherId,
            remoteId = server.id,
            remoteRevisionDate = server.revisionDate,
            localRevisionDate = local.revisionDate,
            localRemoteRevisionDate = local.service.remote?.revisionDate,
        )

        val remoteDecoded =
            try {
                decodeServerCipher(server, local)
            } catch (e: Throwable) {
                e.throwIfFatalOrCancellation()
                recordCipherDecodeFailure(
                    server = server,
                    error = e,
                    isMerge = true,
                )

                // If the remote cipher cannot be decoded during conflict
                // resolution, preserve the local cipher content and only
                // replace sync metadata with a decode-failure marker for the
                // remote revision.
                val service = server.toDecodingFailedService(now, e)
                val fallback = local.copy(service = service)
                val fallbackMerged = merge(
                    remote = fallback,
                    local = local,
                    getPasswordStrength = getPasswordStrength,
                    gpgKeyMetadataResolver = gpgKeyMetadataResolver,
                )
                return RemoteWriteOutcome.Upsert(fallbackMerged)
            }

        val resolution = resolveCipherConflict(
            base = local.remoteEntity,
            local = local,
            remote = remoteDecoded,
            at = now,
            preserveDisplacedSecretsInPasswordHistory = true,
            gpgCertificateMaterialReconciler = gpgCertificateMaterialReconciler,
            gpgKeyMetadataResolver = gpgKeyMetadataResolver,
        )
        when (resolution.mode) {
            CipherConflictResolution.Mode.ThreeWay -> {
                diagnostics.cipherMergeSucceeded(
                    localId = local.cipherId,
                    remoteId = remoteDecoded.cipherId,
                )
            }

            CipherConflictResolution.Mode.RemoteFallback -> {
                diagnostics.cipherMergeFallback(
                    localId = local.cipherId,
                    remoteId = remoteDecoded.cipherId,
                )
            }
        }
        if (!resolution.requiresRemoteWrite) {
            return RemoteWriteOutcome.Upsert(resolution.cipher)
        }
        return pushToServer(
            local = resolution.cipher,
            server = server,
            // Remote fallback can require publishing reconciled material without
            // changing the remote revision used by the normal write detector.
            force = true,
        )
    }

    // ---------------------------------------------------------------
    // Bulk remote operations
    // ---------------------------------------------------------------

    /**
     * Bulk-deletes ciphers on the server. Separates entries into
     * soft-delete (trash) and hard-delete based on [BitwardenService.deleted],
     * then issues the appropriate bulk API call for each group.
     */
    override suspend fun bulkDeleteOnServer(entries: List<Pair<BitwardenCipher, String>>) {
        val softDeleteIds = mutableListOf<String>()
        val hardDeleteIds = mutableListOf<String>()
        for ((local, serverId) in entries) {
            val isLocallyDeleted = local.service.deleted
            if (isLocallyDeleted) {
                hardDeleteIds.add(serverId)
            } else {
                softDeleteIds.add(serverId)
            }
        }
        if (softDeleteIds.isNotEmpty()) {
            ciphersApi.trash(
                httpClient = httpClient,
                env = env,
                token = token,
                body = CipherDeleteRequest(ids = softDeleteIds),
            )
        }
        if (hardDeleteIds.isNotEmpty()) {
            ciphersApi.delete(
                httpClient = httpClient,
                env = env,
                token = token,
                body = CipherDeleteRequest(ids = hardDeleteIds),
            )
        }
    }

    /** Restores previously trashed ciphers on the server in bulk. */
    override suspend fun bulkRestoreOnServer(serverIds: List<String>) {
        ciphersApi.restore(
            httpClient = httpClient,
            env = env,
            token = token,
            body = CipherRestoreRequest(ids = serverIds),
        )
    }

    /** Moves ciphers to the server trash in bulk. */
    override suspend fun bulkTrashOnServer(serverIds: List<String>) {
        ciphersApi.trash(
            httpClient = httpClient,
            env = env,
            token = token,
            body = CipherDeleteRequest(ids = serverIds),
        )
    }

    // ---------------------------------------------------------------
    // Decode helpers
    // ---------------------------------------------------------------

    /**
     * Decrypts a server cipher entity into a local [BitwardenCipher],
     * mapping remote folder IDs to local ones and merging computed
     * fields (password strength, etc.) via [merge].
     */
    private suspend fun decodeServerCipher(
        server: CipherEntity,
        local: BitwardenCipher?,
    ): BitwardenCipher {
        val cipherId = local?.cipherId ?: cryptoGenerator.uuid()
        val decoded =
            decodeServerCipherRaw(
                server = server,
                cipherId = cipherId,
            )
        return merge(
            remote = decoded,
            local = local,
            getPasswordStrength = getPasswordStrength,
            gpgKeyMetadataResolver = gpgKeyMetadataResolver,
        )
    }

    private fun decodeServerCipherRaw(
        server: CipherEntity,
        cipherId: String,
    ): BitwardenCipher {
        val folderId =
            server.folderId?.let { remoteFolderId ->
                val localFolderId = remoteToLocalFolders[remoteFolderId]
                if (localFolderId != null) return@let localFolderId

                val folderExists = serverFolders.any { it.id == remoteFolderId }
                if (folderExists) {
                    // The folder exists but we don't have a local mapping.
                }
                null
            }
        return codec
            .decode(
                entity = server,
                accountId = accountId,
                cipherId = cipherId,
                folderId = folderId,
            ).cipher
    }

    /**
     * Decodes a server response after a push operation. The
     * response's encrypted item key is the source of truth because
     * some endpoints return the persisted cipher rather than the
     * just-submitted request body.
     */
    private suspend fun decodeServerCipherForPush(
        server: CipherEntity,
        local: BitwardenCipher,
    ): BitwardenCipher =
        merge(
            remote = decodeServerCipherRawForPush(server, local),
            local = local,
            getPasswordStrength = getPasswordStrength,
            gpgKeyMetadataResolver = gpgKeyMetadataResolver,
        )

    private fun decodeServerCipherRawForPush(
        server: CipherEntity,
        local: BitwardenCipher,
    ): BitwardenCipher {
        // A push never changes collection membership: an edit keeps it and
        // a create assigns the collections it sent. Server responses do not
        // report it reliably; the next full sync corrects any drift.
        val serverWithCollections =
            if (
                server.organizationId != null &&
                server.organizationId == local.organizationId
            ) {
                server.copy(collectionIds = local.collectionIds.toList())
            } else {
                server
            }
        return decodeServerCipherRaw(
            server = serverWithCollections,
            cipherId = local.cipherId,
        )
    }

    /**
     * Creates a partial local entity with decode-failure metadata
     * when the server response cannot be decrypted after a push.
     */
    private fun buildDecodeFailurePartial(
        now: Instant,
        server: CipherEntity,
        local: BitwardenCipher,
        error: Throwable,
    ): BitwardenCipher {
        val service = server.toDecodingFailedService(now, error)
        return local.copy(service = service)
    }

    // ---------------------------------------------------------------
    // Local DB helpers
    // ---------------------------------------------------------------

    private fun saveCipherLocally(cipher: BitwardenCipher) {
        saveCiphersLocally(listOf(cipher))
    }

    private fun BitwardenCipher.withAttachmentReservation(
        original: BitwardenCipher.Attachment.Local,
        remoteId: String,
    ): BitwardenCipher {
        val updated = withPendingAttachmentRemoteId(original.id, remoteId)
        val oldId = original.pendingUpload?.remoteId
        val base = remoteEntity
        if (oldId == null || oldId == remoteId || base == null) return updated

        // A slot that no longer accepts uploads can still appear in a GET.
        // Replacing it must not queue a deletion in either saved or partial state.
        val remaining = base.attachments.filterNot { it.id == oldId }
        return updated.copy(remoteEntity = base.copy(attachments = remaining))
    }

    private fun saveAttachmentReservation(
        cipher: BitwardenCipher,
        original: BitwardenCipher.Attachment.Local,
        remoteId: String,
    ) {
        db.cipherQueries.transaction {
            val current = db.cipherQueries.getByCipherId(cipher.cipherId).executeAsOneOrNull()?.data_
                ?: return@transaction
            if (current.accountId != cipher.accountId || current.service.remote?.id != cipher.service.remote?.id) {
                return@transaction
            }
            val attachment = current.pendingLocalAttachments().singleOrNull { it.id == original.id }
                ?: return@transaction
            // Keep edits made during the upload and never claim a replacement file.
            if (attachment.pendingUpload != original.pendingUpload || attachment.keyBase64 != original.keyBase64) {
                return@transaction
            }
            insertCipher(current.withAttachmentReservation(original, remoteId))
        }
    }

    private suspend fun deleteObsoletePendingUploadsAfterSave(
        previous: BitwardenCipher?,
        saved: BitwardenCipher,
    ) = pendingUploadCoordinator.deleteObsoletePendingUploads(
        previous = previous?.pendingAttachmentUploads().orEmpty(),
        saved = saved.pendingAttachmentUploads(),
    )

    // ---------------------------------------------------------------
    // Error handling
    // ---------------------------------------------------------------

    override fun mergeRemoteSuccessIntoChangedLocal(
        current: BitwardenCipher,
        remoteLocal: BitwardenCipher,
    ): BitwardenCipher {
        val merged = mergeRemoteMetadata(current, remoteLocal)
        if (current.pendingLocalAttachments().isEmpty()) return merged
        // An upload can advance the server revision beyond a concurrent edit.
        // Keep the edit dirty so the next sync pushes it before reconciliation.
        return merged.copy(
            revisionDate = SyncDiffer.localEditRevision(
                now = current.revisionDate,
                previous = null,
                lastSynced = merged.service.remote?.revisionDate,
            ),
        )
    }

    private fun mergeRemoteMetadata(
        current: BitwardenCipher,
        remoteLocal: BitwardenCipher,
        saved: BitwardenCipher? = null,
    ): BitwardenCipher {
        val service = current.service.copy(
            remote = remoteLocal.service.remote,
            error = null,
            version = remoteLocal.service.version,
        )
        val base = remoteLocal.remoteEntity ?: remoteLocal
        val updated = saved?.let { current.mergePendingAttachmentRemoteIdsFrom(it) } ?: current
        val merged = updated.copy(service = service, remoteEntity = base)
            .mergePendingAttachmentRemoteIdsFrom(remoteLocal)
        if (merged.pendingLocalAttachments().isEmpty()) return merged

        // A refresh may still list a replaced reservation. Merging metadata
        // alone must not turn newly seen slots into user-requested deletions.
        val unexpected = merged.pendingRemoteAttachmentDeletionIds() - current.pendingRemoteAttachmentDeletionIds()
        return if (unexpected.isEmpty()) {
            merged
        } else {
            merged.copy(remoteEntity = base.copy(attachments = base.attachments.filterNot { it.id in unexpected }))
        }
    }

    override suspend fun markRemoteFailure(
        local: BitwardenCipher,
        remoteLocal: BitwardenCipher?,
        error: Throwable,
    ): BitwardenCipher {
        logRepository.add(
            TAG,
            "Failed to push cipher: ${error.safeCipherPushFailureSummary()}",
            LogLevel.INFO,
        )
        val localWithRemote =
            when {
                error.isNonRetryableCipherAttachmentUploadError() && remoteLocal != null ->
                    remoteLocal

                remoteLocal != null -> {
                    // The executor passes the pre-push snapshot. An earlier upload
                    // may already be a remote attachment in the partial result.
                    val saved = if (local.pendingLocalAttachments().isNotEmpty()) readLocal(local.cipherId) else null
                    mergeRemoteMetadata(current = local, remoteLocal = remoteLocal, saved = saved)
                }

                error.isNonRetryableCipherAttachmentUploadError() ->
                    local.withoutPendingLocalAttachmentUploads()

                else ->
                    local
            }
        return super.markRemoteFailure(localWithRemote, remoteLocal, error)
    }

    private fun BitwardenCipher.withoutPendingLocalAttachmentUploads(): BitwardenCipher =
        copy(
            attachments =
                attachments.filterNot { attachment ->
                    attachment is BitwardenCipher.Attachment.Local &&
                        attachment.pendingUpload != null
                },
        )

    private fun BitwardenCipher.withoutPendingLocalAttachmentUpload(
        localAttachmentId: String,
    ): BitwardenCipher =
        copy(
            attachments =
                attachments.filterNot { attachment ->
                    attachment is BitwardenCipher.Attachment.Local &&
                        attachment.id == localAttachmentId &&
                        attachment.pendingUpload != null
                },
        )
}

private fun Throwable.safeCipherPushFailureSummary(): String {
    val type = this::class.simpleName ?: "Throwable"
    val httpException =
        causeChain()
            .filterIsInstance<HttpException>()
            .firstOrNull()
    return buildString {
        append("type=")
        append(type)
        if (httpException != null) {
            append(", http_status=")
            append(httpException.statusCode.value)
        }
    }
}
