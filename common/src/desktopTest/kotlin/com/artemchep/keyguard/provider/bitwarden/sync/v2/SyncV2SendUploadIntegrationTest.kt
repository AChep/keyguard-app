package com.artemchep.keyguard.provider.bitwarden.sync.v2

import com.artemchep.keyguard.provider.bitwarden.transport.BitwardenHttpClientProvider
import com.artemchep.keyguard.common.service.logging.LogRepositoryBridge
import com.artemchep.keyguard.core.store.bitwarden.BitwardenMeta
import com.artemchep.keyguard.core.store.bitwarden.BitwardenSend
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.core.store.DatabaseSyncer
import com.artemchep.keyguard.crypto.CipherEncryptorImpl
import com.artemchep.keyguard.crypto.CryptoGeneratorJvm
import com.artemchep.keyguard.crypto.NativeGpgCertificateMaterialReconciler
import com.artemchep.keyguard.copy.Base64ServiceJvm
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.provider.bitwarden.api.builder.api
import com.artemchep.keyguard.provider.bitwarden.codec.transform
import com.artemchep.keyguard.provider.bitwarden.entity.SendEntity
import com.artemchep.keyguard.provider.bitwarden.entity.SendFileEntity
import com.artemchep.keyguard.provider.bitwarden.entity.SendTypeEntity
import com.artemchep.keyguard.provider.bitwarden.sync.v2.bitwarden.SyncByBitwardenTokenV2Impl
import com.artemchep.keyguard.provider.bitwarden.sync.v2.core.EntityTypeOutcome
import com.artemchep.keyguard.provider.bitwarden.sync.v2.bitwarden.ops.SendSyncOps
import com.artemchep.keyguard.provider.bitwarden.sync.v2.pipeline.EntitySyncConfig
import com.artemchep.keyguard.provider.bitwarden.sync.v2.pipeline.RemoteWriteOutcome
import com.artemchep.keyguard.provider.bitwarden.sync.v2.pipeline.SyncCoordinator
import com.artemchep.keyguard.provider.bitwarden.sync.v2.bitwarden.strategy.SendSyncStrategy
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadTarget
import com.artemchep.keyguard.provider.bitwarden.upload.portableCoordinator
import com.artemchep.keyguard.provider.bitwarden.codec.sendEncryptors
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenAccountCrypto
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadFile
import com.artemchep.keyguard.test.withTempDirectory
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.time.Instant
import kotlinx.io.Buffer

private suspend fun assertSendFailure(
    block: suspend () -> RemoteWriteOutcome<BitwardenSend>,
): RemoteWriteOutcome.Failure<BitwardenSend> =
    assertIs<RemoteWriteOutcome.Failure<BitwardenSend>>(block())

private val terminalSendFileReservationMessages =
    listOf(
        "Invalid content.",
        "Invalid content. File size hint is required.",
        "Max file size is 500 MB.",
        "File metadata is required for file sends.",
        "Email verified Sends require a premium membership",
        "Send is not of type \"file\".",
        "No file data.",
        "Not enough storage available.",
        "Due to an Enterprise Policy, you are only able to delete an existing Send.",
        "Due to an Enterprise Policy, you are not allowed to hide your email address from recipients " +
            "when creating or editing a Send.",
        "You must have premium status to use file Sends.",
        "You must confirm your email to use file Sends.",
        "This organization cannot use file sends.",
        "You cannot create a Send that is already expired. Adjust the expiration date and try again.",
        "You cannot have a Send with a deletion date in the past. Adjust the deletion date and try again.",
        "You cannot have a Send with a deletion date that far into the future. " +
            "Adjust the Deletion Date to a value less than 31 days from now and try again.",
        "You cannot have a Send with an expiration date in the past. Adjust the expiration date and try again.",
        "You cannot have a Send with an expiration date greater than the deletion date. " +
            "Adjust the expiration date and try again.",
        "You cannot save a Send having an invalid AuthType",
        "File uploads are disabled",
        "Send storage limit reached! Delete some sends to free up space",
        "Send storage limit exceeded with this file",
        "Send content is not a file",
    )

private val terminalSendFileDirectUploadMessages =
    listOf(
        "Invalid content.",
        "Send does not have file data",
        "Not a File Type Send.",
        "File has already been uploaded.",
        "File received does not match expected file length.",
        "Send is not a file type send.",
        "Send file size does not match.",
    )

class SyncV2SendUploadIntegrationTest {
    @Test
    fun portableSendUploadsAfterMovingAndRetiresOnlyAfterSaving() = runTest {
        withTempDirectory { dir ->
            val original = Files.createDirectory(dir.toRealPath().resolve("before"))
            val id = "send-local-1"
            val pending = portableCoordinator(original).stage(
                target = PendingUploadTarget.SendFile(ACCOUNT_ID, id),
                source = Buffer().apply { write("file body".encodeToByteArray()) },
                fileKey = ByteArray(64) { it.toByte() },
            )
            val database = createUploadTestDatabase().apply { insertUploadTestAccount() }
            val base64Service = Base64ServiceJvm()
            val send = testSend(
                localId = id,
                remoteId = null,
                localRevisionDate = T2,
                remoteRevisionDate = null,
                file = testSendFile(id = "file-local-1", pendingUpload = pending),
            ).copy(keyBase64 = base64Service.encodeToString(ByteArray(64) { (it + 65).toByte() }))
            database.sendQueries.insert(accountId = ACCOUNT_ID, sendId = id, data = send)

            val moved = Files.move(original, original.resolveSibling("after"))
            val coordinator = portableCoordinator(moved)
            val local = database.sendQueries.getBySendId(id).executeAsOne().data_
            val server = UploadTestServer()
            val generator = CryptoGeneratorJvm()
            val ops = SendSyncOps(
                accountId = ACCOUNT_ID,
                db = database,
                crypto = createUploadTestCrypto(cryptoGenerator = generator, base64Service = base64Service),
                cryptoGenerator = generator,
                base64Service = base64Service,
                httpClient = server.client,
                env = server.env,
                token = server.token,
                sendsApi = server.env.api.sends,
                pendingUploadCoordinator = coordinator,
            )
            val outcome = assertIs<RemoteWriteOutcome.Upsert<BitwardenSend>>(
                ops.pushToServer(local = local, server = null, force = false),
            )
            val path = moved.resolve("vault/send_uploads/$ACCOUNT_ID/$id.bin")
            server.assertUploadedBytes("post-send-file-data", Files.readAllBytes(path))
            assertTrue(coordinator.isUploaded(pending))
            ops.saveLocal(local = outcome.local, previousLocal = local)
            assertFalse(Files.exists(path))
            assertFalse(coordinator.isUploaded(pending))
            assertNull(database.sendQueries.getBySendId(id).executeAsOne().data_.file?.pendingUpload)
        }
    }

    @Test
    fun `production SendSyncOps upload failure after create deletes remote placeholder and keeps pending file`() = runTest {
        withTempUploadFile("production failed send bytes") { _, pendingUpload ->
            val server = UploadTestServer()
            server.nextSendFileUploadFailure = HttpStatusCode.InternalServerError
            val database = createUploadTestDatabase().apply { insertUploadTestAccount() }
            val cryptoGenerator = CryptoGeneratorJvm()
            val base64Service = Base64ServiceJvm()
            val crypto = createUploadTestCrypto(
                cryptoGenerator = cryptoGenerator,
                base64Service = base64Service,
            )
            val coordinator = UploadTestPendingUploadCoordinator()
            val local =
                testSend(
                    localId = "send-local-1",
                    remoteId = null,
                    localRevisionDate = T2,
                    remoteRevisionDate = null,
                    file =
                        testSendFile(
                            id = "file-local-1",
                            pendingUpload = pendingUpload,
                        ),
                ).copy(
                    keyBase64 = base64Service.encodeToString(ByteArray(64) { index -> (index + 65).toByte() }),
                )
            database.sendQueries.insert(
                accountId = local.accountId,
                sendId = local.sendId,
                data = local,
            )
            val ops = SendSyncOps(
                accountId = ACCOUNT_ID,
                db = database,
                crypto = crypto,
                cryptoGenerator = cryptoGenerator,
                base64Service = base64Service,
                httpClient = server.client,
                env = server.env,
                token = server.token,
                sendsApi = server.env.api.sends,
                pendingUploadCoordinator = coordinator,
            )

            val outcome = assertIs<EntityTypeOutcome.Completed>(
                SyncCoordinator().safeSyncEntityType(
                    EntitySyncConfig(
                        name = "sends",
                        strategy = SendSyncStrategy(),
                        localEntities = listOf(local),
                        serverEntities = emptyList(),
                        ops = ops,
                    ),
                ),
            )

            assertEquals(1, outcome.result.failures.size)
            val saved = database.sendQueries.getBySendId("send-local-1").executeAsOne().data_
            assertNull(saved.service.remote)
            assertEquals("file-local-1", saved.file?.id)
            assertEquals(pendingUpload, saved.file?.pendingUpload)
            assertEquals(500, saved.service.error?.code)
            assertNull(server.sends["send-created-1"])
            assertEquals(listOf("send-created-1"), server.deletedSendIds)
            assertEquals(
                listOf(
                    HttpMethod.Post to "/api/sends/file/v2",
                    HttpMethod.Post to "/api/sends/send-created-1/file/file-created-1",
                    HttpMethod.Delete to "/api/sends/send-created-1",
                ),
                server.requests.map { it.method to it.path },
            )
            assertEquals(emptyList(), coordinator.markUploadedCalls)
            assertEquals(emptyList(), coordinator.deleteCalls)
        }
    }

    @Test
    fun `production SendSyncOps clears stale error when merging successful remote metadata`() = runTest {
        withTempUploadFile("merged send bytes") { _, pendingUpload ->
            val fixture = createProductionSendOpsFixture(UploadTestServer())
            val staleError =
                BitwardenService.Error(
                    code = 503,
                    message = "previous send upload failed",
                    revisionDate = T0,
                )
            val current =
                testSend(
                    localId = "send-local-1",
                    remoteId = "send-remote-1",
                    localRevisionDate = T2,
                    remoteRevisionDate = T0,
                    file = testSendFile(
                        id = "file-local-1",
                        pendingUpload = pendingUpload,
                    ),
                ).let { send ->
                    send.copy(service = send.service.copy(error = staleError))
                }
            val remote =
                testSend(
                    localId = "send-local-1",
                    remoteId = "send-remote-1",
                    localRevisionDate = T4,
                    remoteRevisionDate = T4,
                    file = testSendFile(
                        id = "file-remote-1",
                        pendingUpload = pendingUpload,
                    ).copy(pendingUpload = null),
                )

            val merged =
                fixture.ops.mergeRemoteSuccessIntoChangedLocal(
                    current = current,
                    remoteLocal = remote,
                )

            assertEquals("send-remote-1", merged.service.remote?.id)
            assertEquals(T4, merged.service.remote?.revisionDate)
            assertNull(merged.service.error)
            assertEquals("file-remote-1", merged.file?.id)
            assertEquals(pendingUpload, merged.file?.pendingUpload)
        }
    }

    @Test
    fun `production SendSyncOps clears pending file on terminal reservation failures`() = runTest {
        terminalSendFileReservationMessages.forEach { message ->
            assertProductionSendPendingFileClearedOnFailure(message) { server ->
                server.nextSendFileReservationFailure = HttpStatusCode.BadRequest to message
            }
        }
    }

    @Test
    fun `production SendSyncOps clears pending file on terminal direct upload failures`() = runTest {
        terminalSendFileDirectUploadMessages.forEach { message ->
            assertProductionSendPendingFileClearedOnFailure(message) { server ->
                server.nextSendFileUploadFailure = HttpStatusCode.BadRequest
                server.nextSendFileUploadFailureMessage = message
            }
        }
    }

    @Test
    fun `production SendSyncOps preserves pending file on generic forbidden and not found direct upload failures`() = runTest {
        listOf(
            HttpStatusCode.Forbidden to "Forbidden",
            HttpStatusCode.NotFound to "Not Found",
        ).forEach { (status, message) ->
            assertProductionSendPendingFilePreservedOnFailure(
                message = message,
                expectedStatusCode = status,
            )
        }
    }

    @Test
    fun `production SendSyncOps preserves created remote state when terminal upload cleanup fails`() = runTest {
        withTempUploadFile("terminal send upload bytes") { _, pendingUpload ->
            val server = UploadTestServer()
            val fixture = createProductionSendOpsFixture(server)
            val local =
                testSend(
                    localId = "send-local-1",
                    remoteId = null,
                    localRevisionDate = T2,
                    remoteRevisionDate = null,
                    file =
                        testSendFile(
                            id = "file-local-1",
                            pendingUpload = pendingUpload,
                        ),
                ).copy(
                    keyBase64 = fixture.sendKeyBase64(),
                )
            fixture.database.sendQueries.insert(
                accountId = local.accountId,
                sendId = local.sendId,
                data = local,
            )
            server.nextSendFileUploadFailure = HttpStatusCode.BadRequest
            server.nextSendFileUploadFailureMessage =
                "File received does not match expected file length."
            server.sendDeleteFailuresById["send-created-1"] = HttpStatusCode.InternalServerError

            val failure = assertSendFailure {
                fixture.ops.pushToServer(
                    local = local,
                    server = null,
                    force = false,
                )
            }
            val failedLocal =
                fixture.ops.markRemoteFailure(
                    local = local,
                    remoteLocal = failure.partialRemoteLocal,
                    error = failure.cause,
                )
            fixture.ops.saveLocal(
                local = failedLocal,
                previousLocal = local,
            )

            val saved = fixture.database.sendQueries.getBySendId("send-local-1").executeAsOne().data_
            assertEquals("send-created-1", failure.partialRemoteLocal?.service?.remote?.id)
            assertEquals("send-created-1", saved.service.remote?.id)
            assertEquals("file-created-1", failure.partialRemoteLocal?.file?.id)
            assertEquals("file-created-1", saved.file?.id)
            assertNull(failure.partialRemoteLocal?.file?.pendingUpload)
            assertNull(saved.file?.pendingUpload)
            assertEquals(HttpStatusCode.BadRequest.value, saved.service.error?.code)
            assertTrue(
                saved.service.error?.message?.contains("File received does not match expected file length") == true,
            )
            assertEquals(listOf(pendingUpload), fixture.coordinator.deleteCalls)
            assertEquals(emptyList(), fixture.coordinator.markUploadedCalls)
            assertEquals(listOf("send-created-1"), server.deletedSendIds)
            assertTrue("send-created-1" in server.sends)
        }
    }

    @Test
    fun `production SendSyncOps remote refresh preserves pending send upload`() = runTest {
        withTempUploadFile("refreshed send bytes") { _, pendingUpload ->
            val server = UploadTestServer()
            val database = createUploadTestDatabase().apply { insertUploadTestAccount() }
            val cryptoGenerator = CryptoGeneratorJvm()
            val base64Service = Base64ServiceJvm()
            val crypto = createUploadTestCrypto(
                cryptoGenerator = cryptoGenerator,
                base64Service = base64Service,
            )
            val coordinator = UploadTestPendingUploadCoordinator()
            val local =
                testSend(
                    localId = "send-local-1",
                    remoteId = "send-remote-1",
                    localRevisionDate = T0,
                    remoteRevisionDate = T0,
                    file =
                        testSendFile(
                            id = "file-remote-1",
                            fileName = "send.bin",
                            pendingUpload = pendingUpload,
                        ),
                ).copy(
                    keyBase64 = base64Service.encodeToString(ByteArray(64) { index -> (index + 65).toByte() }),
                )
            database.sendQueries.insert(
                accountId = local.accountId,
                sendId = local.sendId,
                data = local,
            )

            val remoteModel =
                local.copy(
                    revisionDate = T1,
                    service =
                        local.service.copy(
                            remote =
                                requireNotNull(local.service.remote).copy(
                                    revisionDate = T1,
                                ),
                        ),
                    name = "Remote Send",
                    notes = "Remote edit",
                    file = requireNotNull(local.file).copy(pendingUpload = null),
                )
            val remote = remoteModel.toEncryptedSendEntity(
                crypto = crypto,
                cryptoGenerator = cryptoGenerator,
                base64Service = base64Service,
            )
            val ops = SendSyncOps(
                accountId = ACCOUNT_ID,
                db = database,
                crypto = crypto,
                cryptoGenerator = cryptoGenerator,
                base64Service = base64Service,
                httpClient = server.client,
                env = server.env,
                token = server.token,
                sendsApi = server.env.api.sends,
                pendingUploadCoordinator = coordinator,
            )

            val outcome = SyncCoordinator().safeSyncEntityType(
                EntitySyncConfig(
                    name = "sends",
                    strategy = SendSyncStrategy(),
                    localEntities = listOf(local),
                    serverEntities = listOf(remote),
                    ops = ops,
                ),
            )

            assertIs<EntityTypeOutcome.Completed>(outcome)
            val saved = database.sendQueries.getBySendId("send-local-1").executeAsOne().data_
            assertEquals(T1, saved.revisionDate)
            assertEquals("Remote Send", saved.name)
            assertEquals("Remote edit", saved.notes)
            assertEquals(pendingUpload, saved.file?.pendingUpload)
            assertEquals(emptyList(), coordinator.deleteCalls)
        }
    }

    @Test
    fun `production SendSyncOps remote refresh propagates upload marker cancellation`() = runTest {
        withTempUploadFile("cancelled marker send bytes") { _, pendingUpload ->
            val server = UploadTestServer()
            val database = createUploadTestDatabase().apply { insertUploadTestAccount() }
            val cryptoGenerator = CryptoGeneratorJvm()
            val base64Service = Base64ServiceJvm()
            val crypto = createUploadTestCrypto(
                cryptoGenerator = cryptoGenerator,
                base64Service = base64Service,
            )
            val coordinator = UploadTestPendingUploadCoordinator(
                isUploadedFailure = CancellationException("cancelled upload marker check"),
            )
            val local =
                testSend(
                    localId = "send-local-1",
                    remoteId = "send-remote-1",
                    localRevisionDate = T0,
                    remoteRevisionDate = T0,
                    file =
                        testSendFile(
                            id = "file-remote-1",
                            fileName = "send.bin",
                            pendingUpload = pendingUpload,
                        ),
                ).copy(
                    keyBase64 = base64Service.encodeToString(ByteArray(64) { index -> (index + 65).toByte() }),
                )
            database.sendQueries.insert(
                accountId = local.accountId,
                sendId = local.sendId,
                data = local,
            )

            val remoteModel =
                local.copy(
                    revisionDate = T1,
                    service =
                        local.service.copy(
                            remote =
                                requireNotNull(local.service.remote).copy(
                                    revisionDate = T1,
                                ),
                        ),
                    file = requireNotNull(local.file).copy(pendingUpload = null),
                )
            val remote = remoteModel.toEncryptedSendEntity(
                crypto = crypto,
                cryptoGenerator = cryptoGenerator,
                base64Service = base64Service,
            )
            val ops = SendSyncOps(
                accountId = ACCOUNT_ID,
                db = database,
                crypto = crypto,
                cryptoGenerator = cryptoGenerator,
                base64Service = base64Service,
                httpClient = server.client,
                env = server.env,
                token = server.token,
                sendsApi = server.env.api.sends,
                pendingUploadCoordinator = coordinator,
            )

            assertFailsWith<CancellationException> {
                SyncCoordinator().safeSyncEntityType(
                    EntitySyncConfig(
                        name = "sends",
                        strategy = SendSyncStrategy(),
                        localEntities = listOf(local),
                        serverEntities = listOf(remote),
                        ops = ops,
                    ),
                )
            }
            val saved = database.sendQueries.getBySendId("send-local-1").executeAsOne().data_
            assertEquals(T0, saved.revisionDate)
            assertEquals(pendingUpload, saved.file?.pendingUpload)
        }
    }

    @Test
    fun `production SendSyncOps local delete removes pending staged file`() = runTest {
        withTempUploadFile("deleted send bytes") { _, pendingUpload ->
            val server = UploadTestServer()
            val database = createUploadTestDatabase().apply { insertUploadTestAccount() }
            val cryptoGenerator = CryptoGeneratorJvm()
            val base64Service = Base64ServiceJvm()
            val crypto = createUploadTestCrypto(
                cryptoGenerator = cryptoGenerator,
                base64Service = base64Service,
            )
            val coordinator = UploadTestPendingUploadCoordinator()
            val local =
                testSend(
                    localId = "send-local-1",
                    remoteId = "send-remote-1",
                    localRevisionDate = T2,
                    remoteRevisionDate = T0,
                    file =
                        testSendFile(
                            id = "file-remote-1",
                            pendingUpload = pendingUpload,
                        ),
                )
            database.sendQueries.insert(
                accountId = local.accountId,
                sendId = local.sendId,
                data = local,
            )
            val ops = SendSyncOps(
                accountId = ACCOUNT_ID,
                db = database,
                crypto = crypto,
                cryptoGenerator = cryptoGenerator,
                base64Service = base64Service,
                httpClient = server.client,
                env = server.env,
                token = server.token,
                sendsApi = server.env.api.sends,
                pendingUploadCoordinator = coordinator,
            )

            val outcome = SyncCoordinator().safeSyncEntityType(
                EntitySyncConfig(
                    name = "sends",
                    strategy = SendSyncStrategy(),
                    localEntities = listOf(local),
                    serverEntities = emptyList(),
                    ops = ops,
                ),
            )

            assertIs<EntityTypeOutcome.Completed>(outcome)
            assertNull(database.sendQueries.getBySendId("send-local-1").executeAsOneOrNull())
            assertEquals(listOf(pendingUpload), coordinator.deleteCalls)
        }
    }

    @Test
    fun `production SendSyncOps delete forever deletes remote send and local row`() = runTest {
        withTempUploadFile("deleted send bytes") { _, pendingUpload ->
            val server = UploadTestServer()
            val database = createUploadTestDatabase().apply { insertUploadTestAccount() }
            val cryptoGenerator = CryptoGeneratorJvm()
            val base64Service = Base64ServiceJvm()
            val crypto = createUploadTestCrypto(
                cryptoGenerator = cryptoGenerator,
                base64Service = base64Service,
            )
            val coordinator = UploadTestPendingUploadCoordinator()
            val remote =
                testSendEntity(
                    id = "send-remote-1",
                    file = testSendFileEntity(
                        id = "file-remote-1",
                        size = pendingUpload.encryptedSize,
                    ),
                )
            server.sends[remote.id] = remote
            val local =
                testSend(
                    localId = "send-local-1",
                    remoteId = remote.id,
                    localRevisionDate = T2,
                    remoteRevisionDate = T0,
                    file =
                        testSendFile(
                            id = "file-remote-1",
                            pendingUpload = pendingUpload,
                        ),
                ).let { send ->
                    send.copy(
                        service = send.service.copy(
                            deleted = true,
                        ),
                    )
                }
            database.sendQueries.insert(
                accountId = local.accountId,
                sendId = local.sendId,
                data = local,
            )
            val ops = SendSyncOps(
                accountId = ACCOUNT_ID,
                db = database,
                crypto = crypto,
                cryptoGenerator = cryptoGenerator,
                base64Service = base64Service,
                httpClient = server.client,
                env = server.env,
                token = server.token,
                sendsApi = server.env.api.sends,
                pendingUploadCoordinator = coordinator,
            )

            val outcome = SyncCoordinator().safeSyncEntityType(
                EntitySyncConfig(
                    name = "sends",
                    strategy = SendSyncStrategy(),
                    localEntities = listOf(local),
                    serverEntities = listOf(remote),
                    ops = ops,
                ),
            )

            assertIs<EntityTypeOutcome.Completed>(outcome)
            assertNull(database.sendQueries.getBySendId("send-local-1").executeAsOneOrNull())
            assertNull(server.sends["send-remote-1"])
            assertEquals(listOf("send-remote-1"), server.deletedSendIds)
            assertEquals(
                listOf(HttpMethod.Delete to "/api/sends/send-remote-1"),
                server.requests.map { it.method to it.path },
            )
            assertEquals(listOf(pendingUpload), coordinator.deleteCalls)
        }
    }

    @Test
    fun `production SendSyncOps cleanup is scoped to saved send`() = runTest {
        withTempUploadFile("production send bytes a") { _, pendingUploadA ->
            withTempUploadFile("production send bytes b") { _, pendingUploadB ->
                val server = UploadTestServer()
                val database = createUploadTestDatabase().apply { insertUploadTestAccount() }
                val cryptoGenerator = CryptoGeneratorJvm()
                val base64Service = Base64ServiceJvm()
                val crypto = createUploadTestCrypto(
                    cryptoGenerator = cryptoGenerator,
                    base64Service = base64Service,
                )
                val coordinator = UploadTestPendingUploadCoordinator()
                val sendKeyBase64 = base64Service.encodeToString(ByteArray(64) { index -> (index + 65).toByte() })
                val localA =
                    testSend(
                        localId = "send-local-a",
                        remoteId = null,
                        localRevisionDate = T2,
                        remoteRevisionDate = null,
                        file =
                            testSendFile(
                                id = "file-local-a",
                                pendingUpload = pendingUploadA,
                            ),
                    ).copy(keyBase64 = sendKeyBase64)
                val localB =
                    testSend(
                        localId = "send-local-b",
                        remoteId = null,
                        localRevisionDate = T2,
                        remoteRevisionDate = null,
                        file =
                            testSendFile(
                                id = "file-local-b",
                                pendingUpload = pendingUploadB,
                            ),
                    ).copy(keyBase64 = sendKeyBase64)
                listOf(localA, localB).forEach { local ->
                    database.sendQueries.insert(
                        accountId = local.accountId,
                        sendId = local.sendId,
                        data = local,
                    )
                }
                val ops = SendSyncOps(
                    accountId = ACCOUNT_ID,
                    db = database,
                    crypto = crypto,
                    cryptoGenerator = cryptoGenerator,
                    base64Service = base64Service,
                    httpClient = server.client,
                    env = server.env,
                    token = server.token,
                    sendsApi = server.env.api.sends,
                    pendingUploadCoordinator = coordinator,
                )

                val outcomeA = assertIs<RemoteWriteOutcome.Upsert<BitwardenSend>>(
                    ops.pushToServer(
                        local = localA,
                        server = null,
                        force = false,
                    ),
                )
                val outcomeB = assertIs<RemoteWriteOutcome.Upsert<BitwardenSend>>(
                    ops.pushToServer(
                        local = localB,
                        server = null,
                        force = false,
                    ),
                )

                ops.saveLocal(
                    local = outcomeB.local,
                    previousLocal = localB,
                )

                assertEquals(listOf(pendingUploadB), coordinator.deleteCalls)

                ops.saveLocal(
                    local = outcomeA.local,
                    previousLocal = localA,
                )

                assertEquals(listOf(pendingUploadB, pendingUploadA), coordinator.deleteCalls)
                assertEquals(listOf(pendingUploadA, pendingUploadB), coordinator.markUploadedCalls)
            }
        }
    }

    @Test
    fun `pending send upload is pushed when local and remote revisions match`() = runTest {
        withTempUploadFile("matched revision send bytes") { _, pendingUpload ->
            val server = UploadTestServer()
            val fixture = createProductionSendOpsFixture(server)
            val local = fixture.seedPendingSend(pendingUpload, localRevisionDate = T0)

            val result = fixture.syncSend(local)

            assertEquals(1, result.succeeded)
            assertNull(fixture.savedSend().file?.pendingUpload)
            assertTrue(server.uploadedSendFileBodies.getValue("file-remote-1").contains("matched revision send bytes"))
            // Only the file is new, so the send itself is not uploaded.
            assertEquals(
                listOf(
                    HttpMethod.Get to "/api/sends/send-remote-1/file/file-remote-1",
                    HttpMethod.Post to "/api/sends/send-remote-1/file/file-remote-1",
                    HttpMethod.Get to "/api/sends/send-remote-1",
                ),
                server.requests.map { it.method to it.path },
            )
            assertEquals(listOf(pendingUpload), fixture.coordinator.markUploadedCalls)
            assertEquals(listOf(pendingUpload), fixture.coordinator.deleteCalls)
        }
    }

    @Test
    fun `SyncByBitwardenTokenV2Impl processes pending send upload when revision is unchanged`() = runTest {
        withTempUploadFile("full sync send bytes") { _, pendingUpload ->
            val server = UploadTestServer()
            server.revisionDate = "rev-stable"
            val database = createUploadTestDatabase()
            val cryptoGenerator = CryptoGeneratorJvm()
            val base64Service = Base64ServiceJvm()
            val cipherEncryptor = CipherEncryptorImpl(
                cryptoGenerator = cryptoGenerator,
                base64Service = base64Service,
            )
            val (user, profile) = createUploadTestUserAndProfile(
                server = server,
                cipherEncryptor = cipherEncryptor,
                base64Service = base64Service,
            )
            database.accountQueries.insert(accountId = user.id, data = user)
            server.profile = profile
            val coordinator = UploadTestPendingUploadCoordinator()
            val local =
                testSend(
                    localId = "send-local-1",
                    remoteId = null,
                    localRevisionDate = T2,
                    remoteRevisionDate = null,
                    file =
                        testSendFile(
                            id = "file-local-1",
                            pendingUpload = pendingUpload,
                        ),
                ).copy(
                    keyBase64 = base64Service.encodeToString(ByteArray(64) { index -> (index + 65).toByte() }),
                )
            database.sendQueries.insert(
                accountId = local.accountId,
                sendId = local.sendId,
                data = local,
            )
            database.metaQueries.insert(
                accountId = ACCOUNT_ID,
                data =
                    BitwardenMeta(
                        accountId = ACCOUNT_ID,
                        lastSyncResult = BitwardenMeta.LastSyncResult.Success,
                        lastServerRevisionDate = "rev-stable",
                        lastSyncServiceVersion = BitwardenService.VERSION,
                        lastSyncKnownTypesVersion = BitwardenMeta.KNOWN_TYPES_VERSION,
                    ),
            )
            val sync = SyncByBitwardenTokenV2Impl(
                logRepository = LogRepositoryBridge(emptyList()),
                cipherEncryptor = cipherEncryptor,
                cryptoGenerator = cryptoGenerator,
                base64Service = base64Service,
                getPasswordStrength = UploadTestPasswordStrength,
                json = UploadTestServer.json,
                httpClientProvider = BitwardenHttpClientProvider { server.client },
                db = UploadTestVaultDatabaseManager(database),
                dbSyncer = DatabaseSyncer(cryptoGenerator),
                pendingUploadCoordinator = coordinator,
                watchdog = UploadTestWatchdog,
                markBackupAsDirty = UploadTestMarkBackupAsDirty,
                gpgCertificateMaterialReconciler = NativeGpgCertificateMaterialReconciler,
            )

            sync.invoke(user).invoke()

            val saved = database.sendQueries.getBySendId("send-local-1").executeAsOne().data_
            assertEquals("send-created-1", saved.service.remote?.id)
            assertEquals("file-created-1", saved.file?.id)
            assertNull(saved.file?.pendingUpload)
            assertTrue(server.uploadedSendFileBodies.getValue("file-created-1").contains("full sync send bytes"))
            assertEquals("rev-stable", database.metaQueries.getByAccountId(ACCOUNT_ID).executeAsOne().data_.lastServerRevisionDate)
            assertEquals(
                listOf(
                    HttpMethod.Get to "/api/accounts/revision-date",
                    HttpMethod.Get to "/api/sync",
                    HttpMethod.Post to "/api/sends/file/v2",
                    HttpMethod.Post to "/api/sends/send-created-1/file/file-created-1",
                    HttpMethod.Get to "/api/sends/send-created-1",
                ),
                server.requests.map { it.method to it.path },
            )
            assertEquals(listOf(pendingUpload), coordinator.markUploadedCalls)
            assertEquals(listOf(pendingUpload), coordinator.deleteCalls)
        }
    }

    @Test
    fun `existing send file upload fetches upload target uploads bytes and clears pending state`() = runTest {
        withTempUploadFile("send update bytes") { _, pendingUpload ->
            val server = UploadTestServer()
            val fixture = createProductionSendOpsFixture(server)
            val local = fixture.seedPendingSend(pendingUpload, localRevisionDate = T2)

            val result = fixture.syncSend(local)

            assertEquals(1, result.succeeded)
            val saved = fixture.savedSend()
            assertEquals("file-remote-1", saved.file?.id)
            assertNull(saved.file?.pendingUpload)
            assertTrue(server.uploadedSendFileBodies.getValue("file-remote-1").contains("send update bytes"))
            assertEquals(
                listOf(
                    HttpMethod.Put to "/api/sends/send-remote-1",
                    HttpMethod.Get to "/api/sends/send-remote-1/file/file-remote-1",
                    HttpMethod.Post to "/api/sends/send-remote-1/file/file-remote-1",
                    HttpMethod.Get to "/api/sends/send-remote-1",
                ),
                server.requests.map { it.method to it.path },
            )
            assertEquals(listOf(pendingUpload), fixture.coordinator.markUploadedCalls)
            assertEquals(listOf(pendingUpload), fixture.coordinator.deleteCalls)
        }
    }

    @Test
    fun `send uploaded marker reconciles matching remote file without reuploading bytes`() = runTest {
        withTempUploadFile("already uploaded send bytes") { _, pendingUpload ->
            val server = UploadTestServer()
            val coordinator = UploadTestPendingUploadCoordinator(uploaded = setOf(pendingUpload))
            val fixture = createProductionSendOpsFixture(server, coordinator)
            val local = fixture.seedPendingSend(pendingUpload, localRevisionDate = T2)

            val result = fixture.syncSend(local)

            assertEquals(1, result.succeeded)
            assertNull(fixture.savedSend().file?.pendingUpload)
            assertEquals(emptyMap(), server.uploadedSendFileBodies)
            assertEquals(
                listOf(
                    HttpMethod.Put to "/api/sends/send-remote-1",
                    HttpMethod.Get to "/api/sends/send-remote-1",
                ),
                server.requests.map { it.method to it.path },
            )
            assertEquals(emptyList(), coordinator.markUploadedCalls)
            assertEquals(listOf(pendingUpload), coordinator.deleteCalls)
        }
    }

    @Test
    fun `send uploaded marker with mismatched remote file reuploads bytes`() = runTest {
        withTempUploadFile("reuploaded send bytes") { _, pendingUpload ->
            val server = UploadTestServer()
            val coordinator = UploadTestPendingUploadCoordinator(uploaded = setOf(pendingUpload))
            val fixture = createProductionSendOpsFixture(server, coordinator)
            val local = fixture.seedPendingSend(
                pendingUpload = pendingUpload,
                localRevisionDate = T2,
                remoteFileName = "other.bin",
                remoteFileSize = 999L,
            )

            val result = fixture.syncSend(local)

            assertEquals(1, result.succeeded)
            assertTrue(
                server.uploadedSendFileBodies["file-remote-1"]?.contains("reuploaded send bytes") == true,
            )
            // The server still lists the other file, so the staged one is kept.
            assertEquals(pendingUpload, fixture.savedSend().file?.pendingUpload)
            assertEquals(emptyList(), coordinator.deleteCalls)
            assertEquals(listOf(pendingUpload), coordinator.markUploadedCalls)
        }
    }

    @Test
    fun `send upload failure after create keeps remote metadata when cleanup delete fails`() = runTest {
        withTempUploadFile("failed send bytes") { _, pendingUpload ->
            val server = UploadTestServer()
            server.nextSendFileUploadFailure = HttpStatusCode.InternalServerError
            server.sendDeleteFailuresById["send-created-1"] = HttpStatusCode.InternalServerError
            val fixture = createProductionSendOpsFixture(server)
            val local =
                testSend(
                    localId = "send-local-1",
                    remoteId = null,
                    localRevisionDate = T2,
                    remoteRevisionDate = null,
                    file = testSendFile(
                        id = "file-local-1",
                        pendingUpload = pendingUpload,
                    ),
                ).copy(keyBase64 = fixture.sendKeyBase64())
            fixture.insertLocal(local)

            val result = fixture.syncSend(local)

            assertEquals(1, result.failures.size)
            val saved = fixture.savedSend()
            assertEquals("send-created-1", saved.service.remote?.id)
            assertEquals("file-created-1", saved.file?.id)
            assertEquals(pendingUpload, saved.file?.pendingUpload)
            assertEquals(500, saved.service.error?.code)
            assertEquals("send-created-1", server.sends["send-created-1"]?.id)
            assertEquals(listOf("send-created-1"), server.deletedSendIds)
            assertEquals(
                listOf(
                    HttpMethod.Post to "/api/sends/file/v2",
                    HttpMethod.Post to "/api/sends/send-created-1/file/file-created-1",
                    HttpMethod.Delete to "/api/sends/send-created-1",
                ),
                server.requests.map { it.method to it.path },
            )
            assertEquals(emptyList(), fixture.coordinator.markUploadedCalls)
            assertEquals(emptyList(), fixture.coordinator.deleteCalls)
        }
    }

    @Test
    fun `send upload failure after update keeps pending file referenced`() = runTest {
        withTempUploadFile("failed send update bytes") { _, pendingUpload ->
            val server = UploadTestServer()
            server.nextSendFileUploadFailure = HttpStatusCode.InternalServerError
            val fixture = createProductionSendOpsFixture(server)
            val local = fixture.seedPendingSend(pendingUpload, localRevisionDate = T2)

            val result = fixture.syncSend(local)

            assertEquals(1, result.failures.size)
            val saved = fixture.savedSend()
            assertEquals("send-remote-1", saved.service.remote?.id)
            // The update itself reached the server before the upload failed.
            assertEquals(T4, saved.service.remote?.revisionDate)
            assertEquals(pendingUpload, saved.file?.pendingUpload)
            assertEquals(500, saved.service.error?.code)
            assertEquals(emptyList(), fixture.coordinator.markUploadedCalls)
            assertEquals(emptyList(), fixture.coordinator.deleteCalls)
        }
    }

    @Test
    fun `send uploaded marker with missing refreshed send preserves pending file`() = runTest {
        withTempUploadFile("missing refreshed send bytes") { _, pendingUpload ->
            val server = UploadTestServer()
            server.nextSendGetFailure = HttpStatusCode.NotFound
            val coordinator = UploadTestPendingUploadCoordinator(uploaded = setOf(pendingUpload))
            val fixture = createProductionSendOpsFixture(server, coordinator)
            val local = fixture.seedPendingSend(pendingUpload, localRevisionDate = T2)

            val result = fixture.syncSend(local)

            assertEquals(1, result.failures.size)
            val saved = fixture.savedSend()
            assertEquals("send-remote-1", saved.service.remote?.id)
            assertEquals(pendingUpload, saved.file?.pendingUpload)
            assertEquals(404, saved.service.error?.code)
            assertEquals(emptyMap(), server.uploadedSendFileBodies)
            assertEquals(emptyList(), coordinator.deleteCalls)
        }
    }
}

private suspend fun assertProductionSendPendingFileClearedOnFailure(
    message: String,
    configureServer: (UploadTestServer) -> Unit,
) {
    withTempUploadFile("terminal send upload bytes") { _, pendingUpload ->
        val server = UploadTestServer()
        val fixture = createProductionSendOpsFixture(server)
        val local =
            testSend(
                localId = "send-local-1",
                remoteId = null,
                localRevisionDate = T2,
                remoteRevisionDate = null,
                file =
                    testSendFile(
                        id = "file-local-1",
                        pendingUpload = pendingUpload,
                    ),
            ).copy(
                keyBase64 = fixture.sendKeyBase64(),
            )
        fixture.database.sendQueries.insert(
            accountId = local.accountId,
            sendId = local.sendId,
            data = local,
        )
        configureServer(server)

        val failure = assertSendFailure {
            fixture.ops.pushToServer(
                local = local,
                server = null,
                force = false,
            )
        }
        val failedLocal =
            fixture.ops.markRemoteFailure(
                local = local,
                remoteLocal = failure.partialRemoteLocal,
                error = failure.cause,
            )
        fixture.ops.saveLocal(
            local = failedLocal,
            previousLocal = local,
        )

        val saved = fixture.database.sendQueries.getBySendId("send-local-1").executeAsOne().data_
        assertNull(failure.partialRemoteLocal?.file?.pendingUpload, message)
        assertNull(saved.file?.pendingUpload, message)
        assertEquals(HttpStatusCode.BadRequest.value, saved.service.error?.code, message)
        assertTrue(saved.service.error?.message?.contains(message) == true, message)
        assertEquals(listOf(pendingUpload), fixture.coordinator.deleteCalls, message)
        assertEquals(emptyList(), fixture.coordinator.markUploadedCalls, message)
        assertEquals(emptyMap(), server.uploadedSendFileBodies, message)
    }
}

private suspend fun assertProductionSendPendingFilePreservedOnFailure(
    message: String,
    expectedStatusCode: HttpStatusCode,
) {
    withTempUploadFile("generic send upload bytes") { _, pendingUpload ->
        val server = UploadTestServer()
        val fixture = createProductionSendOpsFixture(server)
        val local =
            testSend(
                localId = "send-local-1",
                remoteId = null,
                localRevisionDate = T2,
                remoteRevisionDate = null,
                file =
                    testSendFile(
                        id = "file-local-1",
                        pendingUpload = pendingUpload,
                    ),
            ).copy(
                keyBase64 = fixture.sendKeyBase64(),
            )
        fixture.database.sendQueries.insert(
            accountId = local.accountId,
            sendId = local.sendId,
            data = local,
        )
        server.nextSendFileUploadFailure = expectedStatusCode
        server.nextSendFileUploadFailureMessage = message

        val failure = assertSendFailure {
            fixture.ops.pushToServer(
                local = local,
                server = null,
                force = false,
            )
        }
        val failedLocal =
            fixture.ops.markRemoteFailure(
                local = local,
                remoteLocal = failure.partialRemoteLocal,
                error = failure.cause,
            )
        fixture.ops.saveLocal(
            local = failedLocal,
            previousLocal = local,
        )

        val saved = fixture.database.sendQueries.getBySendId("send-local-1").executeAsOne().data_
        assertNull(saved.service.remote, message)
        assertEquals("file-local-1", saved.file?.id, message)
        assertEquals(pendingUpload, saved.file?.pendingUpload, message)
        assertEquals(expectedStatusCode.value, saved.service.error?.code, message)
        assertNull(server.sends["send-created-1"], message)
        assertEquals(listOf("send-created-1"), server.deletedSendIds, message)
        assertEquals(emptyList(), fixture.coordinator.deleteCalls, message)
        assertEquals(emptyList(), fixture.coordinator.markUploadedCalls, message)
    }
}

private data class ProductionSendOpsFixture(
    private val server: UploadTestServer,
    val database: Database,
    val crypto: BitwardenAccountCrypto,
    val cryptoGenerator: CryptoGeneratorJvm,
    val base64Service: Base64ServiceJvm,
    val coordinator: UploadTestPendingUploadCoordinator,
    val ops: SendSyncOps,
) {
    fun sendKeyBase64(): String =
        base64Service.encodeToString(ByteArray(64) { index -> (index + 65).toByte() })

    fun insertLocal(send: BitwardenSend) {
        database.sendQueries.insert(
            accountId = send.accountId,
            sendId = send.sendId,
            data = send,
        )
    }

    fun savedSend(): BitwardenSend =
        database.sendQueries.getBySendId("send-local-1").executeAsOne().data_

    /** Saves a send that is on the server already and has a file waiting for the upload. */
    fun seedPendingSend(
        pendingUpload: PendingUploadFile,
        localRevisionDate: Instant,
        remoteFileName: String = "send.bin",
        remoteFileSize: Long = pendingUpload.encryptedSize,
    ): BitwardenSend {
        val file = testSendFile(
            id = "file-remote-1",
            pendingUpload = pendingUpload,
        )
        val local = testSend(
            localId = "send-local-1",
            remoteId = "send-remote-1",
            localRevisionDate = localRevisionDate,
            remoteRevisionDate = T0,
            file = file,
        ).copy(keyBase64 = sendKeyBase64())
        val remote = local.copy(
            revisionDate = T0,
            file = file.copy(
                fileName = remoteFileName,
                size = remoteFileSize,
                pendingUpload = null,
            ),
        )
        server.seedSend(
            remote.toEncryptedSendEntity(
                crypto = crypto,
                cryptoGenerator = cryptoGenerator,
                base64Service = base64Service,
            ),
        )
        insertLocal(local)
        return local
    }

    suspend fun syncSend(local: BitwardenSend) = assertIs<EntityTypeOutcome.Completed>(
        SyncCoordinator().safeSyncEntityType(
            EntitySyncConfig(
                name = "sends",
                strategy = SendSyncStrategy(),
                localEntities = listOf(local),
                serverEntities = server.sends.values.toList(),
                ops = ops,
            ),
        ),
    ).result
}

private fun createProductionSendOpsFixture(
    server: UploadTestServer,
    coordinator: UploadTestPendingUploadCoordinator = UploadTestPendingUploadCoordinator(),
): ProductionSendOpsFixture {
    val database = createUploadTestDatabase().apply { insertUploadTestAccount() }
    val cryptoGenerator = CryptoGeneratorJvm()
    val base64Service = Base64ServiceJvm()
    val crypto = createUploadTestCrypto(
        cryptoGenerator = cryptoGenerator,
        base64Service = base64Service,
    )
    val ops = SendSyncOps(
        accountId = ACCOUNT_ID,
        db = database,
        crypto = crypto,
        cryptoGenerator = cryptoGenerator,
        base64Service = base64Service,
        httpClient = server.client,
        env = server.env,
        token = server.token,
        sendsApi = server.env.api.sends,
        pendingUploadCoordinator = coordinator,
    )
    return ProductionSendOpsFixture(
        server = server,
        database = database,
        crypto = crypto,
        cryptoGenerator = cryptoGenerator,
        base64Service = base64Service,
        coordinator = coordinator,
        ops = ops,
    )
}

private fun BitwardenSend.toEncryptedSendEntity(
    crypto: BitwardenAccountCrypto,
    cryptoGenerator: CryptoGeneratorJvm,
    base64Service: Base64ServiceJvm,
): SendEntity {
    val itemKey = requireNotNull(keyBase64).let(base64Service::decode)
    val (itemCrypto, globalCrypto) = crypto.sendEncryptors(
        cryptoGenerator = cryptoGenerator,
        keyMaterial = itemKey,
    )
    val encrypted = transform(
        itemCrypto = itemCrypto,
        globalCrypto = globalCrypto,
    )
    val encryptedFile = requireNotNull(encrypted.file)
    return SendEntity(
        id = requireNotNull(encrypted.service.remote?.id),
        accessId = encrypted.accessId,
        key = encrypted.keyBase64,
        type = SendTypeEntity.File,
        name = encrypted.name,
        notes = encrypted.notes,
        file =
            SendFileEntity(
                id = encryptedFile.id,
                fileName = encryptedFile.fileName,
                size = encryptedFile.size?.toString(),
                sizeName = encryptedFile.sizeName,
            ),
        accessCount = encrypted.accessCount,
        maxAccessCount = encrypted.maxAccessCount,
        revisionDate = encrypted.revisionDate,
        creationDate = encrypted.createdDate,
        expirationDate = encrypted.expirationDate,
        deletionDate = encrypted.deletedDate,
        password = encrypted.password,
        disabled = encrypted.disabled,
        hideEmail = encrypted.hideEmail,
        authType = null,
    )
}
