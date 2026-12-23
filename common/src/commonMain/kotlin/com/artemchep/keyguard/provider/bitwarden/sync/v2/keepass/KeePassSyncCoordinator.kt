package com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass

import com.artemchep.keyguard.util.s3.S3Operation
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.errors.CryptoError
import com.artemchep.keyguard.util.s3.S3Exception
import com.artemchep.keyguard.util.webdav.WebDavException
import app.keemobile.kotpass.database.getEntries
import app.keemobile.kotpass.models.Group
import com.artemchep.keyguard.common.exception.GoogleDriveAuthorizationRequiredException
import com.artemchep.keyguard.common.exception.KeePassDatabaseModifiedExternallyException
import com.artemchep.keyguard.common.exception.GoogleDriveFileTrashedException
import com.artemchep.keyguard.common.exception.GoogleDriveUnavailableException
import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.throwIfCancellation
import com.artemchep.keyguard.common.io.throwIfFatalOrCancellation
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.crypto.GpgCertificateMaterialReconciler
import com.artemchep.keyguard.common.service.crypto.GpgKeyMetadataResolver
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.file.DocumentAccessException
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.core.store.bitwarden.FileLocation
import com.artemchep.keyguard.provider.bitwarden.usecase.verifiesRoot
import com.artemchep.keyguard.provider.bitwarden.usecase.recognizesDatabase
import com.artemchep.keyguard.common.service.googledrive.GoogleDriveClientFactory
import com.artemchep.keyguard.common.service.keepass.getKeePassDatabaseMetadata
import com.artemchep.keyguard.common.service.keepass.getPublicCustomDataStringOrNull
import com.artemchep.keyguard.common.service.keepass.getVersionString
import com.artemchep.keyguard.common.service.keepass.openKeePassDatabase
import com.artemchep.keyguard.common.service.keepass.rootGroupId
import com.artemchep.keyguard.common.service.keepass.saveKeePassDatabase
import com.artemchep.keyguard.common.service.keepass.storage.KeePassDatabaseMetadata
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.service.text.Base32Service
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.common.service.s3.S3ClientFactory
import com.artemchep.keyguard.common.service.staging.StagingSpoolFactory
import com.artemchep.keyguard.common.service.webdav.WebDavClientFactory
import com.artemchep.keyguard.common.usecase.GetPasswordStrength
import com.artemchep.keyguard.core.store.bitwarden.BitwardenMeta
import com.artemchep.keyguard.core.store.bitwarden.BitwardenProfile
import com.artemchep.keyguard.core.store.bitwarden.KeePassToken
import com.artemchep.keyguard.provider.bitwarden.api.merge
import com.artemchep.keyguard.common.util.RetryPolicy
import com.artemchep.keyguard.common.util.retryWithPolicy
import com.artemchep.keyguard.provider.bitwarden.sync.v2.buildFolderIdMappings
import com.artemchep.keyguard.provider.bitwarden.sync.v2.core.EntityTypeOutcome
import com.artemchep.keyguard.provider.bitwarden.sync.v2.core.SyncResult
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.codec.KeePassCipherCodec
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.codec.KeePassFolderCodec
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.codec.readRecycleBinUuid
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.codec.readRevisionDate
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.codec.readSoftDeletedDate
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.entity.KeePassCipher
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.entity.KeePassFolder
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.ops.KeePassCipherSyncOps
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.ops.KeePassFolderSyncOps
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.strategy.KeePassCipherSyncStrategy
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.strategy.KeePassFolderSyncStrategy
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadCoordinator
import com.artemchep.keyguard.provider.bitwarden.upload.deleteBestEffort
import kotlinx.serialization.json.Json
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.uuid.Uuid

class KeePassSyncCoordinator internal constructor(
    logRepository: LogRepository,
    private val cryptoGenerator: CryptoGenerator,
    private val base32Service: Base32Service,
    private val base64Service: Base64Service,
    private val fileService: FileService,
    private val getPasswordStrength: GetPasswordStrength,
    private val json: Json,
    private val db: VaultDatabaseManager,
    private val pendingUploadCoordinator: PendingUploadCoordinator,
    private val stagingSpoolFactory: StagingSpoolFactory,
    private val webDavClientFactory: WebDavClientFactory? = null,
    private val s3ClientFactory: S3ClientFactory? = null,
    private val googleDriveClientFactory: GoogleDriveClientFactory? = null,
    private val gpgCertificateMaterialReconciler: GpgCertificateMaterialReconciler,
    private val gpgKeyMetadataResolver: GpgKeyMetadataResolver? = null,
) {
    companion object {
        private const val TAG = "SyncById.keepass"

        private const val MAX_EXTERNAL_MODIFICATION_RETRIES = 3

        private val externalModificationRetryPolicy = RetryPolicy(
            maxAttempts = MAX_EXTERNAL_MODIFICATION_RETRIES + 1,
            delayBeforeRetry = { 1.seconds },
            shouldRetry = { it is KeePassDatabaseModifiedExternallyException },
        )
    }

    private val diagnostics = KeePassSyncDiagnostics(
        logRepository = logRepository,
    )

    suspend fun sync(token: KeePassToken) {
        val now = Clock.System.now()
        var retriesScheduled = 0
        try {
            retryWithPolicy(
                policy = externalModificationRetryPolicy,
                onRetry = { event ->
                    retriesScheduled = event.failedAttempt
                    diagnostics.externalModificationRetryScheduled(
                        retry = retriesScheduled,
                        maxRetries = MAX_EXTERNAL_MODIFICATION_RETRIES,
                        delayMillis = event.delay.inWholeMilliseconds,
                    )
                },
            ) {
                syncOrThrow(token, now = now)
            }
            if (retriesScheduled > 0) {
                diagnostics.externalModificationRetryRecovered(
                    retries = retriesScheduled,
                )
            }
        } catch (e: Throwable) {
            e.throwIfCancellation()
            if (e is KeePassDatabaseModifiedExternallyException) {
                // The policy retries every external-modification abort, so the
                // exception can only escape after exhausting all attempts.
                diagnostics.externalModificationRetriesExhausted(
                    attempts = MAX_EXTERNAL_MODIFICATION_RETRIES + 1,
                )
            }
            // Any abort before the metadata is written — a corrupt or
            // unauthorized open, an external-modification abort, or a
            // file/WebDAV write or commit failure — would otherwise leave a
            // stale "Success". Record the failure (preserving the last
            // successful sync timestamp) so the account surfaces the error,
            // then rethrow. Recording is best-effort so it never masks [e].
            try {
                recordSyncFailure(token, e, now = now)
            } catch (recordError: Throwable) {
                recordError.throwIfFatalOrCancellation()
            }
            throw e
        }
    }

    private suspend fun syncOrThrow(token: KeePassToken, now: Instant) {
        // Read the change token before the download, so it can only be
        // older than the bytes we decode. A save by another device in
        // between then fails the check before the write-back, or the
        // conditional upload, and the sync starts again.
        val metadataBefore = getDatabaseMetadata(token)
        val keePassDb = try {
            openKeePassDatabase(
                token = token,
                fileService = fileService,
                base64Service = base64Service,
                webDavClientFactory = webDavClientFactory,
                s3ClientFactory = s3ClientFactory,
                googleDriveClientFactory = googleDriveClientFactory,
            )
        } catch (e: CryptoError.InvalidKey) {
            // A failure during staging or post-write verification must never prompt for new credentials.
            throw SourceCredentialsException(e)
        }
        verifySource(token, keePassDb)
        diagnostics.syncPipelineStarted()

        val mutator = KeePassDbMutator(keePassDb)
        val pipeline = stageSyncPipeline(
            token = token,
            keePassDb = keePassDb,
            mutator = mutator,
            diagnostics = diagnostics,
            now = now,
        )

        // The .kdbx file is the source of truth and is
        // saved to storage once.
        val metadata = publishKdbxIfNeeded(
            token = token,
            metadataBefore = metadataBefore,
            mutator = mutator,
            diagnostics = diagnostics,
        )

        // Reached only when the flush above did not throw, so SQLite never
        // records an entity as synced before the file is durable.
        publishVaultStagedDeferredWrites(
            buffer = pipeline.buffer,
            diagnostics = diagnostics,
        )

        updateProfile(keePassDb, token)
        updateMetadata(token, pipeline.syncResult, metadata, now = now)

        diagnostics.syncResult(pipeline.syncResult)
        diagnostics.syncPipelineCompleted()
    }

    private suspend fun verifySource(token: KeePassToken, opened: KeePassDatabase) {
        val root = opened.rootGroupId
        val vault = db.get().bind()
        val profileId = vault.profileQueries.getByAccountId(token.id).executeAsOneOrNull()?.profileId
        if (token.verifiesRoot(profileId, root)) return
        if (!token.verifiesRoot(profileId, root, allowUnpinned = true)) throw WrongKeePassFileException()

        // Do not bootstrap legacy identity from the picker's temporary permission.
        val local = token.database.location as? FileLocation.Local ?: return
        val access = fileService.documentAccess
        val document = !local.managedByApp && local.uri.startsWith("content://")
        if (document && access != null) {
            if (!access.hasPersistedAccess(local.uri) || !vault.recognizesDatabase(token, opened)) {
                throw DocumentAccessException(
                    uri = local.uri,
                    missing = false,
                    cause = IllegalStateException("Verification required"),
                )
            }
        }
    }

    private class PipelineResult(
        val syncResult: SyncResult,
        val buffer: KeePassWriteBackBuffer,
    )

    private suspend fun stageSyncPipeline(
        token: KeePassToken,
        keePassDb: KeePassDatabase,
        mutator: KeePassDbMutator,
        diagnostics: KeePassSyncDiagnostics,
        now: Instant,
    ): PipelineResult {
        val cipherCodec = KeePassCipherCodec(
            cryptoGenerator = cryptoGenerator,
            base32Service = base32Service,
            base64Service = base64Service,
            fileService = fileService,
            pendingUploadCoordinator = pendingUploadCoordinator,
            getPasswordStrength = getPasswordStrength,
            gpgKeyMetadataResolver = gpgKeyMetadataResolver,
            json = json,
        )
        val folderCodec = KeePassFolderCodec()

        val remoteFolders = extractFolders(keePassDb, now = now)
        if (diagnostics.enabled) {
            // The cipher snapshot is (re-)extracted inside cipherInputs below, after
            // the folder phase has run; here we only report the as-read count.
            diagnostics.databaseExtracted(
                folderCount = remoteFolders.size,
                cipherCount = extractCiphers(keePassDb, now = now).size,
            )
        }

        var buffer: KeePassWriteBackBuffer? = null
        val syncResult = db.mutate(TAG) { localDb ->
            val writeBackBuffer = KeePassWriteBackBuffer(localDb)
            buffer = writeBackBuffer

            val localFolders = localDb.folderQueries
                .getByAccountId(accountId = token.id)
                .executeAsList()
                .map { it.data_ }
            val initialFolderIdMappings = buildFolderIdMappings(
                accountId = token.id,
                folders = localFolders,
            )

            KeePassTreeSyncExecutor(diagnostics).execute(
                folders = KeePassTreeSyncExecutor.FolderInputs(
                    localFolders = localFolders,
                    remoteFolders = remoteFolders,
                    strategy = KeePassFolderSyncStrategy(
                        remoteFolderIdToLocalId = initialFolderIdMappings.remoteToLocalFolders::get,
                        remoteItemsById = remoteFolders
                            .associateBy { it.id },
                    ),
                    ops = KeePassFolderSyncOps(
                        accountId = token.id,
                        buffer = writeBackBuffer,
                        cryptoGenerator = cryptoGenerator,
                        folderCodec = folderCodec,
                        mutator = mutator,
                    ),
                ),
                // Built AFTER folders are applied, so the folder->group-UUID
                // mapping reflects the just-staged groups (a cipher in a folder
                // created during the same sync resolves to the correct group).
                cipherInputs = {
                    val folderIdMappings = buildFolderIdMappings(
                        accountId = token.id,
                        folders = writeBackBuffer.listFolders(accountId = token.id),
                    )
                    val localCiphers = localDb.cipherQueries
                        .getByAccountId(accountId = token.id)
                        .executeAsList()
                        .map { it.data_ }
                    // Re-extracted from the post-folder-phase database so that
                    // entries the folder phase relocated (e.g. ciphers orphaned
                    // to root when their folder was deleted) reconcile against
                    // their NEW group in this same sync, instead of a stale
                    // snapshot that still places them under a removed group.
                    val remoteCiphers = extractCiphers(mutator.database, now = now)
                    val byId = remoteCiphers.associateBy { it.id }
                    KeePassTreeSyncExecutor.CipherInputs(
                        localCiphers = writeBackBuffer.backfillImages(localCiphers, byId),
                        remoteCiphers = remoteCiphers,
                        strategy = KeePassCipherSyncStrategy(
                            remoteFolderIdToLocalId = folderIdMappings.remoteToLocalFolders::get,
                            remoteItemsById = byId,
                        ),
                        ops = KeePassCipherSyncOps(
                            accountId = token.id,
                            buffer = writeBackBuffer,
                            cryptoGenerator = cryptoGenerator,
                            cipherCodec = cipherCodec,
                            mutator = mutator,
                            remoteToLocalFolders = folderIdMappings.remoteToLocalFolders,
                            localToRemoteFolders = folderIdMappings.localToRemoteFolders,
                            gpgCertificateMaterialReconciler = gpgCertificateMaterialReconciler,
                            gpgKeyMetadataResolver = gpgKeyMetadataResolver,
                        ),
                    )
                },
            ).also {
                writeBackBuffer.images = KeePassImageChanges(
                    localDb,
                    token.id,
                    mutator.database.content.meta.customIcons,
                )
            }
        }.bind()

        return PipelineResult(
            syncResult = syncResult,
            buffer = requireNotNull(buffer) {
                "Write-back buffer was not initialized."
            },
        )
    }

    /**
     * Flushes the mutated in-memory database to the `.kdbx` file exactly once,
     * guarded by external-modification detection. Throws — aborting
     * the sync so the deferred writes are discarded — if the file changed
     * under us or the write fails.
     */
    private suspend fun publishKdbxIfNeeded(
        token: KeePassToken,
        metadataBefore: KeePassDatabaseMetadata?,
        mutator: KeePassDbMutator,
        diagnostics: KeePassSyncDiagnostics,
    ): KeePassDatabaseMetadata? {
        if (!mutator.hasMutations) {
            diagnostics.noMutationsToFlush()
            return metadataBefore
        }

        val metadataAfter = getDatabaseMetadata(token)
            .takeIf { metadataAfter ->
                metadataBefore != null && metadataAfter != null &&
                        metadataBefore.isComparableWith(metadataAfter)
            }
        if (metadataAfter == null) {
            // Without comparable metadata we cannot prove the file stayed unchanged
            // while deferred writes were staged, so write-back MAY overwrite an
            // external edit instead of aborting and retrying safely.
            diagnostics.externalModificationGuardUnavailable()
        }
        if (
            metadataBefore != null &&
            metadataAfter != null &&
            metadataBefore.differsFrom(metadataAfter)
        ) {
            val metadataBeforeForLog = metadataBefore.formatForLog()
            val metadataAfterForLog = metadataAfter.formatForLog()
            diagnostics.externalModificationAborted(
                before = metadataBeforeForLog,
                after = metadataAfterForLog,
            )

            val msg = "KeePass database was modified externally during sync: " +
                    "$metadataBeforeForLog -> $metadataAfterForLog."
            throw KeePassDatabaseModifiedExternallyException(msg)
        }

        // Clean up: sync updates can leave old
        // entry history snapshots and detached
        // binary blobs behind.
        mutator.cleanupHistory()
        mutator.cleanupUnusedBinaries()
        val published = try {
            saveKeePassDatabase(
                fileService = fileService,
                token = token,
                database = mutator.database,
                base64Service = base64Service,
                webDavClientFactory = webDavClientFactory,
                s3ClientFactory = s3ClientFactory,
                googleDriveClientFactory = googleDriveClientFactory,
                expectedMetadata = metadataAfter,
                stagingSpoolFactory = stagingSpoolFactory,
            )
        } catch (e: Throwable) {
            e.throwIfCancellation()
            // The file write failed: the staged local writes will not be
            // committed, so they are dropped and re-derived by the next attempt.
            diagnostics.writeBackDiscarded(e)
            throw e
        }
        diagnostics.databaseFlushed(mutator.mutationCount)
        return published
    }

    /**
     * Applies the buffered local writes to SQLite. Called only after a
     * successful flush, so the committed state always matches the durable file.
     */
    private suspend fun publishVaultStagedDeferredWrites(
        buffer: KeePassWriteBackBuffer,
        diagnostics: KeePassSyncDiagnostics,
    ) {
        if (buffer.isEmpty) return
        db.mutate(TAG) { localDb ->
            val obsoletePendingUploads = buffer.commit(localDb)
            // Keep the database mutation lock until cleanup finishes so a
            // concurrent edit cannot reintroduce one of these references
            // between the final reference check and file deletion.
            pendingUploadCoordinator.deleteBestEffort(obsoletePendingUploads)
        }.bind()
        diagnostics.writeBackCommitted()
    }

    private suspend fun updateProfile(
        keePassDb: KeePassDatabase,
        token: KeePassToken,
    ) {
        val profileName = keePassDb.content.meta.name.takeIf { it.isNotEmpty() }
            ?: keePassDb.header.getPublicCustomDataStringOrNull("KPXC_PUBLIC_NAME")
        val profileColor = keePassDb.content.meta.color?.takeIf { it.isNotEmpty() }
            ?: keePassDb.header.getPublicCustomDataStringOrNull("KPXC_PUBLIC_COLOR")
        db.mutate(TAG) { localDb ->
            val existingProfile = localDb.profileQueries
                .getByAccountId(accountId = token.id)
                .executeAsOneOrNull()
            // The profile ID is the primary key, so an existing
            // profile keeps its ID. Accounts created before we
            // started using the root group UUID keep the local ID.
            val profileId = existingProfile?.profileId
                ?: run {
                    // Fall back to the local ID if another
                    // account owns the root group UUID.
                    val rootGroupId = keePassDb.rootGroupId
                    val rootGroupIdTaken = localDb.profileQueries
                        .getByProfileId(profileId = rootGroupId)
                        .executeAsOneOrNull() != null
                    if (rootGroupIdTaken) token.id else rootGroupId
                }
            // Legacy profiles must keep their primary key. Remember the verified root
            // separately so a later password change can still be checked against it.
            if (profileId == token.id && token.database.rootGroupId == null) {
                val accounts = localDb.accountQueries
                if (accounts.getByAccountId(token.id).executeAsOneOrNull()?.data_ == token) {
                    val pinned = token.copy(database = token.database.copy(rootGroupId = keePassDb.rootGroupId))
                    accounts.insert(accountId = token.id, data = pinned)
                }
            }
            val profile = BitwardenProfile(
                accountId = token.id,
                profileId = profileId,
                name = profileName.orEmpty(),
                description = keePassDb.content.meta.description,
                avatarColor = profileColor,
                keyBase64 = base64Service.encodeToString(""),
                privateKeyBase64 = base64Service.encodeToString(""),
                email = keePassDb.content.meta.defaultUser,
                securityStamp = keePassDb.header.cipherId.toString(),
                masterPasswordHint = null,
                masterPasswordHintEnabled = null,
                unofficialServer = false,
                serverVersion = keePassDb.header.getVersionString(),
            )
            val newMergedProfile = merge(
                remote = profile,
                local = existingProfile?.data_,
            )
            if (newMergedProfile != existingProfile?.data_) {
                localDb.profileQueries.insert(
                    profileId = newMergedProfile.profileId,
                    accountId = newMergedProfile.accountId,
                    data = newMergedProfile,
                ).await()
            }
        }.bind()
    }

    private suspend fun updateMetadata(
        token: KeePassToken,
        syncResult: SyncResult,
        metadata: KeePassDatabaseMetadata?,
        now: Instant,
    ) {
        // A whole entity type that threw is a hard sync failure. A per-action
        // failure or OCC skip (e.g. one folder that could not be placed, or one
        // cipher with an un-encodable attachment) is isolated: the affected
        // entity carries its own service.error and the sync still succeeds, so
        // a single bad item never blocks the rest or pins the account as
        // perpetually failing.
        val firstEntityTypeFailure = syncResult.outcomes.values
            .filterIsInstance<EntityTypeOutcome.Failed>()
            .firstOrNull()
        if (firstEntityTypeFailure != null) {
            recordSyncFailure(token, firstEntityTypeFailure.error, now = now)
            return
        }
        db.mutate(TAG) {
            val meta = BitwardenMeta(
                accountId = token.id,
                lastSyncTimestamp = now,
                lastSyncResult = BitwardenMeta.LastSyncResult.Success,
                providerData = BitwardenMeta.ProviderData.KeePass(
                    databaseSizeBytes = metadata?.size?.takeIf { it > 0 },
                ),
            )
            it.metaQueries.insert(accountId = token.id, data = meta)
        }.bind()
    }

    /**
     * Persists a [BitwardenMeta.LastSyncResult.Failure] for the account while
     * preserving the timestamp and provider data of the last successful sync.
     * Shared by [updateMetadata] (an entity type threw inside a completed
     * pipeline) and [sync]'s catch (an abort threw out of the pipeline before
     * any metadata was written), so a failed sync never leaves a stale Success.
     */
    private suspend fun recordSyncFailure(
        token: KeePassToken,
        error: Throwable,
        now: Instant,
    ) {
        val location = token.database.location as? FileLocation.Local
        val accessError = (error as? DocumentAccessException)
            ?.takeIf { location != null && !location.managedByApp && it.uri == location.uri }
        val cause = when {
            accessError?.missing == true -> SyncFailureCause.FILE_MISSING
            accessError != null -> SyncFailureCause.FILE_DENIED
            else -> error.keePassCause()
        }
        db.mutate(TAG) {
            val dao = it.metaQueries
            val existingMeta = dao
                .getByAccountId(accountId = token.id)
                .executeAsOneOrNull()
                ?.data_
            val meta = (existingMeta ?: BitwardenMeta(accountId = token.id)).copy(
                lastSyncResult = BitwardenMeta.LastSyncResult.Failure(
                    timestamp = now,
                    causeCode = cause.code,
                    requiresFileAccess = accessError != null,
                ),
            )
            dao.insert(accountId = token.id, data = meta)
        }.bind()
    }

    private suspend fun getDatabaseMetadata(
        token: KeePassToken,
    ): KeePassDatabaseMetadata? = getKeePassDatabaseMetadata(
        fileService = fileService,
        token = token,
        webDavClientFactory = webDavClientFactory,
        s3ClientFactory = s3ClientFactory,
        googleDriveClientFactory = googleDriveClientFactory,
    )

    private fun KeePassDatabaseMetadata.formatForLog(): String =
        "etag=$etag, lastModified=$lastModified, size=$size"

    private fun collectRecycleBinGroupUuids(
        rootGroup: Group,
        recycleBinUuid: Uuid,
    ): Set<Uuid> {
        val result = mutableSetOf<Uuid>()
        fun traverse(group: Group) {
            result += group.uuid
            group.groups.forEach(::traverse)
        }
        rootGroup.groups
            .filter { it.uuid == recycleBinUuid }
            .forEach(::traverse)
        return result
    }

    private fun extractFolders(
        keePassDb: KeePassDatabase,
        now: Instant,
    ): List<KeePassFolder> {
        val recycleBinUuid = readRecycleBinUuid(keePassDb)

        fun getRevisionDate(group: Group): Instant =
            group.times?.lastModificationTime
                ?: group.times?.creationTime
                ?: now

        val result = mutableListOf<KeePassFolder>()
        fun traverse(group: Group, parentGroupUuid: Uuid?) {
            if (recycleBinUuid != null && group.uuid == recycleBinUuid) return
            result += KeePassFolder(
                group = group,
                parentGroupUuid = parentGroupUuid,
                name = group.name,
                revisionDate = getRevisionDate(group),
            )
            group.groups.forEach { child ->
                traverse(child, group.uuid)
            }
        }

        keePassDb.content.group.groups.forEach { group ->
            traverse(group, parentGroupUuid = null)
        }
        return result
    }

    private fun extractCiphers(
        keePassDb: KeePassDatabase,
        now: Instant,
    ): List<KeePassCipher> {
        val recycleBinUuid = readRecycleBinUuid(keePassDb)
        val excludedGroupUuids = if (recycleBinUuid != null) {
            collectRecycleBinGroupUuids(keePassDb.content.group, recycleBinUuid)
        } else {
            emptySet()
        }

        return keePassDb.getEntries { true }
            .filter { (group, _) -> group.uuid !in excludedGroupUuids }
            .flatMap { (group, groupEntries) ->
                groupEntries.map { entry ->
                    KeePassCipher(
                        group = group,
                        cipher = entry,
                        revisionDate = readRevisionDate(entry, now),
                        deletedDate = readSoftDeletedDate(entry),
                    )
                }
            }
    }
}

typealias KeePassFileModifiedExternallyException = KeePassDatabaseModifiedExternallyException

private class WrongKeePassFileException : IllegalStateException("KeePass database identity changed.")

private class SourceCredentialsException(cause: Throwable) : IllegalStateException("Cannot unlock database.", cause)

internal fun Throwable.keePassCause() = when (this) {
    is SourceCredentialsException -> SyncFailureCause.DATABASE_CREDENTIALS
    is GoogleDriveAuthorizationRequiredException -> SyncFailureCause.DRIVE_AUTHORIZATION
    is GoogleDriveUnavailableException -> SyncFailureCause.DRIVE_UNAVAILABLE
    is GoogleDriveFileTrashedException -> SyncFailureCause.DRIVE_TRASHED
    is WrongKeePassFileException -> SyncFailureCause.WRONG_FILE
    is KeePassDatabaseModifiedExternallyException -> SyncFailureCause.FILE_CHANGED
    else -> storageCause()
}

private fun Throwable.storageCause() = when (this) {
    is WebDavException.NotFound, is S3Exception.NotFound, is S3Exception.BucketNotFound ->
        SyncFailureCause.STORAGE_MISSING
    is WebDavException.InsufficientStorage, is S3Exception.InsufficientStorage -> SyncFailureCause.STORAGE_FULL
    is WebDavException.PermissionDenied -> SyncFailureCause.STORAGE_DENIED
    is S3Exception.ClockSkew -> SyncFailureCause.CLOCK_SKEW
    is WebDavException.AuthenticationFailed -> SyncFailureCause.WEBDAV_AUTHORIZATION
    is S3Exception.AuthenticationFailed -> SyncFailureCause.S3_AUTHORIZATION
    is S3Exception.PermissionDenied -> if (operation == S3Operation.Head) {
        SyncFailureCause.S3_ACCESS_DENIED
    } else SyncFailureCause.STORAGE_DENIED
    is S3Exception.WrongRegion -> SyncFailureCause.S3_REGION
    else -> SyncFailureCause.SYNC
}
