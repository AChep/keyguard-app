package com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass

import app.keemobile.kotpass.constants.BasicField
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.modifiers.modifyContent
import com.artemchep.keyguard.common.exception.GoogleDriveAuthorizationRequiredException
import com.artemchep.keyguard.common.exception.GoogleDriveFileTrashedException
import com.artemchep.keyguard.common.model.GoogleDriveLocation
import com.artemchep.keyguard.common.model.toFileLocation
import com.artemchep.keyguard.common.service.file.FileServiceImpl
import com.artemchep.keyguard.common.service.googledrive.GoogleDriveClientFactory
import com.artemchep.keyguard.common.service.googledrive.InMemoryGoogleDriveClient
import com.artemchep.keyguard.common.service.keepass.getKeePassDatabaseMetadata
import com.artemchep.keyguard.common.service.keepass.openKeePassDatabase
import com.artemchep.keyguard.common.service.keepass.prepareKeePassDatabase
import com.artemchep.keyguard.common.service.keepass.saveKeePassDatabase
import com.artemchep.keyguard.common.service.logging.LogRepositoryBridge
import com.artemchep.keyguard.core.store.bitwarden.BitwardenMeta
import com.artemchep.keyguard.core.store.bitwarden.FileLocation
import com.artemchep.keyguard.core.store.bitwarden.KeePassToken
import com.artemchep.keyguard.core.store.bitwarden.OAuthAccount
import com.artemchep.keyguard.core.store.bitwarden.OAuthGrant
import com.artemchep.keyguard.crypto.NativeGpgCertificateMaterialReconciler
import com.artemchep.keyguard.crypto.staging.DefaultStagingSpoolFactory
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestPasswordStrength
import com.artemchep.keyguard.provider.bitwarden.upload.FailingPendingUploadCoordinator
import com.artemchep.keyguard.provider.bitwarden.usecase.internal.AddKeePassAccountParams
import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.util.googledrive.GoogleDriveByteRange
import com.artemchep.keyguard.util.googledrive.GoogleDriveClient
import kotlinx.coroutines.test.runTest
import kotlinx.io.Source
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull

class KeePassGoogleDriveSyncTest {
    private val fileService = FileServiceImpl()
    private val drive = InMemoryGoogleDriveClient()
    private val driveFactory = GoogleDriveClientFactory { drive }

    @Test
    fun `a save of another device right after the download is not overwritten`() = runTest {
        val db = createTestDatabase()
        val token = createGoogleDriveAccount(db)
        var otherDeviceSave: KeePassDatabase? = null
        // Another device saves the database right after this
        // device has downloaded it.
        val client = object : GoogleDriveClient by drive {
            override suspend fun download(
                fileId: String,
                range: GoogleDriveByteRange?,
            ): Source {
                val source = drive.download(fileId, range)
                otherDeviceSave?.let { database ->
                    otherDeviceSave = null
                    saveKeePassDatabase(
                        fileService = fileService,
                        token = token,
                        database = database,
                        expectedMetadata = getKeePassDatabaseMetadata(
                            fileService, token, googleDriveClientFactory = driveFactory,
                        ),
                        base64Service = testBase64Service,
                        googleDriveClientFactory = driveFactory,
                    )
                }
                return source
            }
        }
        val coordinator = createCoordinator(db, GoogleDriveClientFactory { client })
        coordinator.sync(token)

        otherDeviceSave = openDatabase(token).modifyContent {
            copy(group = group.copy(entries = group.entries + buildEntry(title = "Created on another device")))
        }
        val cipher = testBitwardenCipher(
            cipherId = "11111111-1111-1111-1111-111111111111",
            accountId = token.id,
            name = "Created offline",
        )
        insertLocalCipher(db, cipher)
        coordinator.sync(token)

        assertNull(otherDeviceSave)
        val titles = openDatabase(token).content.group.entries
            .map { it.fields[BasicField.Title()]?.content }
            .toSet()
        assertEquals(setOf("Created on another device", "Created offline"), titles)
        assertIs<BitwardenMeta.LastSyncResult.Success>(
            db.metaQueries.getByAccountId(token.id).executeAsOne().data_.lastSyncResult,
        )
    }

    @Test
    fun `an expired google drive grant asks to add the database again`() = runTest {
        val db = createTestDatabase()
        val token = createGoogleDriveAccount(db)
        val coordinator = createCoordinator(
            db = db,
            googleDriveClientFactory = GoogleDriveClientFactory {
                throw GoogleDriveAuthorizationRequiredException()
            },
        )

        assertFailsWith<GoogleDriveAuthorizationRequiredException> { coordinator.sync(token) }

        val result = db.metaQueries.getByAccountId(token.id).executeAsOne().data_.lastSyncResult
        val failure = assertIs<BitwardenMeta.LastSyncResult.Failure>(result)
        assertEquals(SyncFailureCause.DRIVE_AUTHORIZATION.code, failure.causeCode)
    }

    @Test
    fun `a google drive database in the trash shows a localized reason`() = runTest {
        val db = createTestDatabase()
        val token = createGoogleDriveAccount(db)
        drive.trash(assertIs<FileLocation.GoogleDrive>(token.database.location).fileId)
        val coordinator = createCoordinator(db, driveFactory)

        assertFailsWith<GoogleDriveFileTrashedException> { coordinator.sync(token) }

        val result = db.metaQueries.getByAccountId(token.id).executeAsOne().data_.lastSyncResult
        val failure = assertIs<BitwardenMeta.LastSyncResult.Failure>(result)
        assertEquals(SyncFailureCause.DRIVE_TRASHED.code, failure.causeCode)
    }

    /** Creates a database in Google Drive, and the account that uses it. */
    private suspend fun createGoogleDriveAccount(db: Database): KeePassToken {
        val folder = drive.putFolder("Keyguard")
        val location = GoogleDriveLocation.File(
            account = OAuthAccount(
                providerAccountId = "p1",
                email = "user@example.com",
                grant = OAuthGrant.GooglePlayServices,
            ),
            fileId = drive.generateFileIds(count = 1).single(),
            fileName = "vault.kdbx",
            parentId = folder.id,
        )
        prepareKeePassDatabase(
            fileService = fileService,
            params = AddKeePassAccountParams(
                mode = AddKeePassAccountParams.Mode.New(allowOverwrite = false),
                dbUri = "Keyguard/vault.kdbx",
                dbFileName = "vault.kdbx",
                googleDrive = location,
                keyUri = null,
                password = "password",
            ),
            googleDriveClientFactory = driveFactory,
        )
        val token = KeePassToken(
            id = "drive-account",
            key = KeePassToken.Key(
                passwordBase64 = testBase64Service.encodeToString("password"),
            ),
            database = KeePassToken.Database(
                fileName = "vault.kdbx",
                location = location.toFileLocation(),
            ),
        )
        db.accountQueries.insert(accountId = token.id, data = token)
        return token
    }

    private suspend fun openDatabase(token: KeePassToken) = openKeePassDatabase(
        token = token,
        fileService = fileService,
        base64Service = testBase64Service,
        googleDriveClientFactory = driveFactory,
    )

    private fun createCoordinator(
        db: Database,
        googleDriveClientFactory: GoogleDriveClientFactory,
    ) = KeePassSyncCoordinator(
        logRepository = LogRepositoryBridge(emptyList()),
        cryptoGenerator = testCryptoGenerator,
        base32Service = testBase32Service,
        base64Service = testBase64Service,
        fileService = fileService,
        getPasswordStrength = UploadTestPasswordStrength,
        json = testJson,
        db = TestVaultDatabaseManager(db),
        pendingUploadCoordinator = FailingPendingUploadCoordinator,
        stagingSpoolFactory = DefaultStagingSpoolFactory(),
        googleDriveClientFactory = googleDriveClientFactory,
        gpgCertificateMaterialReconciler = NativeGpgCertificateMaterialReconciler,
    )
}
