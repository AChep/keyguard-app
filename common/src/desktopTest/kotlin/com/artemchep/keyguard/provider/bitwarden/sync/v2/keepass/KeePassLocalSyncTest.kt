package com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass

import app.keemobile.kotpass.constants.BasicField
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.models.TimeData
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.icon.EntryImage
import com.artemchep.keyguard.common.model.icon.encodeIcon
import com.artemchep.keyguard.common.service.credentialexchange.passkeyPkcs8
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.service.file.FileServiceImpl
import com.artemchep.keyguard.common.service.keepass.createCheapKeePassDatabase
import com.artemchep.keyguard.common.service.keepass.encodeCheapKeePassDatabase
import com.artemchep.keyguard.common.service.keepass.openKeePassDatabase
import com.artemchep.keyguard.common.service.keepass.saveKeePassDatabase
import com.artemchep.keyguard.common.service.logging.LogRepositoryBridge
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetSends
import com.artemchep.keyguard.common.util.useAndClear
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
import com.artemchep.keyguard.test.withTempDirectory
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyKeyProfile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class KeePassLocalSyncTest {
    @Test
    fun `KDBX 3 and 4 preserve file expiry when editing an item with a stale cached date`() = runTest {
        val v3 = createTestKeePassDatabase()
        for (database in listOf(v3, createCheapKeePassDatabase(v3.credentials))) {
            for (enabled in listOf(false, true)) {
                withTempDirectory("keepass-expiry") { dir ->
                    checkExpirySync(database, dir.toFile().resolve("vault.kdbx"), enabled)
                }
            }
        }
    }

    private suspend fun checkExpirySync(database: KeePassDatabase, file: File, enabled: Boolean) {
        val files = FileServiceImpl()
        val db = createTestDatabase()
        val token = insertAccount(db, uri = file.toURI().toString())
        val coordinator = createOfflineCoordinator(db, files)
        val date = Instant.parse("2020-01-01T00:00:00Z")
        val times = TimeData.create(date).copy(expires = enabled, expiryTime = date)
        val mutator = KeePassDbMutator(database)
        mutator.addEntry(buildEntry(title = "Original").copy(times = times))
        saveKeePassDatabase(files, token, mutator.database, testBase64Service)
        coordinator.sync(token)

        fun cached() = db.cipherQueries.getByAccountId(token.id).executeAsOne().data_
        val synced = cached()
        val expected = date.takeIf { enabled }
        assertEquals(expected, synced.expiredDate)
        // Older versions cached dates even when expiration was disabled.
        val legacy = synced.copy(
            expiredDate = date,
            remoteEntity = synced.remoteEntity?.copy(expiredDate = date),
        )
        insertLocalCipher(db, legacy)
        val before = file.readBytes()
        coordinator.sync(token)
        assertEquals(legacy, cached())
        assertContentEquals(before, file.readBytes())

        // An ordinary edit refreshes the cached date from the published entry.
        insertLocalCipher(db, legacy.copy(favorite = true, revisionDate = synced.revisionDate + 1.seconds))
        coordinator.sync(token)
        val entry = openKeePassDatabase(token, files, testBase64Service).content.group.entries.single()
        assertTrue("Favorite" in entry.tags)
        assertEquals(enabled, entry.times?.expires)
        assertEquals(date, entry.times?.expiryTime)
        assertEquals(expected, cached().expiredDate)
        assertEquals(expected, cached().remoteEntity?.expiredDate)
        val after = file.readBytes()
        coordinator.sync(token)
        assertContentEquals(after, file.readBytes())
    }

    @Test
    fun `an edit keeps an EdDSA passkey of another app and fixes its cached algorithm`() = runTest {
        withTempDirectory("keepass-passkey") { dir ->
            val files = FileServiceImpl()
            val db = createTestDatabase()
            val token = insertAccount(db, uri = dir.toFile().resolve("vault.kdbx").toURI().toString())
            val coordinator = createOfflineCoordinator(db, files)
            val fields = passkeyPkcs8(PasskeyKeyProfile.ED25519).useAndClear(::keePassXcPasskeyFields)
            val mutator = KeePassDbMutator(createTestKeePassDatabase())
            mutator.addEntry(buildEntry(title = "Original", username = "alice", extraFields = fields))
            saveKeePassDatabase(files, token, mutator.database, testBase64Service)
            coordinator.sync(token)

            fun cached() = db.cipherQueries.getByAccountId(token.id).executeAsOne().data_
            fun BitwardenCipher.passkey() = assertNotNull(login).fido2Credentials.single()
            val synced = cached()
            assertEquals("EdDSA", synced.passkey().keyAlgorithm)

            // Older versions cached every passkey of the file as a P-256 one.
            fun BitwardenCipher.legacy() = copy(
                login = login?.copy(
                    fido2Credentials = listOf(passkey().copy(keyAlgorithm = "ECDSA", keyCurve = "P-256")),
                ),
            )
            val legacy = synced.legacy().copy(remoteEntity = synced.remoteEntity?.legacy())
            insertLocalCipher(db, legacy.copy(name = "Edited", revisionDate = synced.revisionDate + 1.seconds))
            coordinator.sync(token)

            val entry = openKeePassDatabase(token, files, testBase64Service).content.group.entries.single()
            assertEquals("Edited", entry.fields[BasicField.Title()]?.content)
            fields.forEach { (key, value) -> assertEquals(value.content, entry.fields[key]?.content, key) }
            assertEquals(synced.passkey(), cached().passkey())
        }
    }

    @Test
    fun `local sync initializes the profile and publishes later edits to the kdbx file`() = runTest {
        withTempDirectory("keepass-local-sync") { dir ->
            val directory = dir.toFile()
            val file = directory.resolve("vault.kdbx")
            val uri = file.toURI().toString()
            val fileService = FileServiceImpl()
            val db = createTestDatabase()
            file.writeBytes(encodeCheapKeePassDatabase("password"))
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
}

/** No network transport is available to this coordinator. */
internal fun createOfflineCoordinator(
    db: Database,
    fileService: FileService,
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
