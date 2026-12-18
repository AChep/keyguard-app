package com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass

import app.keemobile.kotpass.constants.BasicField
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.icon.EntryImage
import com.artemchep.keyguard.common.model.icon.encodeIcon
import com.artemchep.keyguard.common.service.file.FileServiceImpl
import com.artemchep.keyguard.common.service.keepass.openKeePassDatabase
import com.artemchep.keyguard.common.service.keepass.prepareKeePassDatabase
import com.artemchep.keyguard.common.service.logging.LogRepositoryBridge
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetSends
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenMeta
import com.artemchep.keyguard.core.store.bitwarden.KeePassToken
import com.artemchep.keyguard.crypto.NativeGpgCertificateMaterialReconciler
import com.artemchep.keyguard.crypto.staging.DefaultStagingSpoolFactory
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestPasswordStrength
import com.artemchep.keyguard.provider.bitwarden.upload.FailingPendingUploadCoordinator
import com.artemchep.keyguard.provider.bitwarden.usecase.accountStorageUsage
import com.artemchep.keyguard.provider.bitwarden.usecase.internal.AddKeePassAccountParams
import com.artemchep.keyguard.test.withTempDirectory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class KeePassLocalSyncTest {
    @Test
    fun `local sync initializes the profile and publishes later edits to the kdbx file`() = runTest {
        withTempDirectory("keepass-local-sync") { dir ->
            val directory = dir.toFile()
            val file = directory.resolve("vault.kdbx")
            val uri = file.toURI().toString()
            val fileService = FileServiceImpl()
            val db = createTestDatabase()
            prepareKeePassDatabase(
                fileService = fileService,
                params = AddKeePassAccountParams(
                    mode = AddKeePassAccountParams.Mode.New(allowOverwrite = false),
                    dbUri = uri,
                    dbFileName = file.name,
                    keyUri = null,
                    password = "password",
                ),
            )
            // This is the persisted state after a queued account add, including
            // accounts left without a profile by older Android versions.
            val token = insertAccount(db, accountId = "local-account", fileName = file.name, uri = uri)
            val coordinator = createOfflineCoordinator(db, fileService)

            suspend fun readEntries() = openKeePassDatabase(
                token = token,
                fileService = fileService,
                base64Service = testBase64Service,
            ).content.group.entries

            assertNull(db.profileQueries.getByAccountId(token.id).executeAsOneOrNull())
            assertNull(databaseSize(db, token.id))
            coordinator.sync(token)
            assertEquals(
                "Keyguard database",
                db.profileQueries.getByAccountId(token.id).executeAsOne().data_.name,
            )

            assertEquals(file.length(), databaseSize(db, token.id))

            val cipherId = "11111111-1111-1111-1111-111111111111"
            val cipher = testBitwardenCipher(cipherId = cipherId, accountId = token.id, name = "Created offline")
            val png = Base64.encode(requireNotNull(encodeIcon(intArrayOf(-1), 1, 1)))
            insertLocalCipher(db, cipher.copy(iconImage = EntryImage(png = png)))
            coordinator.sync(token)
            assertEquals(file.length(), databaseSize(db, token.id))
            assertEquals("Created offline", readEntries().single().fields[BasicField.Title()]?.content)

            val syncedCipher = backfillLegacyIcon(db, coordinator, token, cipherId)
            val id = requireNotNull(syncedCipher.iconImage?.reference).uuid
            assertEquals(id, readEntries().single().customIconUuid)
            insertLocalCipher(
                db,
                syncedCipher.copy(
                    name = "Edited offline",
                    revisionDate = syncedCipher.revisionDate + 1.seconds,
                ),
            )
            coordinator.sync(token)
            assertEquals("Edited offline", readEntries().single().fields[BasicField.Title()]?.content)
            assertEquals(id, readEntries().single().customIconUuid)

            val editedCipher = db.cipherQueries.getByCipherId(cipherId).executeAsOne().data_
            insertLocalCipher(
                db,
                editedCipher.copy(
                    service = editedCipher.service.copy(deleted = true),
                    revisionDate = editedCipher.revisionDate + 1.seconds,
                ),
            )
            coordinator.sync(token)
            assertTrue(readEntries().isEmpty())

            assertMissingFilePreservesLastSync(db, coordinator, token, file)
        }
    }

    private suspend fun backfillLegacyIcon(
        db: Database,
        coordinator: KeePassSyncCoordinator,
        token: KeePassToken,
        cipherId: String,
    ): BitwardenCipher {
        val synced = db.cipherQueries.getByCipherId(cipherId).executeAsOne().data_
        val id = requireNotNull(synced.iconImage?.reference).uuid
        assertEquals(synced.iconImage?.reference?.accountId, token.id)
        assertNotNull(db.entryIconQueries.getPreview(token.id, id.toString()).executeAsOne())
        // An existing, unchanged row from before the image migration.
        val legacy = synced.copy(iconImage = null, remoteEntity = synced.remoteEntity?.copy(iconImage = null))
        insertLocalCipher(db, legacy)
        coordinator.sync(token)
        val syncedCipher = db.cipherQueries.getByCipherId(cipherId).executeAsOne().data_
        assertEquals(synced.iconImage, syncedCipher.iconImage)
        assertEquals(synced.iconImage, syncedCipher.remoteEntity?.iconImage)
        return syncedCipher
    }

    private suspend fun assertMissingFilePreservesLastSync(
        db: Database,
        coordinator: KeePassSyncCoordinator,
        token: KeePassToken,
        file: File,
    ) {
        val lastSize = file.length()
        val success = db.metaQueries.getByAccountId(token.id).executeAsOne().data_
        assertEquals(BitwardenMeta.ProviderData.KeePass(databaseSizeBytes = lastSize), success.providerData)

        assertTrue(file.delete())
        assertFails { coordinator.sync(token) }
        val failure = db.metaQueries.getByAccountId(token.id).executeAsOne().data_
        assertIs<BitwardenMeta.LastSyncResult.Failure>(failure.lastSyncResult)
        assertEquals(success.lastSyncTimestamp, failure.lastSyncTimestamp)
        assertEquals(lastSize, databaseSize(db, token.id))
    }

    private suspend fun databaseSize(db: Database, accountId: String) = accountStorageUsage(
        accountId = accountId,
        type = AccountType.KEEPASS,
        db = TestVaultDatabaseManager(db),
        getCiphers = object : GetCiphers {
            override fun invoke() = flowOf(emptyList<DSecret>())
        },
        getSends = object : GetSends {
            override fun invoke(): Nothing = error("KeePass does not support Sends")
        },
        includeLargest = true,
    ).first().databaseBytes

    /** No network transport is available to this coordinator. */
    private fun createOfflineCoordinator(
        db: Database,
        fileService: FileServiceImpl,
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
        gpgCertificateMaterialReconciler = NativeGpgCertificateMaterialReconciler,
    )
}
