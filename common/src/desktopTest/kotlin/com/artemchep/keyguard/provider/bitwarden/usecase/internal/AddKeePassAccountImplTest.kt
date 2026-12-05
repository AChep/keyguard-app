package com.artemchep.keyguard.provider.bitwarden.usecase.internal

import com.artemchep.keyguard.common.exception.AccountAlreadyExistsException
import com.artemchep.keyguard.common.exception.PremiumException
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.GoogleDriveLocation
import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.common.model.S3AccessKey
import com.artemchep.keyguard.common.model.S3Bucket
import com.artemchep.keyguard.common.model.S3Location
import com.artemchep.keyguard.common.model.WebDavCredentials
import com.artemchep.keyguard.common.model.WebDavLocation
import com.artemchep.keyguard.common.service.file.FileServiceImpl
import com.artemchep.keyguard.common.service.googledrive.GoogleDriveClientFactory
import com.artemchep.keyguard.common.service.googledrive.InMemoryGoogleDriveClient
import com.artemchep.keyguard.common.service.keepass.FakeKeePassWebDavClientFactory
import com.artemchep.keyguard.common.service.keepass.prepareKeePassDatabase
import com.artemchep.keyguard.core.store.bitwarden.BitwardenProfile
import com.artemchep.keyguard.core.store.bitwarden.FileLocation
import com.artemchep.keyguard.core.store.bitwarden.KeePassToken
import com.artemchep.keyguard.core.store.bitwarden.OAuthAccount
import com.artemchep.keyguard.core.store.bitwarden.OAuthGrant
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.createTestDatabase
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.testBase64Service
import com.artemchep.keyguard.test.withTempDirectory
import java.nio.file.Files
import kotlin.io.path.writeBytes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class AddKeePassAccountImplTest {
    private val fileService = FileServiceImpl()

    @Test
    fun `queued add stores local token and queues sync`() = runTest {
        val testScope = this
        withTempDirectory("keyguard-add-keepass-test") { dir ->
            val db = createTestDatabase()
            val dbUri = dir.resolve("vault.kdbx").toUri().toString()
            val keyData = "key-file-data".encodeToByteArray()
            val keyUri = dir.resolve("vault.key").apply {
                writeBytes(keyData)
            }.toUri().toString()
            val fixture = createAddKeePassAccountFixture(db = db, scope = testScope)

            val accountId = fixture.useCase(
                addKeePassAccountParams(
                    mode = AddKeePassAccountParams.Mode.New(allowOverwrite = false),
                    dbUri = dbUri,
                    dbFileName = "custom-vault.kdbx",
                    keyUri = keyUri,
                    password = "secret",
                    managedByApp = true,
                    syncMode = AddKeePassAccountParams.SyncMode.Queued,
                ),
            ).bind()
            advanceUntilIdle()

            val token = db.accountQueries
                .getByAccountId(accountId.id)
                .executeAsOne()
                .data_
            val keePassToken = assertIs<KeePassToken>(token)
            assertEquals("secret", testBase64Service.decodeToString(keePassToken.key.passwordBase64))
            assertContentEquals(keyData, testBase64Service.decode(keePassToken.key.keyBase64!!))
            assertEquals("custom-vault.kdbx", keePassToken.database.fileName)
            val location = assertIs<FileLocation.Local>(keePassToken.database.location)
            assertEquals(dbUri, location.uri)
            assertEquals(true, location.managedByApp)
            assertEquals(listOf(accountId), fixture.queuedSyncs)
            assertEquals(emptyList(), fixture.directSyncs)
        }
    }

    @Test
    fun `open with wrong password fails before inserting account or scheduling sync`() = runTest {
        val testScope = this
        withTempDirectory("keyguard-add-keepass-test") { dir ->
            val dbUri = dir.resolve("vault.kdbx").toUri().toString()
            prepareKeePassDatabase(
                fileService = fileService,
                params = addKeePassAccountParams(
                    mode = AddKeePassAccountParams.Mode.New(allowOverwrite = false),
                    dbUri = dbUri,
                    password = "correct",
                ),
            )
            val db = createTestDatabase()
            val fixture = createAddKeePassAccountFixture(db = db, scope = testScope)

            assertFailsWith<Throwable> {
                fixture.useCase(
                    addKeePassAccountParams(
                        mode = AddKeePassAccountParams.Mode.Open,
                        dbUri = dbUri,
                        password = "wrong",
                        syncMode = AddKeePassAccountParams.SyncMode.Queued,
                    ),
                ).bind()
            }
            advanceUntilIdle()

            assertTrue(db.accountQueries.get().executeAsList().isEmpty())
            assertEquals(emptyList(), fixture.queuedSyncs)
            assertEquals(emptyList(), fixture.directSyncs)
        }
    }

    @Test
    fun `open of a copy of an added database fails before inserting account or scheduling sync`() = runTest {
        val testScope = this
        withTempDirectory("keyguard-add-keepass-test") { dir ->
            val dbPath = dir.resolve("vault.kdbx")
            val prepared = prepareKeePassDatabase(
                fileService = fileService,
                params = addKeePassAccountParams(
                    mode = AddKeePassAccountParams.Mode.New(allowOverwrite = false),
                    dbUri = dbPath.toUri().toString(),
                    password = "secret",
                ),
            )
            val db = createTestDatabase()
            val fixture = createAddKeePassAccountFixture(db = db, scope = testScope)
            val accountId = fixture.useCase(
                addKeePassAccountParams(
                    mode = AddKeePassAccountParams.Mode.Open,
                    dbUri = dbPath.toUri().toString(),
                    password = "secret",
                ),
            ).bind()
            // The first sync uses the root group UUID as the profile ID.
            db.profileQueries.insert(
                profileId = prepared.rootGroupId,
                accountId = accountId.id,
                data = BitwardenProfile(
                    accountId = accountId.id,
                    profileId = prepared.rootGroupId,
                    name = "",
                    keyBase64 = "",
                    privateKeyBase64 = "",
                    email = "",
                    masterPasswordHint = null,
                ),
            )
            advanceUntilIdle()

            val copyPath = Files.copy(dbPath, dir.resolve("vault-copy.kdbx"))
            assertFailsWith<AccountAlreadyExistsException> {
                fixture.useCase(
                    addKeePassAccountParams(
                        mode = AddKeePassAccountParams.Mode.Open,
                        dbUri = copyPath.toUri().toString(),
                        password = "secret",
                    ),
                ).bind()
            }
            advanceUntilIdle()

            assertEquals(accountId.id, db.accountQueries.get().executeAsList().single().accountId)
            assertEquals(listOf(accountId), fixture.queuedSyncs)
            assertEquals(emptyList(), fixture.directSyncs)
        }
    }

    @Test
    fun `open with missing database fails before inserting account or direct sync`() = runTest {
        val testScope = this
        withTempDirectory("keyguard-add-keepass-test") { dir ->
            val db = createTestDatabase()
            val fixture = createAddKeePassAccountFixture(db = db, scope = testScope)

            assertFailsWith<Throwable> {
                fixture.useCase(
                    addKeePassAccountParams(
                        mode = AddKeePassAccountParams.Mode.Open,
                        dbUri = dir.resolve("missing.kdbx").toUri().toString(),
                        password = "secret",
                        syncMode = AddKeePassAccountParams.SyncMode.Direct,
                    ),
                ).bind()
            }
            advanceUntilIdle()

            assertTrue(db.accountQueries.get().executeAsList().isEmpty())
            assertEquals(emptyList(), fixture.queuedSyncs)
            assertEquals(emptyList(), fixture.directSyncs)
        }
    }

    @Test
    fun `missing key file fails before inserting account or scheduling sync`() = runTest {
        val testScope = this
        withTempDirectory("keyguard-add-keepass-test") { dir ->
            val db = createTestDatabase()
            val fixture = createAddKeePassAccountFixture(db = db, scope = testScope)

            assertFailsWith<Throwable> {
                fixture.useCase(
                    addKeePassAccountParams(
                        mode = AddKeePassAccountParams.Mode.New(allowOverwrite = false),
                        dbUri = dir.resolve("vault.kdbx").toUri().toString(),
                        keyUri = dir.resolve("missing.key").toUri().toString(),
                        password = "secret",
                        syncMode = AddKeePassAccountParams.SyncMode.Queued,
                    ),
                ).bind()
            }
            advanceUntilIdle()

            assertTrue(db.accountQueries.get().executeAsList().isEmpty())
            assertEquals(emptyList(), fixture.queuedSyncs)
            assertEquals(emptyList(), fixture.directSyncs)
            assertFalse(Files.exists(dir.resolve("vault.kdbx")))
        }
    }

    @Test
    fun `queued add stores webdav username and password in token`() = runTest {
        val testScope = this
        val webDavClientFactory = FakeKeePassWebDavClientFactory()
        val db = createTestDatabase()
        val fixture = createAddKeePassAccountFixture(
            db = db,
            scope = testScope,
            webDavClientFactory = webDavClientFactory,
        )

        val dbUri = "https://example.com/dav/vault.kdbx"
        val accountId = fixture.useCase(
            addKeePassAccountParams(
                mode = AddKeePassAccountParams.Mode.New(allowOverwrite = false),
                dbUri = dbUri,
                password = "secret",
                webDav = webDavFile(
                    url = dbUri,
                    username = "alice",
                    password = "server-password",
                ),
                syncMode = AddKeePassAccountParams.SyncMode.Queued,
            ),
        ).bind()
        advanceUntilIdle()

        val token = db.accountQueries
            .getByAccountId(accountId.id)
            .executeAsOne()
            .data_
        val keePassToken = assertIs<KeePassToken>(token)
        val location = assertIs<FileLocation.WebDav>(keePassToken.database.location)
        assertEquals("alice", location.username)
        assertEquals("server-password", location.password?.value)
        assertEquals(listOf(accountId), fixture.queuedSyncs)
    }

    @Test
    fun `queued add stores s3 location in token`() = runTest {
        val testScope = this
        val db = createTestDatabase()
        val fixture = createAddKeePassAccountFixture(
            db = db,
            scope = testScope,
        )
        val s3 = S3Location.Object(
            bucket = S3Bucket(
                endpoint = "https://minio.lan:9000",
                region = null,
                name = "vaults",
                pathStyle = true,
            ),
            accessKey = S3AccessKey(
                accessKeyId = "AKID",
                secretAccessKey = Password("secret-key"),
            ),
            key = "dir/vault.kdbx",
        )

        val accountId = fixture.useCase(
            addKeePassAccountParams(
                mode = AddKeePassAccountParams.Mode.New(allowOverwrite = false),
                dbUri = "s3://vaults/dir/vault.kdbx",
                password = "secret",
                s3 = s3,
            ),
        ).bind()
        advanceUntilIdle()

        val token = db.accountQueries
            .getByAccountId(accountId.id)
            .executeAsOne()
            .data_
        val keePassToken = assertIs<KeePassToken>(token)
        val location = assertIs<FileLocation.S3>(keePassToken.database.location)
        assertEquals("https://minio.lan:9000", location.endpoint)
        assertNull(location.region)
        assertEquals("vaults", location.bucket)
        assertEquals("dir/vault.kdbx", location.key)
        assertEquals("AKID", location.accessKeyId)
        assertEquals("secret-key", location.secretAccessKey.value)
        assertTrue(location.pathStyle)
    }

    @Test
    fun `queued add stores google drive location in token`() = runTest {
        val drive = InMemoryGoogleDriveClient()
        val db = createTestDatabase()
        val fixture = createAddKeePassAccountFixture(
            db = db,
            scope = this,
            googleDriveClientFactory = GoogleDriveClientFactory { drive },
        )
        val folder = drive.putFolder("Keyguard")
        val googleDrive = GoogleDriveLocation.File(
            account = OAuthAccount(
                providerAccountId = "p1",
                email = "user@example.com",
                grant = OAuthGrant.GooglePlayServices,
            ),
            fileId = drive.generateFileIds(count = 1).single(),
            fileName = "vault.kdbx",
            parentId = folder.id,
            pathHint = "Keyguard/vault.kdbx",
        )

        val accountId = fixture.useCase(
            addKeePassAccountParams(
                mode = AddKeePassAccountParams.Mode.New(allowOverwrite = false),
                dbUri = "Keyguard/vault.kdbx",
                password = "secret",
                googleDrive = googleDrive,
            ),
        ).bind()
        advanceUntilIdle()

        val token = db.accountQueries
            .getByAccountId(accountId.id)
            .executeAsOne()
            .data_
        val keePassToken = assertIs<KeePassToken>(token)
        val location = assertIs<FileLocation.GoogleDrive>(keePassToken.database.location)
        assertEquals(googleDrive.fileId, location.fileId)
        assertEquals(folder.id, location.parentId)
        assertEquals("Keyguard/vault.kdbx", location.pathHint)
        assertEquals("user@example.com", location.account.email)
        // The new database was created under its reserved ID.
        assertTrue(drive.files.any { it.id == googleDrive.fileId })
        assertEquals(listOf(accountId), fixture.queuedSyncs)
    }

    @Test
    fun `queued add stores empty webdav password as null`() = runTest {
        val testScope = this
        val webDavClientFactory = FakeKeePassWebDavClientFactory()
        val db = createTestDatabase()
        val fixture = createAddKeePassAccountFixture(
            db = db,
            scope = testScope,
            webDavClientFactory = webDavClientFactory,
        )

        val dbUri = "https://example.com/dav/vault.kdbx"
        val accountId = fixture.useCase(
            addKeePassAccountParams(
                mode = AddKeePassAccountParams.Mode.New(allowOverwrite = false),
                dbUri = dbUri,
                password = "secret",
                webDav = webDavFile(
                    url = dbUri,
                    username = "alice",
                    password = "",
                ),
                syncMode = AddKeePassAccountParams.SyncMode.Queued,
            ),
        ).bind()
        advanceUntilIdle()

        val token = db.accountQueries
            .getByAccountId(accountId.id)
            .executeAsOne()
            .data_
        val keePassToken = assertIs<KeePassToken>(token)
        val location = assertIs<FileLocation.WebDav>(keePassToken.database.location)
        assertEquals("alice", location.username)
        assertNull(location.password)
        assertEquals(listOf(accountId), fixture.queuedSyncs)
    }

    @Test
    fun `direct add calls and awaits syncById`() = runTest {
        val testScope = this
        withTempDirectory("keyguard-add-keepass-test") { dir ->
            val db = createTestDatabase()
            val fixture = createAddKeePassAccountFixture(db = db, scope = testScope)

            val accountId = fixture.useCase(
                addKeePassAccountParams(
                    mode = AddKeePassAccountParams.Mode.New(allowOverwrite = false),
                    dbUri = dir.resolve("vault.kdbx").toUri().toString(),
                    password = "secret",
                    syncMode = AddKeePassAccountParams.SyncMode.Direct,
                ),
            ).bind()

            assertEquals(listOf(accountId), fixture.directSyncs)
            assertEquals(emptyList(), fixture.queuedSyncs)
            assertEquals(accountId.id, db.accountQueries.get().executeAsList().single().accountId)
        }
    }

    @Test
    fun `direct add propagates sync failure`() = runTest {
        val testScope = this
        withTempDirectory("keyguard-add-keepass-test") { dir ->
            val db = createTestDatabase()
            val fixture = createAddKeePassAccountFixture(
                db = db,
                scope = testScope,
                syncFailure = IllegalStateException("sync failed"),
            )

            val error = assertFailsWith<IllegalStateException> {
                fixture.useCase(
                    addKeePassAccountParams(
                        mode = AddKeePassAccountParams.Mode.New(allowOverwrite = false),
                        dbUri = dir.resolve("vault.kdbx").toUri().toString(),
                        password = "secret",
                        syncMode = AddKeePassAccountParams.SyncMode.Direct,
                    ),
                ).bind()
            }

            assertEquals("sync failed", error.message)
            assertEquals(1, fixture.directSyncs.size)
            assertEquals(emptyList(), fixture.queuedSyncs)
            assertEquals(1, db.accountQueries.get().executeAsList().size)
        }
    }

    @Test
    fun `premium denial does not insert account or schedule sync`() = runTest {
        val testScope = this
        withTempDirectory("keyguard-add-keepass-test") { dir ->
            val db = createTestDatabase()
            val dbPath = dir.resolve("vault.kdbx")
            val fixture = createAddKeePassAccountFixture(
                db = db,
                scope = testScope,
                purchased = false,
                accounts = listOf(
                    keePassAccount("existing-1"),
                    keePassAccount("existing-2"),
                ),
            )

            assertFailsWith<PremiumException> {
                fixture.useCase(
                    addKeePassAccountParams(
                        mode = AddKeePassAccountParams.Mode.New(allowOverwrite = false),
                        dbUri = dbPath.toUri().toString(),
                        password = "secret",
                        syncMode = AddKeePassAccountParams.SyncMode.Queued,
                    ),
                ).bind()
            }
            advanceUntilIdle()

            assertTrue(db.accountQueries.get().executeAsList().isEmpty())
            assertEquals(emptyList(), fixture.queuedSyncs)
            assertEquals(emptyList(), fixture.directSyncs)
            assertFalse(Files.exists(dbPath))
        }
    }

    private fun webDavFile(
        url: String,
        username: String? = null,
        password: String? = null,
    ) = WebDavLocation.File(
        url = url,
        credentials = WebDavCredentials.of(
            username = username,
            password = password,
        ),
    )
}
