package com.artemchep.keyguard.provider.bitwarden.sync.v2

import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder
import com.artemchep.keyguard.core.store.bitwarden.BitwardenMeta
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.core.store.bitwarden.canRetry
import com.artemchep.keyguard.provider.bitwarden.api.builder.api
import com.artemchep.keyguard.provider.bitwarden.api.builder.delete
import com.artemchep.keyguard.provider.bitwarden.api.builder.post
import com.artemchep.keyguard.provider.bitwarden.api.builder.put
import com.artemchep.keyguard.provider.bitwarden.api.builder.revisionDate
import com.artemchep.keyguard.provider.bitwarden.api.builder.sync
import com.artemchep.keyguard.provider.bitwarden.codec.encrypted
import com.artemchep.keyguard.provider.bitwarden.entity.FolderEntity
import com.artemchep.keyguard.provider.bitwarden.entity.request.FolderRequest
import com.artemchep.keyguard.provider.bitwarden.sync.v2.BitwardenSyncV2TestServer.Companion.INSTANT_0
import com.artemchep.keyguard.provider.bitwarden.sync.v2.BitwardenSyncV2TestServer.Companion.INSTANT_1
import com.artemchep.keyguard.provider.bitwarden.sync.v2.BitwardenSyncV2TestServer.Companion.INSTANT_2
import com.artemchep.keyguard.provider.bitwarden.sync.v2.BitwardenSyncV2TestServer.Companion.INSTANT_4
import com.artemchep.keyguard.provider.bitwarden.sync.v2.BitwardenSyncV2TestServer.TestHttpFailure
import com.artemchep.keyguard.provider.bitwarden.sync.v2.bitwarden.fetchServerRevisionDateOrNull
import com.artemchep.keyguard.provider.bitwarden.sync.v2.bitwarden.bitwardenSyncFailureCause
import com.artemchep.keyguard.provider.bitwarden.sync.v2.bitwarden.shouldSkipFullSyncForRevision
import com.artemchep.keyguard.provider.bitwarden.sync.v2.core.EntityTypeOutcome
import com.artemchep.keyguard.provider.bitwarden.sync.v2.core.SyncExecutionResult
import com.artemchep.keyguard.provider.bitwarden.sync.v2.core.SyncResult
import com.artemchep.keyguard.provider.bitwarden.sync.v2.core.requireCleanForRevisionCache
import com.artemchep.keyguard.provider.bitwarden.sync.v2.pipeline.EntitySyncConfig
import com.artemchep.keyguard.provider.bitwarden.sync.v2.pipeline.EntitySyncOps
import com.artemchep.keyguard.provider.bitwarden.sync.v2.pipeline.LocalUpdateEntry
import com.artemchep.keyguard.provider.bitwarden.sync.v2.pipeline.LocalUpdateResult
import com.artemchep.keyguard.provider.bitwarden.sync.v2.pipeline.RemoteWriteOutcome
import com.artemchep.keyguard.provider.bitwarden.sync.v2.pipeline.SyncCoordinator
import com.artemchep.keyguard.provider.bitwarden.sync.v2.bitwarden.strategy.FolderSyncStrategy
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class SyncV2PipelineIntegrationTest {
    @Test
    fun `sync 429 response retries immediately and honors Retry-After`() = runTest {
        val server = BitwardenSyncV2TestServer(installRetryPolicy = true)
        server.seedFolder(
            id = "folder-remote-1",
            name = "Remote folder",
            revisionDate = INSTANT_1,
        )
        server.revisionDate = "rev-1"
        server.syncFailures.add(
            TestHttpFailure(
                status = HttpStatusCode.TooManyRequests,
                body = """{"message":"rate limited"}""",
                headers = mapOf(HttpHeaders.RetryAfter to "3"),
            ),
        )
        val store = FolderIntegrationStore()
        val runner = FolderSyncV2IntegrationRunner(server, store)

        val result = runner.run()

        assertEquals(false, result.skipped)
        assertEquals(1, result.executionResult?.succeeded)
        assertEquals(listOf("Remote folder"), store.locals.values.map { it.name })
        assertEquals(listOf(3_000L), server.retryDelays)
        assertEquals(
            listOf(
                HttpMethod.Get to "/api/accounts/revision-date",
                HttpMethod.Get to "/api/sync",
                HttpMethod.Get to "/api/sync",
            ),
            server.requests.map { it.method to it.path },
        )
        assertEquals(BitwardenMeta.LastSyncResult.Success, runner.meta?.lastSyncResult)
    }

    @Test
    fun `unchanged revision does not skip local-only upload`() = runTest {
        val server = UploadTestServer()
        server.revisionDate = "rev-stable"
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        fixture.insertLocal(
            BitwardenFolder(
                accountId = ACCOUNT_ID,
                folderId = "local-folder-1",
                revisionDate = INSTANT_2,
                service = BitwardenService(version = BitwardenService.VERSION),
                name = "Local folder",
            ),
        )
        fixture.database.metaQueries.insert(
            accountId = ACCOUNT_ID,
            data = cleanMeta("rev-stable"),
        )

        fixture.sync.invoke(fixture.user).invoke()

        assertEquals(
            listOf("Local folder"),
            server.folders.values.map { fixture.decryptUserString(it.name) },
        )
        val local = fixture.savedFolders().single()
        assertEquals("local-folder-1", local.folderId)
        assertEquals("Local folder", local.name)
        assertEquals("folder-created-1", local.service.remote?.id)
        assertEquals(INSTANT_4, local.service.remote?.revisionDate)
        assertNull(local.service.error)
        assertEquals(
            listOf(
                HttpMethod.Get to "/api/accounts/revision-date",
                HttpMethod.Get to "/api/sync",
                HttpMethod.Post to "/api/folders/",
            ),
            server.requests.map { it.method to it.path },
        )
    }

    @Test
    fun `local folder edit uploads with official PUT and updates local remote metadata`() = runTest {
        val server = UploadTestServer()
        server.revisionDate = "rev-stable"
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        server.seedFolder(fixture.encryptedFolderEntity("Old remote name"))
        fixture.insertLocal(
            syncedFolder(
                localId = "local-folder-1",
                remoteId = "folder-remote-1",
                name = "Local rename",
                localRevisionDate = INSTANT_2,
                remoteRevisionDate = INSTANT_0,
            ),
        )
        fixture.database.metaQueries.insert(
            accountId = ACCOUNT_ID,
            data = cleanMeta("rev-stable"),
        )

        fixture.sync.invoke(fixture.user).invoke()

        assertEquals(
            "Local rename",
            fixture.decryptUserString(server.folders.getValue("folder-remote-1").name),
        )
        val local = fixture.savedFolders().single()
        assertEquals("local-folder-1", local.folderId)
        assertEquals("Local rename", local.name)
        assertEquals(INSTANT_4, local.revisionDate)
        assertEquals(INSTANT_4, local.service.remote?.revisionDate)
        assertEquals(
            listOf(HttpMethod.Put to "/api/folders/folder-remote-1"),
            server.requests
                .filter { it.method != HttpMethod.Get }
                .map { it.method to it.path },
        )
    }

    @Test
    fun `stale cached sync response does not overwrite newer local folder or cache revision`() = runTest {
        val server = BitwardenSyncV2TestServer()
        server.seedFolder("folder-remote-1", "New server name", INSTANT_2)
        server.syncFoldersOverride =
            listOf(
                FolderEntity(
                    id = "folder-remote-1",
                    name = "Cached old name",
                    revisionDate = INSTANT_1,
                ),
            )
        server.revisionDate = "rev-after-newer-write"
        val store = FolderIntegrationStore()
        store.addSynced(
            localId = "local-folder-1",
            remoteId = "folder-remote-1",
            name = "New server name",
            localRevisionDate = INSTANT_2,
            remoteRevisionDate = INSTANT_2,
        )
        val runner = FolderSyncV2IntegrationRunner(server, store)
        runner.meta = cleanMeta("rev-before-stale-cache")

        val result = runner.run()

        assertNull(result.failure)
        assertEquals(0, result.executionResult?.succeeded)
        assertEquals(0, result.executionResult?.skipped)
        assertEquals(1, result.executionResult?.staleServerEntities)
        assertEquals("rev-before-stale-cache", runner.meta?.lastServerRevisionDate)
        assertEquals(BitwardenMeta.LastSyncResult.Success, runner.meta?.lastSyncResult)
        assertEquals("New server name", server.folders.getValue("folder-remote-1").name)
        val local = store.locals.getValue("local-folder-1")
        assertEquals("New server name", local.name)
        assertEquals(INSTANT_2, local.revisionDate)
        assertEquals(INSTANT_2, local.service.remote?.revisionDate)
        assertEquals(emptyList(), server.requests.filter { it.method == HttpMethod.Put })
    }

    @Test
    fun `pending local folder deletion sends official DELETE and removes local live record`() = runTest {
        val server = UploadTestServer()
        server.revisionDate = "rev-stable"
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        server.seedFolder(fixture.encryptedFolderEntity("Remote folder"))
        fixture.insertLocal(
            syncedFolder(
                localId = "local-folder-1",
                remoteId = "folder-remote-1",
                name = "Remote folder",
                localRevisionDate = INSTANT_2,
                remoteRevisionDate = INSTANT_0,
                locallyDeleted = true,
            ),
        )
        fixture.database.metaQueries.insert(
            accountId = ACCOUNT_ID,
            data = cleanMeta("rev-stable"),
        )

        fixture.sync.invoke(fixture.user).invoke()

        assertEquals(emptyMap(), server.folders)
        assertEquals(emptyList(), fixture.savedFolders())
        assertEquals(
            listOf(HttpMethod.Delete to "/api/folders/folder-remote-1"),
            server.requests
                .filter { it.method != HttpMethod.Get }
                .map { it.method to it.path },
        )
    }

    @Test
    fun `server validation error records item error and does not advance cached revision`() = runTest {
        val server = UploadTestServer()
        server.revisionDate = "rev-new"
        server.nextFolderPutFailure = HttpStatusCode.BadRequest to "Folder name is invalid"
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        server.seedFolder(fixture.encryptedFolderEntity("Remote folder"))
        fixture.insertLocal(
            syncedFolder(
                localId = "local-folder-1",
                remoteId = "folder-remote-1",
                name = "Invalid local name",
                localRevisionDate = INSTANT_2,
                remoteRevisionDate = INSTANT_0,
            ),
        )
        fixture.database.metaQueries.insert(
            accountId = ACCOUNT_ID,
            data = cleanMeta("rev-old").copy(lastSyncTimestamp = INSTANT_1),
        )

        assertFailsWith<IllegalStateException> {
            fixture.sync.invoke(fixture.user).invoke()
        }

        val meta = fixture.database.metaQueries.getByAccountId(ACCOUNT_ID).executeAsOne().data_
        assertEquals("rev-old", meta.lastServerRevisionDate)
        assertEquals(INSTANT_1, meta.lastSyncTimestamp)
        assertIs<BitwardenMeta.LastSyncResult.Failure>(meta.lastSyncResult)
        val local = fixture.savedFolders().single()
        assertEquals("Invalid local name", local.name)
        assertEquals(400, local.service.error?.code)
        assertTrue(local.service.error?.message?.contains("Folder name is invalid") == true)
        assertEquals(
            "Remote folder",
            fixture.decryptUserString(server.folders.getValue("folder-remote-1").name),
        )
    }

    @Test
    fun `folder upload 429 exhaustion records retryable item failure metadata`() = runTest {
        val server = BitwardenSyncV2TestServer(installRetryPolicy = true)
        server.seedFolder("folder-remote-1", "Remote folder", INSTANT_0)
        server.revisionDate = "rev-stable"
        repeat(6) {
            server.folderPutFailures.add(
                TestHttpFailure(
                    status = HttpStatusCode.TooManyRequests,
                    body = """{"message":"rate limited"}""",
                    headers = mapOf(HttpHeaders.RetryAfter to "4"),
                ),
            )
        }
        val store = FolderIntegrationStore()
        store.addSynced(
            localId = "local-folder-1",
            remoteId = "folder-remote-1",
            name = "Local rename",
            localRevisionDate = INSTANT_2,
            remoteRevisionDate = INSTANT_0,
        )
        val runner = FolderSyncV2IntegrationRunner(server, store)
        runner.meta = cleanMeta("rev-stable").copy(lastSyncTimestamp = INSTANT_1)

        val result = runner.run()

        assertNotNull(result.failure)
        assertEquals(1, result.executionResult?.failures?.size)
        assertEquals(INSTANT_1, runner.meta?.lastSyncTimestamp)
        assertEquals("rev-stable", runner.meta?.lastServerRevisionDate)
        val lastSyncResult = assertIs<BitwardenMeta.LastSyncResult.Failure>(runner.meta?.lastSyncResult)
        assertEquals(false, lastSyncResult.requiresAuthentication)
        assertEquals(INSTANT_4, lastSyncResult.timestamp)
        assertEquals(List(5) { 4_000L }, server.retryDelays)
        assertEquals(6, server.requests.count { it.method == HttpMethod.Put })
        val local = store.locals.getValue("local-folder-1")
        val error = assertNotNull(local.service.error)
        assertEquals(429, error.code)
        assertTrue(error.message?.contains("rate limited") == true)
        assertEquals(true, error.canRetry(local.revisionDate))
        assertEquals("Remote folder", server.folders.getValue("folder-remote-1").name)
    }

    private fun cleanMeta(revisionDate: String) = BitwardenMeta(
        accountId = ACCOUNT_ID,
        lastSyncResult = BitwardenMeta.LastSyncResult.Success,
        lastServerRevisionDate = revisionDate,
        lastSyncServiceVersion = BitwardenService.VERSION,
        lastSyncKnownTypesVersion = BitwardenMeta.KNOWN_TYPES_VERSION,
    )

    private fun FullSyncFixture.encryptedFolderEntity(name: String) = FolderEntity(
        id = "folder-remote-1",
        name = encryptUserString(name),
        revisionDate = INSTANT_0,
    )
}

private class FolderSyncV2IntegrationRunner(
    private val server: BitwardenSyncV2TestServer,
    private val store: FolderIntegrationStore,
) {
    var meta: BitwardenMeta? = null

    suspend fun run(): FolderSyncV2IntegrationResult {
        val api = server.env.api
        val serverRevisionDate =
            fetchServerRevisionDateOrNull {
                api.accounts.revisionDate(
                    httpClient = server.client,
                    env = server.env,
                    token = server.token,
                )
            }

        if (
            shouldSkipFullSyncForRevision(
                existingMeta = meta,
                serverRevisionDate = serverRevisionDate,
                hasPendingLocalWork = store.hasPendingLocalWork(),
            )
        ) {
            return FolderSyncV2IntegrationResult(skipped = true)
        }

        var executionResult: SyncExecutionResult? = null
        return try {
            val response =
                api.sync(
                    httpClient = server.client,
                    env = server.env,
                    token = server.token,
                )
            val outcome =
                SyncCoordinator().safeSyncEntityType(
                    EntitySyncConfig(
                        name = "folders",
                        strategy = FolderSyncStrategy(),
                        localEntities = store.locals.values.toList(),
                        serverEntities = response.folders.orEmpty(),
                        ops =
                            FolderIntegrationOps(
                                apiServer = server,
                                store = store,
                            ),
                    ),
                )
            executionResult =
                (outcome as? EntityTypeOutcome.Completed)
                    ?.result
            val syncResult = SyncResult(mapOf("folders" to outcome))
            syncResult.requireCleanForRevisionCache()
            if (serverRevisionDate != null && syncResult.canCacheServerRevisionDate) {
                meta =
                    (meta ?: BitwardenMeta(accountId = ACCOUNT_ID)).copy(
                        lastServerRevisionDate = serverRevisionDate,
                        lastSyncServiceVersion = BitwardenService.VERSION,
                        lastSyncKnownTypesVersion = BitwardenMeta.KNOWN_TYPES_VERSION,
                    )
            }
            meta =
                (meta ?: BitwardenMeta(accountId = ACCOUNT_ID)).copy(
                    lastSyncTimestamp = INSTANT_4,
                    lastSyncResult = BitwardenMeta.LastSyncResult.Success,
                )
            FolderSyncV2IntegrationResult(
                skipped = false,
                executionResult = executionResult,
            )
        } catch (e: Throwable) {
            val cause = e.bitwardenSyncFailureCause()
            meta =
                (meta ?: BitwardenMeta(accountId = ACCOUNT_ID)).copy(
                    lastSyncResult =
                        BitwardenMeta.LastSyncResult.Failure(
                            timestamp = INSTANT_4,
                            causeCode = cause.code,
                            requiresAuthentication = cause.needsSignIn,
                        ),
                )
            FolderSyncV2IntegrationResult(
                skipped = false,
                executionResult = executionResult,
                failure = e,
            )
        }
    }
}

private data class FolderSyncV2IntegrationResult(
    val skipped: Boolean,
    val executionResult: SyncExecutionResult? = null,
    val failure: Throwable? = null,
)

private fun syncedFolder(
    localId: String,
    remoteId: String,
    name: String,
    localRevisionDate: kotlin.time.Instant,
    remoteRevisionDate: kotlin.time.Instant,
    locallyDeleted: Boolean = false,
) = BitwardenFolder(
    accountId = ACCOUNT_ID,
    folderId = localId,
    revisionDate = localRevisionDate,
    service =
        BitwardenService(
            remote =
                BitwardenService.Remote(
                    id = remoteId,
                    revisionDate = remoteRevisionDate,
                    deletedDate = null,
                ),
            deleted = locallyDeleted,
            version = BitwardenService.VERSION,
        ),
    name = name,
)

private class FolderIntegrationStore {
    val locals = linkedMapOf<String, BitwardenFolder>()

    fun addSynced(
        localId: String,
        remoteId: String,
        name: String,
        localRevisionDate: kotlin.time.Instant,
        remoteRevisionDate: kotlin.time.Instant,
    ) {
        locals[localId] =
            syncedFolder(
                localId = localId,
                remoteId = remoteId,
                name = name,
                localRevisionDate = localRevisionDate,
                remoteRevisionDate = remoteRevisionDate,
            )
    }

    fun hasPendingLocalWork(): Boolean {
        val strategy = FolderSyncStrategy()
        return locals.values.any { folder ->
            val meta = strategy.toLocalItemMeta(folder)
            meta.isLocallyDeleted ||
                meta.remoteId == null ||
                meta.hasError && meta.canRetryError ||
                meta.revisionDate != meta.lastSyncedRevisionDate ||
                meta.deletedDate != meta.lastSyncedDeletedDate
        }
    }
}

private class FolderIntegrationOps(
    private val apiServer: BitwardenSyncV2TestServer,
    private val store: FolderIntegrationStore,
) : EntitySyncOps<BitwardenFolder, FolderEntity> {
    override suspend fun readLocal(localId: String): BitwardenFolder? =
        store.locals[localId]

    override suspend fun insertOrUpdateLocally(entries: List<Pair<FolderEntity, BitwardenFolder?>>) {
        entries.forEach { (serverFolder, localFolder) ->
            val localId = localFolder?.folderId ?: "local-${serverFolder.id}"
            store.locals[localId] =
                BitwardenFolder
                    .encrypted(
                        accountId = ACCOUNT_ID,
                        folderId = localId,
                        entity = serverFolder,
                    )
        }
    }

    override suspend fun updateLocally(
        entries: List<LocalUpdateEntry<FolderEntity, BitwardenFolder>>,
    ): LocalUpdateResult {
        var applied = 0
        var skipped = 0
        entries.forEach { entry ->
            val current = store.locals[entry.localId]
            if (entry.shouldUpdate(current)) {
                store.locals[entry.localId] =
                    BitwardenFolder
                        .encrypted(
                            accountId = ACCOUNT_ID,
                            folderId = entry.initialLocal.folderId,
                            entity = entry.server,
                        )
                applied++
            } else {
                skipped++
            }
        }
        return LocalUpdateResult(
            applied = applied,
            skipped = skipped,
        )
    }

    override suspend fun deleteLocally(localIds: List<String>) {
        localIds.forEach(store.locals::remove)
    }

    override suspend fun saveLocal(
        local: BitwardenFolder,
        previousLocal: BitwardenFolder?,
    ) {
        store.locals[local.folderId] = local
    }

    override suspend fun pushToServer(
        local: BitwardenFolder,
        server: FolderEntity?,
        force: Boolean,
    ): RemoteWriteOutcome<BitwardenFolder> {
        val response =
            if (server == null) {
                apiServer.env.api.folders.post(
                    httpClient = apiServer.client,
                    env = apiServer.env,
                    token = apiServer.token,
                    body = FolderRequest(name = local.name),
                )
            } else {
                apiServer.env.api.folders.put(
                    httpClient = apiServer.client,
                    env = apiServer.env,
                    token = apiServer.token,
                    id = server.id,
                    body = FolderRequest(name = local.name),
                )
            }
        val decoded =
            BitwardenFolder
                .encrypted(
                    accountId = ACCOUNT_ID,
                    folderId = local.folderId,
                    entity = response,
                )
        return RemoteWriteOutcome.Upsert(decoded)
    }

    override suspend fun deleteOnServer(
        local: BitwardenFolder,
        serverId: String,
    ): RemoteWriteOutcome<BitwardenFolder> {
        apiServer.env.api.folders.delete(
            httpClient = apiServer.client,
            env = apiServer.env,
            token = apiServer.token,
            id = serverId,
        )
        return RemoteWriteOutcome.DeleteLocal
    }

    override suspend fun mergeConflict(
        local: BitwardenFolder,
        server: FolderEntity,
    ): RemoteWriteOutcome<BitwardenFolder> =
        RemoteWriteOutcome.Upsert(
            BitwardenFolder
                .encrypted(
                    accountId = ACCOUNT_ID,
                    folderId = local.folderId,
                    entity = server,
                ),
        )
}
