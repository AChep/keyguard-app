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
import com.artemchep.keyguard.common.model.GoogleDriveLocation
import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.common.model.toFileLocation
import com.artemchep.keyguard.common.service.file.FileServiceImpl
import com.artemchep.keyguard.common.service.googledrive.GoogleDriveClientFactory
import com.artemchep.keyguard.common.service.googledrive.InMemoryGoogleDriveClient
import com.artemchep.keyguard.common.service.keepass.keePassCipherProviders
import com.artemchep.keyguard.common.service.keepass.prepareKeePassDatabase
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
        val fileId = drive.generateFileIds(count = 1).single()
        val location = googleDriveFile(fileId = fileId, parentId = folder.id, refreshToken = "expired")
        val accountId = createAddKeePassAccountFixture(
            db = db,
            scope = this,
            googleDriveClientFactory = factory,
        ).useCase(
            addKeePassAccountParams(
                mode = AddKeePassAccountParams.Mode.New(allowOverwrite = false),
                dbUri = "Keyguard/vault.kdbx",
                password = "secret",
                googleDrive = location,
            ),
        ).bind()
        markSynced(db, accountId, rootGroupId = rootGroupId(location, factory))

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
        assertEquals(accountId.id, db.accountQueries.get().executeAsList().single().accountId)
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
        val fixture = createAddKeePassAccountFixture(
            db = db,
            scope = this,
            googleDriveClientFactory = GoogleDriveClientFactory { drive },
        )
        val folder = drive.putFolder("Keyguard")
        val fileId = drive.generateFileIds(count = 1).single()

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

        val accountId = add(AddKeePassAccountParams.Mode.New(allowOverwrite = false), refreshToken = "expired")
        val reconnectedId = add(AddKeePassAccountParams.Mode.Open, refreshToken = "renewed")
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
            val fileId = drive.generateFileIds(count = 1).single()
            val location = googleDriveFile(fileId = fileId, parentId = folder.id, refreshToken = "expired")
            val accountId = fixture.useCase(
                addKeePassAccountParams(
                    mode = AddKeePassAccountParams.Mode.New(allowOverwrite = false),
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
        val location = googleDriveFile(fileId = drive.generateFileIds(count = 1).single(), parentId = folder.id)
        val accountId = fixture.useCase(
            addKeePassAccountParams(
                mode = AddKeePassAccountParams.Mode.New(allowOverwrite = false),
                dbUri = "Keyguard/vault.kdbx",
                password = "secret",
                googleDrive = location,
            ),
        ).bind()
        markSynced(db, accountId, rootGroupId = rootGroupId(location, factory))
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
            val localParams = addKeePassAccountParams(
                mode = AddKeePassAccountParams.Mode.New(allowOverwrite = false),
                dbUri = dbPath.toUri().toString(),
                password = "secret",
            )
            val accountId = fixture.useCase(localParams).bind()
            val rootGroupId = prepareKeePassDatabase(
                fileService = fileService,
                params = localParams.copy(mode = AddKeePassAccountParams.Mode.Open),
            ).rootGroupId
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
