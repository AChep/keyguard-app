package com.artemchep.keyguard.provider.bitwarden.usecase.internal

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.decode
import app.keemobile.kotpass.database.encode
import app.keemobile.kotpass.database.modifiers.modifyCredentials
import com.artemchep.keyguard.common.exception.AccountAlreadyExistsException
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.AccountTask
import com.artemchep.keyguard.common.model.GoogleDriveLocation
import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.common.model.toFileLocation
import com.artemchep.keyguard.common.service.file.FileServiceImpl
import com.artemchep.keyguard.common.service.googledrive.GoogleDriveClientFactory
import com.artemchep.keyguard.common.service.googledrive.InMemoryGoogleDriveClient
import com.artemchep.keyguard.common.service.keepass.encodeCheapKeePassDatabase
import com.artemchep.keyguard.common.service.keepass.keePassCipherProviders
import com.artemchep.keyguard.common.service.keepass.prepareKeePassDatabase
import com.artemchep.keyguard.common.service.logging.LogRepositoryBridge
import com.artemchep.keyguard.common.usecase.WatchdogImpl
import com.artemchep.keyguard.core.store.bitwarden.BitwardenProfile
import com.artemchep.keyguard.core.store.bitwarden.FileLocation
import com.artemchep.keyguard.core.store.bitwarden.KeePassToken
import com.artemchep.keyguard.core.store.bitwarden.OAuthAccount
import com.artemchep.keyguard.core.store.bitwarden.OAuthGrant
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.createTestDatabase
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.testBase64Service
import com.artemchep.keyguard.test.withTempDirectory
import java.nio.file.Files
import kotlin.io.path.writeBytes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.insertAccount
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.insertLocalCipher
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.testBitwardenCipher
import kotlin.test.assertTrue
import kotlin.test.assertNotNull
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

/**
 * Adding a Google Drive database that an account already uses
 * reconnects that account, so the user can renew an expired grant.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AddKeePassAccountReconnectTest {
    private val fileService = FileServiceImpl()

    @Test
    fun `adding a google drive database again reconnects its account`() = runTest {
        val drive = InMemoryGoogleDriveClient()
        val factory = GoogleDriveClientFactory { drive }
        val db = createTestDatabase()
        val folder = drive.putFolder("Keyguard")
        val fileId = drive.putDatabase(folder.id)
        val location = googleDriveFile(fileId = fileId, parentId = folder.id, refreshToken = "expired")
        val accountId = createAddKeePassAccountFixture(
            db = db,
            scope = this,
            googleDriveClientFactory = factory,
        ).useCase(
            addKeePassAccountParams(
                mode = AddKeePassAccountParams.Mode.Open,
                dbUri = "Keyguard/vault.kdbx",
                password = "secret",
                googleDrive = location,
            ),
        ).bind()
        markSynced(db, accountId, rootGroupId = rootGroupId(location, factory))

        // Older builds allowed a local copy of this database to coexist with Drive.
        val saved = keePassToken(db, accountId)
        val local = saved.copy(
            id = "legacy-local",
            database = saved.database.copy(
                location = FileLocation.Local(uri = "file:///copy.kdbx", displayName = "copy.kdbx"),
            ),
        )
        db.accountQueries.insert(accountId = local.id, data = local)

        // A free user with two accounts can not add another
        // one, but can reconnect an account they have.
        val fixture = createAddKeePassAccountFixture(
            db = db,
            scope = this,
            purchased = false,
            accounts = listOf(keePassAccount("existing-1"), keePassAccount("existing-2")),
            googleDriveClientFactory = factory,
        )
        val newLocation = googleDriveFile(fileId = fileId, parentId = folder.id, refreshToken = "renewed")
        val reconnectedId = fixture.useCase(
            addKeePassAccountParams(
                mode = AddKeePassAccountParams.Mode.Open,
                dbUri = "Keyguard/vault.kdbx",
                password = "secret",
                googleDrive = newLocation,
            ),
        ).bind()
        advanceUntilIdle()

        assertEquals(accountId, reconnectedId)
        val storedIds = db.accountQueries.get().executeAsList().map { it.accountId }.toSet()
        assertEquals(setOf(local.id, accountId.id), storedIds)
        assertEquals(
            newLocation.toFileLocation(displayName = "vault.kdbx"),
            keePassToken(db, accountId).database.location,
        )
        assertEquals(listOf(accountId), fixture.queuedSyncs)
    }

    @Test
    fun `adding a google drive database again before its first sync reconnects its account`() = runTest {
        val drive = InMemoryGoogleDriveClient()
        val db = createTestDatabase()
        val watchdog = WatchdogImpl(LogRepositoryBridge(emptyList()))
        val fixture = createAddKeePassAccountFixture(
            db = db,
            scope = this,
            watchdog = watchdog,
            googleDriveClientFactory = GoogleDriveClientFactory { drive },
        )
        val folder = drive.putFolder("Keyguard")
        val fileId = drive.putDatabase(folder.id)

        suspend fun add(
            mode: AddKeePassAccountParams.Mode,
            refreshToken: String,
        ) = fixture.useCase(
            addKeePassAccountParams(
                mode = mode,
                dbUri = "Keyguard/vault.kdbx",
                password = "secret",
                googleDrive = googleDriveFile(fileId = fileId, parentId = folder.id, refreshToken = refreshToken),
            ),
        ).bind()

        val accountId = add(AddKeePassAccountParams.Mode.Open, refreshToken = "expired")
        val original = keePassToken(db, accountId)
        watchdog.track(accountId, AccountTask.SYNC) {
            assertFailsWith<AccountAlreadyExistsException> {
                add(AddKeePassAccountParams.Mode.Open, refreshToken = "during-sync")
            }
        }.bind()
        assertFailsWith<AccountAlreadyExistsException> {
            add(AddKeePassAccountParams.Mode.New(allowOverwrite = true), refreshToken = "overwrite")
        }
        assertEquals(original, keePassToken(db, accountId))
        // Older builds did not pin the root until the first successful sync.
        val legacy = original.copy(database = original.database.copy(rootGroupId = null))
        db.accountQueries.insert(accountId = legacy.id, data = legacy)
        val reconnectedId = add(AddKeePassAccountParams.Mode.Open, refreshToken = "renewed")
        assertEquals(original.database.rootGroupId, keePassToken(db, accountId).database.rootGroupId)
        advanceUntilIdle()

        assertEquals(accountId, reconnectedId)
        assertEquals(accountId.id, db.accountQueries.get().executeAsList().single().accountId)
        val location = assertIs<FileLocation.GoogleDrive>(keePassToken(db, accountId).database.location)
        val grant = assertIs<OAuthGrant.RefreshToken>(location.account.grant)
        assertEquals("renewed", grant.refreshToken.value)
    }

    @Test
    fun `reconnecting a google drive database stores the new credentials`() = runTest {
        val testScope = this
        withTempDirectory("keyguard-add-keepass-test") { dir ->
            val drive = InMemoryGoogleDriveClient()
            val factory = GoogleDriveClientFactory { drive }
            val db = createTestDatabase()
            val fixture = createAddKeePassAccountFixture(db = db, scope = testScope, googleDriveClientFactory = factory)
            val folder = drive.putFolder("Keyguard")
            val fileId = drive.putDatabase(folder.id)
            val location = googleDriveFile(fileId = fileId, parentId = folder.id, refreshToken = "expired")
            val accountId = fixture.useCase(
                addKeePassAccountParams(
                    mode = AddKeePassAccountParams.Mode.Open,
                    dbUri = "Keyguard/vault.kdbx",
                    password = "secret",
                    googleDrive = location,
                ),
            ).bind()
            markSynced(db, accountId, rootGroupId = rootGroupId(location, factory))

            // Another device changes the password and adds a
            // key file while the grant of this one is expired.
            val keyData = "key-file-data".encodeToByteArray()
            val keyUri = dir.resolve("vault.key").apply { writeBytes(keyData) }.toUri().toString()
            val content = KeePassDatabase
                .decode(
                    data = assertNotNull(drive.content(fileId)),
                    credentials = Credentials.from(EncryptedValue.fromString("secret")),
                    cipherProviders = keePassCipherProviders,
                )
                .modifyCredentials { Credentials.from(EncryptedValue.fromString("changed"), keyData) }
                .encode(cipherProviders = keePassCipherProviders)
            drive.updateFileContent(fileId, contentLength = content.size.toLong()) { it.write(content) }

            val reconnectedId = fixture.useCase(
                addKeePassAccountParams(
                    mode = AddKeePassAccountParams.Mode.Open,
                    dbUri = "Keyguard/vault.kdbx",
                    keyUri = keyUri,
                    password = "changed",
                    googleDrive = googleDriveFile(fileId = fileId, parentId = folder.id, refreshToken = "renewed"),
                ),
            ).bind()
            advanceUntilIdle()

            assertEquals(accountId, reconnectedId)
            val key = keePassToken(db, accountId).key
            assertEquals("changed", testBase64Service.decodeToString(key.passwordBase64))
            assertContentEquals(keyData, testBase64Service.decode(assertNotNull(key.keyBase64)))
        }
    }

    @Test
    fun `adding a copy of a google drive database from another file fails`() = runTest {
        val drive = InMemoryGoogleDriveClient()
        val factory = GoogleDriveClientFactory { drive }
        val db = createTestDatabase()
        val fixture = createAddKeePassAccountFixture(db = db, scope = this, googleDriveClientFactory = factory)
        val folder = drive.putFolder("Keyguard")
        val location = googleDriveFile(fileId = drive.putDatabase(folder.id), parentId = folder.id)
        val accountId = fixture.useCase(
            addKeePassAccountParams(
                mode = AddKeePassAccountParams.Mode.Open,
                dbUri = "Keyguard/vault.kdbx",
                password = "secret",
                googleDrive = location,
            ),
        ).bind()
        // First sync has not created a profile yet. The pinned root still belongs to this account.
        val copy = drive.putFile(
            name = "vault.kdbx",
            parentId = folder.id,
            content = assertNotNull(drive.content(location.fileId)),
        )

        assertFailsWith<AccountAlreadyExistsException> {
            fixture.useCase(
                addKeePassAccountParams(
                    mode = AddKeePassAccountParams.Mode.Open,
                    dbUri = "Keyguard/vault.kdbx",
                    password = "secret",
                    googleDrive = googleDriveFile(fileId = copy.id, parentId = folder.id, refreshToken = "other"),
                ),
            ).bind()
        }
        advanceUntilIdle()

        assertEquals(accountId.id, db.accountQueries.get().executeAsList().single().accountId)
        assertEquals(
            location.toFileLocation(displayName = "vault.kdbx"),
            keePassToken(db, accountId).database.location,
        )
        assertEquals(listOf(accountId), fixture.queuedSyncs)
    }

    @Test
    fun `adding a google drive copy of a local database fails`() = runTest {
        val testScope = this
        withTempDirectory("keyguard-add-keepass-test") { dir ->
            val drive = InMemoryGoogleDriveClient()
            val db = createTestDatabase()
            val fixture = createAddKeePassAccountFixture(
                db = db,
                scope = testScope,
                googleDriveClientFactory = GoogleDriveClientFactory { drive },
            )
            val dbPath = dir.resolve("vault.kdbx")
            dbPath.writeBytes(encodeCheapKeePassDatabase("secret"))
            val localParams = addKeePassAccountParams(
                mode = AddKeePassAccountParams.Mode.Open,
                dbUri = dbPath.toUri().toString(),
                password = "secret",
            )
            val accountId = fixture.useCase(localParams).bind()
            val rootGroupId = prepareKeePassDatabase(fileService = fileService, params = localParams).rootGroupId
            markSynced(db, accountId, rootGroupId = rootGroupId)
            val folder = drive.putFolder("Keyguard")
            val copy = drive.putFile(name = "vault.kdbx", parentId = folder.id, content = Files.readAllBytes(dbPath))

            assertFailsWith<AccountAlreadyExistsException> {
                fixture.useCase(
                    addKeePassAccountParams(
                        mode = AddKeePassAccountParams.Mode.Open,
                        dbUri = "Keyguard/vault.kdbx",
                        password = "secret",
                        googleDrive = googleDriveFile(fileId = copy.id, parentId = folder.id),
                    ),
                ).bind()
            }
            advanceUntilIdle()

            assertEquals(accountId.id, db.accountQueries.get().executeAsList().single().accountId)
            assertIs<FileLocation.Local>(keePassToken(db, accountId).database.location)
            assertEquals(listOf(accountId), fixture.queuedSyncs)
        }
    }

    /** Stores a database in the folder and returns its file ID. */
    private fun InMemoryGoogleDriveClient.putDatabase(folderId: String): String = putFile(
        name = "vault.kdbx",
        parentId = folderId,
        content = encodeCheapKeePassDatabase("secret"),
    ).id

    private fun googleDriveFile(
        fileId: String,
        parentId: String,
        refreshToken: String = "refresh-token",
    ) = GoogleDriveLocation.File(
        account = OAuthAccount(
            providerAccountId = "p1",
            email = "user@example.com",
            grant = OAuthGrant.RefreshToken(
                clientId = "client-id",
                refreshToken = Password(refreshToken),
            ),
        ),
        fileId = fileId,
        fileName = "vault.kdbx",
        parentId = parentId,
        pathHint = "Keyguard/vault.kdbx",
    )

    private suspend fun rootGroupId(
        location: GoogleDriveLocation.File,
        googleDriveClientFactory: GoogleDriveClientFactory,
    ): String = prepareKeePassDatabase(
        fileService = fileService,
        params = addKeePassAccountParams(
            mode = AddKeePassAccountParams.Mode.Open,
            dbUri = "Keyguard/vault.kdbx",
            password = "secret",
            googleDrive = location,
        ),
        googleDriveClientFactory = googleDriveClientFactory,
    ).rootGroupId

    /** The first sync uses the root group UUID as the profile ID. */
    private fun markSynced(
        db: Database,
        accountId: AccountId,
        rootGroupId: String,
    ) {
        db.profileQueries.insert(
            profileId = rootGroupId,
            accountId = accountId.id,
            data = BitwardenProfile(
                accountId = accountId.id,
                profileId = rootGroupId,
                name = "",
                keyBase64 = "",
                privateKeyBase64 = "",
                email = "",
                masterPasswordHint = null,
            ),
        )
    }

    private fun keePassToken(
        db: Database,
        accountId: AccountId,
    ): KeePassToken = assertIs<KeePassToken>(
        db.accountQueries
            .getByAccountId(accountId.id)
            .executeAsOne()
            .data_,
    )
}

class AddKeePassAccountRecoveryTest {
    @Test
    fun `a failed initial sync does not abandon a managed companion database`() = runTest {
        val testScope = this
        withTempDirectory("keyguard-managed") { dir ->
            val db = createTestDatabase()
            val fixture = createAddKeePassAccountFixture(db, testScope, syncFailure = IllegalStateException("offline"))
            val path = dir.resolve("vault.kdbx")
            path.writeBytes(encodeCheapKeePassDatabase("secret"))
            val params = addKeePassAccountParams(
                mode = AddKeePassAccountParams.Mode.Open,
                dbUri = path.toUri().toString(),
                password = "secret",
                managedByApp = true,
                syncMode = AddKeePassAccountParams.SyncMode.Direct,
            )
            val id = fixture.useCase(params).bind()
            assertEquals(id.id, db.accountQueries.get().executeAsOne().accountId)
            assertTrue(Files.exists(path))
            assertEquals(listOf(id), fixture.directSyncs)
        }
    }

    @Test
    fun `an unpinned account already using the file retains its pending edits`() = runTest {
        val testScope = this
        withTempDirectory("keyguard-legacy") { dir ->
            val db = createTestDatabase()
            val fixture = createAddKeePassAccountFixture(db, testScope)
            val path = dir.resolve("vault.kdbx")
            path.writeBytes(encodeCheapKeePassDatabase("password"))
            val params = addKeePassAccountParams(
                mode = AddKeePassAccountParams.Mode.Open,
                dbUri = path.toUri().toString(),
                password = "password",
            )
            val legacy = insertAccount(db, uri = params.dbUri)
            val edit = testBitwardenCipher("pending")
            insertLocalCipher(db, edit)
            assertFailsWith<AccountAlreadyExistsException> {
                fixture.useCase(params).bind()
            }
            assertEquals(legacy, db.accountQueries.get().executeAsOne().data_)
            assertEquals(edit, db.cipherQueries.getByAccountId(legacy.id).executeAsOne().data_)
        }
    }
}
