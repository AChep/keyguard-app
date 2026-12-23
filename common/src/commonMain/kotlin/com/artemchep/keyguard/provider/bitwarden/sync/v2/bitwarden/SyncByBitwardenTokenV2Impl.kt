package com.artemchep.keyguard.provider.bitwarden.sync.v2.bitwarden

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.biFlatTap
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.measure
import com.artemchep.keyguard.common.io.throwIfCancellation
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.AccountTask
import com.artemchep.keyguard.common.model.SyncProgress
import com.artemchep.keyguard.common.model.SyncScope
import com.artemchep.keyguard.common.service.crypto.CipherEncryptor
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.crypto.GpgCertificateMaterialReconciler
import com.artemchep.keyguard.common.service.crypto.GpgKeyMetadataResolver
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.logging.LogLevel
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.common.usecase.GetPasswordStrength
import com.artemchep.keyguard.common.usecase.MarkBackupAsDirty
import com.artemchep.keyguard.common.usecase.Watchdog
import com.artemchep.keyguard.core.store.DatabaseSyncer
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCollection
import com.artemchep.keyguard.core.store.bitwarden.BitwardenEquivalentDomain
import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder
import com.artemchep.keyguard.core.store.bitwarden.BitwardenMeta
import com.artemchep.keyguard.core.store.bitwarden.BitwardenOrganization
import com.artemchep.keyguard.core.store.bitwarden.BitwardenProfile
import com.artemchep.keyguard.core.store.bitwarden.BitwardenSend
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.core.store.bitwarden.BitwardenToken
import com.artemchep.keyguard.core.store.bitwarden.hasPendingAttachmentMutations
import com.artemchep.keyguard.core.store.bitwarden.hasPendingFileUpload
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.provider.bitwarden.api.builder.api
import com.artemchep.keyguard.provider.bitwarden.api.builder.revisionDate
import com.artemchep.keyguard.provider.bitwarden.api.builder.sync
import com.artemchep.keyguard.provider.bitwarden.codec.decode
import com.artemchep.keyguard.provider.bitwarden.codec.encrypted
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenAccountCrypto
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenKeyring
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenSymmetricKey
import com.artemchep.keyguard.provider.bitwarden.crypto.EncStringCodec
import com.artemchep.keyguard.provider.bitwarden.crypto.unwrap
import com.artemchep.keyguard.provider.bitwarden.api.merge
import com.artemchep.keyguard.provider.bitwarden.entity.CipherTypeEntity
import com.artemchep.keyguard.provider.bitwarden.entity.ProfileEntity
import com.artemchep.keyguard.provider.bitwarden.entity.SendTypeEntity
import com.artemchep.keyguard.provider.bitwarden.entity.SyncEntity
import com.artemchep.keyguard.provider.bitwarden.sync.v2.bitwarden.ops.CipherSyncOps
import com.artemchep.keyguard.provider.bitwarden.sync.v2.bitwarden.ops.CollectionSyncOps
import com.artemchep.keyguard.provider.bitwarden.sync.v2.bitwarden.ops.FolderSyncOps
import com.artemchep.keyguard.provider.bitwarden.sync.v2.bitwarden.ops.OrganizationSyncOps
import com.artemchep.keyguard.provider.bitwarden.sync.v2.bitwarden.ops.SendSyncOps
import com.artemchep.keyguard.provider.bitwarden.sync.v2.bitwarden.strategy.CipherSyncStrategy
import com.artemchep.keyguard.provider.bitwarden.sync.v2.bitwarden.strategy.CollectionSyncStrategy
import com.artemchep.keyguard.provider.bitwarden.sync.v2.bitwarden.strategy.FolderSyncStrategy
import com.artemchep.keyguard.provider.bitwarden.sync.v2.bitwarden.strategy.OrganizationSyncStrategy
import com.artemchep.keyguard.provider.bitwarden.sync.v2.bitwarden.strategy.SendSyncStrategy
import com.artemchep.keyguard.provider.bitwarden.sync.v2.buildFolderIdMappings
import com.artemchep.keyguard.provider.bitwarden.sync.v2.core.EntityTypeOutcome
import com.artemchep.keyguard.provider.bitwarden.sync.v2.core.LocalItemMeta
import com.artemchep.keyguard.provider.bitwarden.sync.v2.core.SyncResult
import com.artemchep.keyguard.provider.bitwarden.sync.v2.core.requireCleanForRevisionCache
import com.artemchep.keyguard.provider.bitwarden.sync.v2.filterByAccountId
import com.artemchep.keyguard.provider.bitwarden.sync.v2.pipeline.EntitySyncConfig
import com.artemchep.keyguard.provider.bitwarden.sync.v2.pipeline.SyncCoordinator
import com.artemchep.keyguard.provider.bitwarden.sync.v2.requireFolderSyncCompletedBeforeCiphers
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadCoordinator
import com.artemchep.keyguard.provider.bitwarden.usecase.internal.SyncByBitwardenToken
import com.artemchep.keyguard.provider.bitwarden.usecase.util.withRefreshableAccessToken
import com.artemchep.keyguard.provider.bitwarden.transport.BitwardenHttpClientProvider
import kotlin.coroutines.coroutineContext
import kotlin.time.Clock
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json

/**
 * Entity types that can be selectively included in a sync run.
 *
 * Pass a subset to [SyncByBitwardenTokenV2Impl.syncV2] via
 * [entityTypesToSync] to sync only those types. When [CIPHERS]
 * is requested, [FOLDERS] is auto-included because cipher sync
 * depends on folder ID mappings. Profile and equivalent domains
 * are always synced regardless of this filter.
 */
enum class SyncEntityType {
    FOLDERS,
    CIPHERS,
    COLLECTIONS,
    ORGANIZATIONS,
    SENDS,
}

/**
 * V2 implementation of Bitwarden account sync.
 *
 * Orchestrates the full sync pipeline:
 * 1. Fetch server revision date (lightweight pre-check).
 * 2. Skip if revision unchanged and no retryable local errors.
 * 3. Fetch full `GET /sync` response.
 * 4. Empty vault safety check.
 * 5. Build crypto context (user + profile + org keys).
 * 6. Sync profile (inline, security stamp verification).
 * 7. Sync equivalent domains (inline, full replace).
 * 8. Sync folders → build folder ID mappings.
 * 9. Sync ciphers (with bulk server ops).
 * 10. Sync collections, organizations, sends.
 * 11. Aggregate results, store revision date.
 *
 * Each entity type sync is error-isolated: one type's failure
 * does not abort the others. Cancellation is checked between
 * every entity type block via [ensureActive].
 *
 * The [invoke] method wraps the sync in [Watchdog.track] and
 * records success/failure metadata in [BitwardenMeta].
 */
class SyncByBitwardenTokenV2Impl(
    private val logRepository: LogRepository,
    private val cipherEncryptor: CipherEncryptor,
    private val cryptoGenerator: CryptoGenerator,
    private val base64Service: Base64Service,
    private val getPasswordStrength: GetPasswordStrength,
    private val json: Json,
    private val httpClientProvider: BitwardenHttpClientProvider,
    private val db: VaultDatabaseManager,
    private val dbSyncer: DatabaseSyncer,
    private val pendingUploadCoordinator: PendingUploadCoordinator,
    private val watchdog: Watchdog,
    private val markBackupAsDirty: MarkBackupAsDirty,
    private val gpgCertificateMaterialReconciler: GpgCertificateMaterialReconciler,
    private val gpgKeyMetadataResolver: GpgKeyMetadataResolver? = null,
) : SyncByBitwardenToken {
    companion object {
        private const val TAG = "SyncByIdV2.bitwarden"
    }

    private val diagnostics = BitwardenSyncDiagnostics(logRepository)

    override fun invoke(user: BitwardenToken): IO<Unit> = sync@{
        // The scheduler may have queued this request before a repair or removal.
        val current = db.get().bind().accountQueries.getByAccountId(user.id)
            .executeAsOneOrNull()?.data_ as? BitwardenToken ?: return@sync
        var active = current
        watchdog
            .track(
                accountId = AccountId(user.id),
                accountTask = AccountTask.SYNC,
            ) {
                val scope =
                    object : SyncScope {
                        override suspend fun post(
                            title: String,
                            progress: SyncProgress.Progress?,
                        ) {
                            logRepository.add(TAG, title)
                        }
                    }
                withRefreshableAccessToken(
                    base64Service = base64Service,
                    httpClient = httpClientProvider.client(current.env.back()),
                    json = json,
                    db = db,
                    user = current,
                ) { latestUser ->
                    active = latestUser
                    with(scope) {
                        syncV2(latestUser)
                    }
                }
            }.biFlatTap(
                ifException = { e ->
                    db.mutate(TAG) {
                        val cause = e.bitwardenSyncFailureCause()
                        if (!it.isCurrent(active, requireSameToken = cause.needsSignIn)) return@mutate
                        val dao = it.metaQueries
                        val existingMeta = dao
                            .getByAccountId(accountId = user.id)
                            .executeAsList()
                            .firstOrNull()
                            ?.data_

                        val now = Clock.System.now()
                        val meta =
                            (existingMeta ?: BitwardenMeta(accountId = user.id)).copy(
                                lastSyncResult =
                                    BitwardenMeta.LastSyncResult.Failure(
                                        timestamp = now,
                                        causeCode = cause.code,
                                        requiresAuthentication = cause.needsSignIn,
                                    ),
                            )

                        dao.insert(
                            accountId = user.id,
                            data = meta,
                        )
                    }
                },
                ifSuccess = {
                    db.mutate(TAG) {
                        if (!it.isCurrent(active)) return@mutate
                        val dao = it.metaQueries
                        val existingMeta =
                            dao
                                .getByAccountId(accountId = user.id)
                                .executeAsList()
                                .firstOrNull()
                                ?.data_

                        val now = Clock.System.now()
                        val meta =
                            (existingMeta ?: BitwardenMeta(accountId = user.id)).copy(
                                lastSyncTimestamp = now,
                                lastSyncResult = BitwardenMeta.LastSyncResult.Success,
                            )

                        dao.insert(
                            accountId = user.id,
                            data = meta,
                        )
                    }
                },
            ).measure { duration, _ ->
                val message = "Synced Bitwarden account in $duration."
                logRepository.post(TAG, message)
            }.bind()
    }

    // A completed sign-in or certificate replacement invalidates an older sync's metadata.
    private fun Database.isCurrent(user: BitwardenToken, requireSameToken: Boolean = false): Boolean {
        val saved = accountQueries.getByAccountId(user.id).executeAsOneOrNull()?.data_ as? BitwardenToken
            ?: return false
        // A late rejection of an old access token says nothing about a newer session.
        return if (requireSameToken) saved == user else saved.copy(token = user.token) == user
    }

    // ---------------------------------------------------------------
    // V2 sync orchestration
    // ---------------------------------------------------------------

    /**
     * Core sync logic. Fetches server state, diffs against local,
     * and executes the resulting plan for each entity type.
     *
     * @param entityTypesToSync when non-null, only the specified
     *   entity types are synced (profile and equivalent domains
     *   are always included). When `null`, all types are synced.
     */
    context(syncScope: SyncScope)
    private suspend fun syncV2(
        user: BitwardenToken,
        entityTypesToSync: Set<SyncEntityType>? = null,
    ) {
        val env = user.env.back()
        val httpClient = httpClientProvider.client(env)
        val api = env.api
        val token = requireNotNull(user.token).accessToken
        val database = db.get().bind()

        val serverRevisionDate =
            fetchServerRevisionDateOrNull {
                api.accounts.revisionDate(
                    httpClient = httpClient,
                    env = env,
                    token = token,
                )
            }
        diagnostics.revisionPrecheck(
            accountId = user.id,
            serverRevisionDate = serverRevisionDate,
        )

        if (entityTypesToSync == null &&
            shouldSkipFullSync(user.id, database, serverRevisionDate)
        ) {
            diagnostics.fullSyncSkipped(
                accountId = user.id,
                serverRevisionDate = serverRevisionDate,
            )
            syncScope.post(title = "Server revision date unchanged, skipping full sync.")
            return
        }

        diagnostics.fullSyncStarted(
            accountId = user.id,
            serverRevisionDate = serverRevisionDate,
        )
        syncScope.post(title = "Send sync request.")
        val response =
            api.sync(
                httpClient = httpClient,
                env = env,
                token = token,
            )
        diagnostics.syncResponseReceived(
            accountId = user.id,
            cipherCount = response.ciphers.orEmpty().size,
            folderCount = response.folders.orEmpty().size,
            collectionCount = response.collections.orEmpty().size,
            organizationCount = response.profile.organizations.orEmpty().size,
            sendCount = response.sends.orEmpty().size,
            customEquivalentDomainCount = response.domains?.equivalentDomains.orEmpty().size,
            globalEquivalentDomainCount = response.domains?.globalEquivalentDomains.orEmpty().size,
        )

        requireTrustedProfile(
            database = database,
            user = user,
            response = response,
        )
        val crypto = buildCrypto(user = user, profile = response.profile)

        // --- Profile (inline, always synced) ---
        syncScope.post(title = "Syncing a profile entity.")
        val newProfile =
            syncProfile(
                user = user,
                response = response,
                crypto = crypto,
            )
        coroutineContext.ensureActive()

        // --- Equivalent Domains (inline, always synced) ---
        syncScope.post(title = "Syncing equivalent domains entities.")
        syncEquivalentDomains(
            database = database,
            user = user,
            response = response,
        )
        coroutineContext.ensureActive()

        val coordinator = SyncCoordinator(diagnostics)
        val outcomes = mutableMapOf<String, EntityTypeOutcome>()

        fun shouldSync(type: SyncEntityType): Boolean =
            entityTypesToSync == null || type in entityTypesToSync

        // Folders are auto-included when CIPHERS is requested
        // because cipher sync depends on folder ID mappings.
        val shouldSyncFolders =
            shouldSync(SyncEntityType.FOLDERS) ||
                shouldSync(SyncEntityType.CIPHERS)

        // --- Folders ---
        val folderResult: EntityTypeOutcome?
        if (shouldSyncFolders) {
            syncScope.post(title = "Syncing folder entities.")
            val existingFolders =
                database.folderQueries
                    .getByAccountId(accountId = user.id)
                    .executeAsList()
                    .map { it.data_ }
                    .filterByAccountId(user.id) { it.accountId }

            val folderOps =
                FolderSyncOps(
                    accountId = user.id,
                    db = database,
                    crypto = crypto,
                    cryptoGenerator = cryptoGenerator,
                    httpClient = httpClient,
                    env = env,
                    token = token,
                    foldersApi = api.folders,
                )
            folderResult =
                coordinator.safeSyncEntityType(
                    EntitySyncConfig(
                        name = "folders",
                        strategy = FolderSyncStrategy(),
                        localEntities = existingFolders,
                        serverEntities = response.folders.orEmpty(),
                        ops = folderOps,
                    ),
            )
            outcomes["folders"] = folderResult
            coroutineContext.ensureActive()
        } else {
            folderResult = null
        }

        // Build folder ID mappings after syncing folders.
        val syncedFolders =
            database.folderQueries
                .getByAccountId(accountId = user.id)
                .executeAsList()
                .map { it.data_ }
                .filterByAccountId(user.id) { it.accountId }
        val folderIdMappings =
            buildFolderIdMappings(
                accountId = user.id,
                folders = syncedFolders,
            )

        // --- Ciphers ---
        if (shouldSync(SyncEntityType.CIPHERS)) {
            if (folderResult != null) {
                requireFolderSyncCompletedBeforeCiphers(folderResult)
            }

            syncScope.post(title = "Syncing cipher entities.")
            val existingCiphers =
                database.cipherQueries
                    .getByAccountId(accountId = user.id)
                    .executeAsList()
                    .map { it.data_ }
                    .filterByAccountId(user.id) { it.accountId }
            val serverCiphers = response.ciphers.orEmpty()

            // Filter-out the cipher of the type from the future
            // that we do not know about.
            val unknownCipherRemoteIds = serverCiphers
                .asSequence()
                .filter { it.type == CipherTypeEntity.Unknown }
                .map { it.id }
                .toSet()
            if (unknownCipherRemoteIds.isNotEmpty()) {
                diagnostics.unknownCipherTypesSkipped(
                    accountId = user.id,
                    remoteIds = unknownCipherRemoteIds.sorted(),
                )
            }

            val existingCiphersToSync = kotlin.run {
                if (unknownCipherRemoteIds.isEmpty()) {
                    return@run existingCiphers
                }

                existingCiphers.filter { cipher ->
                    val remoteId = cipher.service.remote?.id
                    remoteId !in unknownCipherRemoteIds
                }
            }
            val serverCiphersToSync = kotlin.run {
                if (unknownCipherRemoteIds.isEmpty()) {
                    return@run serverCiphers
                }

                serverCiphers.filter { cipher ->
                    val remoteId = cipher.id
                    remoteId !in unknownCipherRemoteIds
                }
            }

            val encryptedFor =
                run {
                    require(newProfile.profileId.isNotBlank()) {
                        "Bitwarden profile id must be present before uploading cipher changes."
                    }
                    newProfile.profileId
                }
            val cipherOps =
                CipherSyncOps(
                    accountId = user.id,
                    db = database,
                    crypto = crypto,
                    cryptoGenerator = cryptoGenerator,
                    getPasswordStrength = getPasswordStrength,
                    gpgCertificateMaterialReconciler = gpgCertificateMaterialReconciler,
                    gpgKeyMetadataResolver = gpgKeyMetadataResolver,
                    logRepository = logRepository,
                    httpClient = httpClient,
                    httpClientProvider = httpClientProvider,
                    env = env,
                    token = token,
                    ciphersApi = api.ciphers,
                    encryptedFor = encryptedFor,
                    remoteToLocalFolders = folderIdMappings.remoteToLocalFolders,
                    localToRemoteFolders = folderIdMappings.localToRemoteFolders,
                    serverFolders = response.folders.orEmpty(),
                    pendingUploadCoordinator = pendingUploadCoordinator,
                    diagnostics = diagnostics,
                )
            val cipherResult =
                coordinator.safeSyncEntityType(
                    EntitySyncConfig(
                        name = "ciphers",
                        strategy = CipherSyncStrategy(
                            remoteFolderIdToLocalId = folderIdMappings.remoteToLocalFolders::get,
                        ),
                        localEntities = existingCiphersToSync,
                        serverEntities = serverCiphersToSync,
                        ops = cipherOps,
                        bulkRemoteOps = cipherOps,
                    ),
                )
            outcomes["ciphers"] = cipherResult
            coroutineContext.ensureActive()
        }

        // --- Collections ---
        if (shouldSync(SyncEntityType.COLLECTIONS)) {
            syncScope.post(title = "Syncing collection entities.")
            val existingCollections =
                database.collectionQueries
                    .getByAccountId(accountId = user.id)
                    .executeAsList()
                    .map { it.data_ }
                    .filterByAccountId(user.id) { it.accountId }
            val collectionOps =
                CollectionSyncOps(
                    accountId = user.id,
                    db = database,
                    crypto = crypto,
                )
            val collectionResult =
                coordinator.safeSyncEntityType(
                    EntitySyncConfig(
                        name = "collections",
                        strategy = CollectionSyncStrategy(),
                        localEntities = existingCollections,
                        serverEntities = response.collections.orEmpty(),
                        ops = collectionOps,
                    ),
                )
            outcomes["collections"] = collectionResult
            coroutineContext.ensureActive()
        }

        // --- Organizations ---
        if (shouldSync(SyncEntityType.ORGANIZATIONS)) {
            syncScope.post(title = "Syncing organization entities.")
            val existingOrganizations =
                database.organizationQueries
                    .getByAccountId(accountId = user.id)
                    .executeAsList()
                    .map { it.data_ }
                    .filterByAccountId(user.id) { it.accountId }
            val organizationOps =
                OrganizationSyncOps(
                    accountId = user.id,
                    db = database,
                    keyring = crypto.keyring,
                    base64Service = base64Service,
                )
            val orgResult =
                coordinator.safeSyncEntityType(
                    EntitySyncConfig(
                        name = "organizations",
                        strategy = OrganizationSyncStrategy(),
                        localEntities = existingOrganizations,
                        serverEntities = response.profile.organizations.orEmpty(),
                        ops = organizationOps,
                    ),
                )
            outcomes["organizations"] = orgResult
            coroutineContext.ensureActive()
        }

        // --- Sends ---
        if (shouldSync(SyncEntityType.SENDS)) {
            syncScope.post(title = "Syncing send entities.")
            val existingSends =
                database.sendQueries
                    .getByAccountId(accountId = user.id)
                    .executeAsList()
                    .map { it.data_ }
                    .filterByAccountId(user.id) { it.accountId }
            val serverSends = response.sends.orEmpty()

            // Filter-out the send of the type from the future
            // that we do not know about.
            val unknownSendRemoteIds = serverSends
                .asSequence()
                .filter { it.type == SendTypeEntity.Unknown }
                .map { it.id }
                .toSet()
            if (unknownSendRemoteIds.isNotEmpty()) {
                diagnostics.unknownSendTypesSkipped(
                    accountId = user.id,
                    remoteIds = unknownSendRemoteIds.sorted(),
                )
            }

            val existingSendsToSync = kotlin.run {
                if (unknownSendRemoteIds.isEmpty()) {
                    return@run existingSends
                }

                existingSends.filter { send ->
                    val remoteId = send.service.remote?.id
                    remoteId !in unknownSendRemoteIds
                }
            }
            val serverSendsToSync = kotlin.run {
                if (unknownSendRemoteIds.isEmpty()) {
                    return@run serverSends
                }

                serverSends.filter { send ->
                    val remoteId = send.id
                    remoteId !in unknownSendRemoteIds
                }
            }

            val sendOps =
                SendSyncOps(
                    accountId = user.id,
                    db = database,
                    crypto = crypto,
                    cryptoGenerator = cryptoGenerator,
                    base64Service = base64Service,
                    httpClient = httpClient,
                    httpClientProvider = httpClientProvider,
                    env = env,
                    token = token,
                    sendsApi = api.sends,
                    pendingUploadCoordinator = pendingUploadCoordinator,
                    diagnostics = diagnostics,
                )
            val sendResult =
                coordinator.safeSyncEntityType(
                    EntitySyncConfig(
                        name = "sends",
                        strategy = SendSyncStrategy(),
                        localEntities = existingSendsToSync,
                        serverEntities = serverSendsToSync,
                        ops = sendOps,
                    ),
                )
            outcomes["sends"] = sendResult
            coroutineContext.ensureActive()
        }

        // --- Aggregate results and log ---
        val syncResult = SyncResult(outcomes = outcomes)
        diagnostics.syncResult(syncResult)
        logSyncResult(syncResult)

        if (syncResult.totalSucceeded > 0) {
            markBackupAsDirty()
                .attempt()
                .bind()
        }

        syncResult.requireCleanForRevisionCache()

        if (serverRevisionDate != null && syncResult.canCacheServerRevisionDate) {
            db.mutate(TAG) { current ->
                if (!current.isCurrent(user)) return@mutate
                val metaDao = current.metaQueries
                val existingMeta =
                    metaDao
                        .getByAccountId(user.id)
                        .executeAsList()
                        .firstOrNull()
                        ?.data_
                metaDao.insert(
                    accountId = user.id,
                    data =
                        (existingMeta ?: BitwardenMeta(accountId = user.id)).copy(
                            lastServerRevisionDate = serverRevisionDate,
                            lastSyncServiceVersion = BitwardenService.VERSION,
                            lastSyncKnownTypesVersion = BitwardenMeta.KNOWN_TYPES_VERSION,
                        ),
                )
            }.bind()
        }

        syncScope.post(title = "Syncing complete.")
    }

    /**
     * Determines whether the full `GET /sync` can be skipped.
     *
     * Two-pass check: first without the expensive local scan
     * (quick reject), then with it if the revision date matches.
     */
    private fun shouldSkipFullSync(
        accountId: String,
        database: Database,
        serverRevisionDate: String?,
    ): Boolean {
        val existingMeta =
            database.metaQueries
                .getByAccountId(accountId)
                .executeAsList()
                .firstOrNull()
                ?.data_

        val canSkipWithoutLocalCheck =
            shouldSkipFullSyncForRevision(
                existingMeta = existingMeta,
                serverRevisionDate = serverRevisionDate,
                hasPendingLocalWork = false,
            )
        if (!canSkipWithoutLocalCheck) return false

        // Bitwarden Lite can change a Send without advancing the account revision.
        // An open or recoverable Send edit needs the latest server snapshot.
        val editingSend = database.editorDraftQueries.findPendingSendEdit(accountId).executeAsOneOrNull() != null

        return shouldSkipFullSyncForRevision(
            existingMeta = existingMeta,
            serverRevisionDate = serverRevisionDate,
            hasPendingLocalWork = editingSend || hasPendingLocalWork(accountId, database),
        )
    }

    /**
     * Scans all entity types for entities that need syncing:
     * retryable errors, pending local changes (new, modified,
     * or deleted items). If any exist, the revision-date skip
     * is suppressed so that sync can process them.
     */
    private fun hasPendingLocalWork(
        accountId: String,
        database: Database,
    ): Boolean =
        hasPendingLocalWork(
            ciphers = {
                database.cipherQueries
                    .getByAccountId(accountId = accountId)
                    .executeAsList()
                    .asSequence()
                    .map { it.data_ }
                    .filter { it.accountId == accountId }
            },
            folders = {
                database.folderQueries
                    .getByAccountId(accountId = accountId)
                    .executeAsList()
                    .asSequence()
                    .map { it.data_ }
                    .filter { it.accountId == accountId }
            },
            sends = {
                database.sendQueries
                    .getByAccountId(accountId = accountId)
                    .executeAsList()
                    .asSequence()
                    .map { it.data_ }
                    .filter { it.accountId == accountId }
            },
            collections = {
                database.collectionQueries
                    .getByAccountId(accountId = accountId)
                    .executeAsList()
                    .asSequence()
                    .map { it.data_ }
                    .filter { it.accountId == accountId }
            },
            organizations = {
                database.organizationQueries
                    .getByAccountId(accountId = accountId)
                    .executeAsList()
                    .asSequence()
                    .map { it.data_ }
                    .filter { it.accountId == accountId }
            },
        )

    // ---------------------------------------------------------------
    // Profile sync (inline)
    // ---------------------------------------------------------------

    /**
     * Syncs the user profile inline (not via the entity pipeline).
     * Verifies the security stamp has not changed (MITM detection),
     * that the account keys are no weaker than before, and merges the
     * remote profile with any local overrides. The keys themselves are
     * verified when they are unwrapped, see [buildCrypto].
     */
    private suspend fun syncProfile(
        user: BitwardenToken,
        response: SyncEntity,
        crypto: BitwardenAccountCrypto,
    ): BitwardenProfile {
        val remoteProfile =
            BitwardenProfile
                .decode(
                    accountId = user.id,
                    entity = response.profile,
                    unofficialServer = response.unofficialServer == true,
                    keyring = crypto.keyring,
                    base64Service = base64Service,
                )

        return dbSyncer.withLock(DatabaseSyncer.Key.Profile(response.profile.id)) {
            // Serialize the trust checks and profile write with verified login replacement.
            db.mutate(TAG) { database ->
                check(database.isCurrent(user)) { "Account changed during sync." }
                val profileDao = database.profileQueries
                val existingProfile =
                    profileDao
                        .getByAccountId(accountId = user.id)
                        .executeAsOneOrNull()
                requireTrustedProfileId(
                    existingProfileId = existingProfile?.profileId,
                    remoteProfileId = response.profile.id,
                )
                requireTrustedProfileSecurityStamp(
                    existingSecurityStamp = existingProfile?.data_?.securityStamp,
                    remoteSecurityStamp = response.profile.securityStamp,
                )
                requireTrustedProfileSecurityVersion(
                    existingSecurityVersion = existingProfile?.data_?.securityVersion,
                    remoteSecurityVersion = remoteProfile.securityVersion,
                )

                val newProfile =
                    merge(
                        remote = remoteProfile,
                        local = existingProfile?.data_,
                    )
                if (newProfile != existingProfile?.data_) {
                    profileDao.insert(
                        profileId = newProfile.profileId,
                        accountId = newProfile.accountId,
                        data = newProfile,
                    )
                }
                newProfile
            }.bind()
        }
    }

    private fun requireTrustedProfile(
        database: Database,
        user: BitwardenToken,
        response: SyncEntity,
    ) {
        val existingProfile =
            database.profileQueries
                .getByAccountId(accountId = user.id)
                .executeAsOneOrNull()
        requireTrustedProfileId(
            existingProfileId = existingProfile?.profileId,
            remoteProfileId = response.profile.id,
        )
        requireTrustedProfileSecurityStamp(
            existingSecurityStamp = existingProfile?.data_?.securityStamp,
            remoteSecurityStamp = response.profile.securityStamp,
        )
    }

    // ---------------------------------------------------------------
    // Equivalent domains sync (inline)
    // ---------------------------------------------------------------

    /**
     * Syncs equivalent domains inline (full replace).
     * All existing entries for the account are deleted and
     * re-inserted from the sync response.
     */
    private fun syncEquivalentDomains(
        database: Database,
        user: BitwardenToken,
        response: SyncEntity,
    ) {
        val equivalentDomains =
            kotlin.run {
                val data = response.domains ?: return@run emptyList()

                val customEqDomains =
                    data.equivalentDomains
                        .orEmpty()
                        .map { domains ->
                            val entryId = cryptoGenerator.uuid()
                            BitwardenEquivalentDomain
                                .encrypted(
                                    accountId = user.id,
                                    entryId = entryId,
                                    domains = domains,
                                )
                        }
                val globalEqDomains =
                    data.globalEquivalentDomains
                        .orEmpty()
                        .map { entity ->
                            val entryId = cryptoGenerator.uuid()
                            BitwardenEquivalentDomain
                                .encrypted(
                                    accountId = user.id,
                                    entryId = entryId,
                                    entity = entity,
                                )
                        }
                customEqDomains + globalEqDomains
            }
        val equivalentDomainsDao = database.equivalentDomainsQueries
        equivalentDomainsDao.transaction {
            equivalentDomainsDao.deleteByAccountId(accountId = user.id)
            equivalentDomains.forEach { data ->
                equivalentDomainsDao.insert(
                    data = data,
                    accountId = user.id,
                    entryId = data.entryId,
                )
            }
        }
    }

    // ---------------------------------------------------------------
    // Crypto
    // ---------------------------------------------------------------

    /**
     * Builds the crypto context for this sync session: unwraps the
     * user key, the private key and the keys of the organizations of
     * the [profile], and verifies the keys of an account of encryption
     * v2 against what the account signed.
     */
    private fun buildCrypto(
        user: BitwardenToken,
        profile: ProfileEntity,
    ): BitwardenAccountCrypto {
        val codec =
            EncStringCodec(
                cipherEncryptor = cipherEncryptor,
                base64Service = base64Service,
            )
        val masterKey =
            BitwardenSymmetricKey.of(
                base64Service.decode(user.key.encryptionKeyBase64) +
                    base64Service.decode(user.key.macKeyBase64),
            )
        val keyring =
            BitwardenKeyring.unwrap(
                codec = codec,
                masterKey = masterKey,
                profile = profile,
            )
        return BitwardenAccountCrypto(
            codec = codec,
            keyring = keyring,
        )
    }

    // ---------------------------------------------------------------
    // Logging
    // ---------------------------------------------------------------

    private suspend fun logSyncResult(result: SyncResult) {
        val message = buildString {
            append("V2 sync completed: ")
            append("${result.totalSucceeded} succeeded, ")
            append("${result.totalSkipped} skipped, ")
            append("${result.totalActionFailures} action failures, ")
            append("${result.totalEntityTypeFailures} entity type failures")
            if (!result.isFullySuccessful) {
                val failedTypes =
                    result.outcomes.entries
                        .filter { it.value is EntityTypeOutcome.Failed }
                        .joinToString { it.key }
                append(" [failed: $failedTypes]")
            }
        }
        logRepository.add(TAG, message, LogLevel.INFO)
    }
}

/**
 * Pure logic for the revision-date skip check.
 *
 * Returns `true` (skip) only when all conditions hold:
 * - Server revision date is available.
 * - Local metadata exists with a stored revision date.
 * - Service version matches [BitwardenService.VERSION].
 * - Known types version matches [BitwardenMeta.KNOWN_TYPES_VERSION].
 * - Last sync was successful.
 * - No pending local work exists (retryable errors or unsyncedchanges).
 * - Server revision date equals the stored one.
 */
internal fun shouldSkipFullSyncForRevision(
    existingMeta: BitwardenMeta?,
    serverRevisionDate: String?,
    hasPendingLocalWork: Boolean,
): Boolean {
    if (serverRevisionDate == null) return false

    existingMeta ?: return false
    val storedRevisionDate = existingMeta.lastServerRevisionDate ?: return false
    if (existingMeta.lastSyncServiceVersion != BitwardenService.VERSION) return false
    if (existingMeta.lastSyncKnownTypesVersion != BitwardenMeta.KNOWN_TYPES_VERSION) return false
    if (existingMeta.lastSyncResult is BitwardenMeta.LastSyncResult.Failure) return false
    if (hasPendingLocalWork) return false

    return serverRevisionDate == storedRevisionDate
}

internal class UntrustedProfileException(
    message: String,
    cause: Throwable? = null,
) : IllegalStateException(message, cause)

internal fun requireTrustedProfileId(
    existingProfileId: String?,
    remoteProfileId: String,
) {
    if (existingProfileId == null) return
    if (existingProfileId != remoteProfileId) {
        throw UntrustedProfileException(
            "Local profile id differs from a remote one. " +
                "You might be in a man-in-the-middle attack!",
        )
    }
}

internal fun requireTrustedProfileSecurityStamp(
    existingSecurityStamp: String?,
    remoteSecurityStamp: String,
) {
    if (existingSecurityStamp == null) return
    if (existingSecurityStamp != remoteSecurityStamp) {
        throw UntrustedProfileException(
            "Local security stamp differs from a remote one. " +
                "You might be in a man-in-the-middle attack!",
        )
    }
}

/**
 * The version of the signed security state never decreases, and an
 * account that had one keeps having one: account encryption v2 has no way
 * back to v1.
 */
internal fun requireTrustedProfileSecurityVersion(
    existingSecurityVersion: Long?,
    remoteSecurityVersion: Long?,
) {
    if (existingSecurityVersion == null) return
    if (remoteSecurityVersion == null || remoteSecurityVersion < existingSecurityVersion) {
        throw UntrustedProfileException(
            "The account encryption is weaker than the one that was trusted before. " +
                "You might be in a man-in-the-middle attack!",
        )
    }
}

/**
 * Fetches the server's revision date string, returning `null` on
 * any non-cancellation error (the endpoint may not be supported
 * by all server implementations).
 */
internal suspend fun fetchServerRevisionDateOrNull(
    fetch: suspend () -> String,
): String? = try {
    fetch()
} catch (e: Exception) {
    e.throwIfCancellation()
    null
}

/**
 * Checks whether any entity across all types needs syncing:
 * either a retryable error, or pending local changes (new items,
 * modified items, or locally deleted items). Used to suppress the
 * revision-date skip so that the sync pipeline can process them.
 */
internal fun hasPendingLocalWork(
    ciphers: List<BitwardenCipher>,
    folders: List<BitwardenFolder>,
    sends: List<BitwardenSend>,
    collections: List<BitwardenCollection>,
    organizations: List<BitwardenOrganization>,
): Boolean =
    hasPendingLocalWork(
        ciphers = { ciphers.asSequence() },
        folders = { folders.asSequence() },
        sends = { sends.asSequence() },
        collections = { collections.asSequence() },
        organizations = { organizations.asSequence() },
    )

internal fun hasPendingLocalWork(
    ciphers: () -> Sequence<BitwardenCipher>,
    folders: () -> Sequence<BitwardenFolder>,
    sends: () -> Sequence<BitwardenSend>,
    collections: () -> Sequence<BitwardenCollection>,
    organizations: () -> Sequence<BitwardenOrganization>,
): Boolean {
    if (ciphers().anyPendingCipherLocalWork()) return true
    if (folders().anyPendingFolderLocalWork()) return true
    if (sends().anyPendingSendLocalWork()) return true
    if (collections().anyPendingCollectionLocalWork()) return true
    return organizations().anyPendingOrganizationLocalWork()
}

internal fun LocalItemMeta.hasPendingLocalWork(): Boolean {
    if (hasError && canRetryError) return true
    if (isLocallyDeleted) return true
    if (remoteId == null) return true
    if (revisionDate != lastSyncedRevisionDate) return true
    if (deletedDate != lastSyncedDeletedDate) return true
    if (serviceVersion != BitwardenService.VERSION) return true
    if (requiresLocalRefreshWhenDatesMatch) return true
    if (requiresPushWhenDatesMatch) return true
    if (requiresForcePushWhenDatesMatch) return true
    return false
}

internal fun Sequence<BitwardenCipher>.anyPendingCipherLocalWork(): Boolean {
    val cipherStrategy = CipherSyncStrategy(
        // The mapping only affects toServerItemMeta, which this
        // local-only check never invokes.
        remoteFolderIdToLocalId = { null },
    )
    return any { cipher ->
        cipher.hasPendingAttachmentMutations() ||
            cipherStrategy.toLocalItemMeta(cipher).hasPendingLocalWork()
    }
}

internal fun Sequence<BitwardenFolder>.anyPendingFolderLocalWork(): Boolean {
    val folderStrategy = FolderSyncStrategy()
    return any { folder ->
        folderStrategy.toLocalItemMeta(folder).hasPendingLocalWork()
    }
}

internal fun Sequence<BitwardenSend>.anyPendingSendLocalWork(): Boolean {
    val sendStrategy = SendSyncStrategy()
    return any { send ->
        send.hasPendingFileUpload() ||
            sendStrategy.toLocalItemMeta(send).hasPendingLocalWork()
    }
}

internal fun Sequence<BitwardenCollection>.anyPendingCollectionLocalWork(): Boolean {
    val collectionStrategy = CollectionSyncStrategy()
    return any { collection ->
        collectionStrategy.toLocalItemMeta(collection).hasPendingLocalWork()
    }
}

internal fun Sequence<BitwardenOrganization>.anyPendingOrganizationLocalWork(): Boolean {
    val organizationStrategy = OrganizationSyncStrategy()
    return any { organization ->
        organizationStrategy.toLocalItemMeta(organization).hasPendingLocalWork()
    }
}
