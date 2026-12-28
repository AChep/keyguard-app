package com.artemchep.keyguard.common.service.imports

import com.artemchep.keyguard.common.exception.GoogleDriveBackupFolderMissingException
import com.artemchep.keyguard.common.model.DFilter
import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.common.service.backup.BACKUP_METADATA_MAX_BYTES
import com.artemchep.keyguard.common.service.backup.BackupByteRange
import com.artemchep.keyguard.common.service.backup.BackupConfig
import com.artemchep.keyguard.common.service.backup.BackupDestinationException
import com.artemchep.keyguard.common.service.backup.BackupDiagnostics
import com.artemchep.keyguard.common.service.backup.BackupEnrollment
import com.artemchep.keyguard.common.service.backup.BackupObjectInfo
import com.artemchep.keyguard.common.service.backup.BackupObjectKey
import com.artemchep.keyguard.common.service.backup.BackupObjectStore
import com.artemchep.keyguard.common.service.backup.BackupObjectStoreException
import com.artemchep.keyguard.common.service.backup.BackupObjectStoreFactory
import com.artemchep.keyguard.common.service.backup.BackupRepositoryEncryption
import com.artemchep.keyguard.common.service.backup.BackupRepositoryMetadata
import com.artemchep.keyguard.common.service.backup.BackupRepositoryZipImpl
import com.artemchep.keyguard.common.service.backup.BackupRetention
import com.artemchep.keyguard.common.service.backup.BackupRunProgressContext
import com.artemchep.keyguard.common.service.backup.BackupRunner
import com.artemchep.keyguard.common.service.backup.BackupStep
import com.artemchep.keyguard.common.service.backup.BackupStoreConfig
import com.artemchep.keyguard.common.service.backup.BackupWriteMode
import com.artemchep.keyguard.common.service.backup.CountingDownloadTask
import com.artemchep.keyguard.common.service.backup.FakeDownloadAttachmentMetadata
import com.artemchep.keyguard.common.service.backup.FixedDateFormatter
import com.artemchep.keyguard.common.service.backup.ProbeFakeBackupObjectStore
import com.artemchep.keyguard.common.service.backup.testAgeSecrets
import com.artemchep.keyguard.common.service.backup.testCipher
import com.artemchep.keyguard.common.service.backup.textEntry
import com.artemchep.keyguard.common.service.backup.writeBackupArchive
import com.artemchep.keyguard.common.service.download.asSourceLoader
import com.artemchep.keyguard.common.service.export.ExportVaultData
import com.artemchep.keyguard.common.service.export.ExportVaultDataService
import com.artemchep.keyguard.common.service.export.model.JsonExportTarget
import com.artemchep.keyguard.common.service.imports.impl.keyguardbackup.BackupImportServiceImpl
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.crypto.NativeCipherEncryptor
import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.test.FakeSshKeyImportService
import com.artemchep.keyguard.util.zip.createZipService
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.io.Source
import kotlinx.io.readString
import kotlinx.serialization.json.Json

/**
 * Backups written by the real [BackupRunner] into an in-memory store, read
 * back through the import.
 */
abstract class BackupImportTestBase(
    maxMetadataBytes: Long = BACKUP_METADATA_MAX_BYTES,
) {
    protected companion object {
        val LOCATION = BackupStoreConfig.Local(path = "/tmp/keyguard-backups")
    }

    protected val repository = BackupRepositoryZipImpl(
        json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        },
        zipService = createZipService(),
        temporaryDirProvider = importTestTemporaryDirProvider(),
        ageSecretOf = testAgeSecrets(),
        maxMetadataBytes = maxMetadataBytes,
    )

    internal val store = ProbeFakeBackupObjectStore()

    protected fun storeFactory(source: BackupObjectStore) = object : BackupObjectStoreFactory {
        override suspend fun open(
            store: BackupStoreConfig,
        ): BackupObjectStore = source
    }

    protected fun serviceFor(source: BackupObjectStore) = BackupImportServiceImpl(
        storeFactory = storeFactory(source),
        backupRepository = repository,
        cryptoGenerator = NativeCryptoGenerator(),
        cipherEncryptor = NativeCipherEncryptor(
            cryptoGenerator = NativeCryptoGenerator(),
            base64Service = Base64ServiceImpl(),
        ),
        sshKeyImportService = FakeSshKeyImportService(),
    )

    protected suspend fun backup(
        password: Password?,
        includeAttachments: Boolean = true,
    ) {
        val result = runner().run(
            BackupConfig(
                enabled = true,
                store = LOCATION,
                password = password,
                includeAttachments = includeAttachments,
            ),
        )
        assertEquals(false, result.skipped)
    }

    protected fun runner(portable: Boolean = false) = BackupRunner(
        requireEnrollment = portable,
        exportVaultDataService = StaticVaultExport,
        backupRepository = repository,
        backupObjectStoreFactory = storeFactory(store),
        cryptoGenerator = NativeCryptoGenerator(),
        base64Service = Base64ServiceImpl(),
        dateFormatter = FixedDateFormatter,
        downloadSourceLoader = CountingDownloadTask().asSourceLoader(),
        downloadAttachmentMetadata = FakeDownloadAttachmentMetadata,
        diagnostics = BackupDiagnostics.NoOp,
    )
}

class BackupImportServiceTest : BackupImportTestBase() {
    private val service = serviceFor(store)

    @Test
    fun portableBackupWithoutAPasswordCanBeAdoptedAndRestored() = runTest {
        val setup = BackupEnrollment(storeFactory(store), repository, NativeCryptoGenerator())
        val config = BackupConfig(enabled = true, store = BackupStoreConfig.WebDav("http://nas/backups/"))
        val verified = setup.confirm(config, setup.inspect(config))
        val result = runner(portable = true).run(verified)
        assertEquals(BackupRepositoryEncryption.None, result.repositoryEncryption)
        val existing = setup.inspect(config)
        assertEquals(verified, setup.confirm(config, existing))
        val opened = service.open(config.store, null, requireNotNull(verified.expectedRepoId))
        val source = assertIs<ImportOpenResult.Success>(opened).source
        try {
            assertEquals(result.snapshotId, source.snapshots.single().id)
            assertIs<ImportResult.Success>(source.parse(source.snapshots.single().id, IMPORT_TEST_NOW))
        } finally {
            source.close()
        }
    }

    @Test
    fun installedBackupHonorsACopiedRepositoryIdAndStillCreatesForUnverifiedSettings() = runTest {
        val runner = runner()
        val config = BackupConfig(enabled = true, store = BackupStoreConfig.WebDav("https://example.com/"))
        val copied = config.copy(expectedRepoId = "copied")
        assertFailsWith<BackupDestinationException.Missing> { runner.run(copied) }
        assertTrue(store.writtenKeys.isEmpty())
        assertFalse(runner.run(config).skipped)
        store.writtenKeys.clear()
        assertFailsWith<BackupDestinationException.Changed> { runner.run(copied) }
        assertTrue(store.writtenKeys.isEmpty())
    }

    @Test
    fun portableBackupUpgradesOnlyTheEnrolledLegacyRepository() = runTest {
        val setup = BackupEnrollment(storeFactory(store), repository, NativeCryptoGenerator())
        val config = BackupConfig(
            enabled = true,
            store = BackupStoreConfig.WebDav("https://example.com/backups/"),
            password = Password(PASSWORD),
        )
        val legacy = BackupRepositoryMetadata(repoId = "legacy", createdAt = IMPORT_TEST_NOW)
        store.writeBackupArchive(
            createZipService(), BackupObjectKey("repo.zip"), BackupWriteMode.Create, config.password,
            listOf(textEntry("repo.json", Json.encodeToString(legacy))),
        )
        val verified = setup.confirm(config, setup.inspect(config))
        val runner = runner(portable = true)
        assertEquals(BackupRepositoryEncryption.ZipAes, runner.run(verified).repositoryEncryption)
        store.writtenKeys.clear()
        assertFailsWith<BackupDestinationException.Changed> {
            runner.upgradeEncryption(verified.copy(expectedRepoId = "other"))
        }
        assertFailsWith<BackupDestinationException.Changed> {
            runner().upgradeEncryption(verified.copy(expectedRepoId = "other"))
        }
        assertTrue(store.writtenKeys.isEmpty())
        runner.upgradeEncryption(verified)
        assertEquals(BackupRepositoryEncryption.Age, runner.run(verified).repositoryEncryption)
        assertEquals("legacy", setup.inspect(config).repoId)
        assertEquals(2, setup.inspect(config).snapshotCount)
    }

    @Test
    fun portableBackupReadsEncryptedMetadataOnceEvenWhenPruning() = runTest {
        val setup = BackupEnrollment(storeFactory(store), repository, NativeCryptoGenerator())
        val config = BackupConfig(
            enabled = true,
            password = Password(PASSWORD),
            store = BackupStoreConfig.WebDav("https://example.com/vault/"),
            retention = BackupRetention(1),
        )
        val verified = setup.confirm(config, setup.inspect(config))
        val runner = runner(portable = true)
        val first = runner.run(verified)
        store.readKeys.clear()
        val second = runner.run(verified)

        assertFalse(second.skipped)
        assertTrue(BackupObjectKey("snapshots/${first.snapshotId}.zip") in store.deletedKeys)
        assertEquals(1, store.readKeys.count { it.value == "repo.zip.age" })
    }

    @Test
    fun portableBackupCleansUpNewBlobsWithoutReopeningTheRepository() = runTest {
        val setup = BackupEnrollment(storeFactory(store), repository, NativeCryptoGenerator())
        val config = BackupConfig(
            enabled = true,
            password = Password(PASSWORD),
            store = BackupStoreConfig.WebDav("https://example.com/vault/"),
        )
        val verified = setup.confirm(config, setup.inspect(config))
        val runner = runner(portable = true)
        val progress = BackupRunProgressContext("run", "automatic", IMPORT_TEST_NOW) {
            if (it.step == BackupStep.WritingIndex) error("Interrupted before publishing")
        }
        store.readKeys.clear()
        assertFailsWith<IllegalStateException> { runner.run(verified, progress) }

        assertTrue(store.deletedKeys.any { it.value.startsWith("blobs/") })
        assertEquals(1, store.readKeys.count { it.value == "repo.zip.age" })
    }

    @Test
    fun portableBackupRestoresAnAttachmentAndRejectsReplacementBeforeMarkerRepair() = runTest {
        val setup = BackupEnrollment(storeFactory(store), repository, NativeCryptoGenerator())
        val config = BackupConfig(
            enabled = true,
            password = Password(PASSWORD),
            store = BackupStoreConfig.WebDav("https://example.com/vault/"),
        )
        val review = setup.inspect(config)
        assertTrue(store.writtenKeys.isEmpty())
        val verified = setup.confirm(config, review)
        val id = requireNotNull(verified.expectedRepoId)
        val beforeFirstSnapshot = setup.inspect(config)
        val runner = runner(portable = true)
        assertTrue(runner.run(config).skipped)
        assertEquals(false, runner.run(verified).skipped)
        store.writtenKeys.clear()
        assertFailsWith<BackupDestinationException.Changed> { setup.confirm(config, beforeFirstSnapshot) }
        assertTrue(store.writtenKeys.isEmpty())
        val existing = setup.inspect(config)
        assertEquals(1, existing.snapshotCount)
        assertEquals(id, existing.repoId)
        assertEquals(verified, setup.confirm(config, existing))
        assertEquals(
            ImportOpenResult.Failure(BackupImportError.NotFound),
            service.open(config.store, config.password, expectedRepoId = "unrelated"),
        )
        val result = service.open(config.store, config.password, expectedRepoId = id)
        val source = assertIs<ImportOpenResult.Success>(result).source
        try {
            val plan = assertIs<ImportResult.Success>(source.parse(source.snapshots.single().id, IMPORT_TEST_NOW)).plan
            val ref = plan.items.single().attachments.single().ref
            assertEquals("payload", source.extract(setOf(ref)) { _, input -> input.readString() }.getValue(ref))
        } finally {
            source.close()
        }

        store.objects.remove(BackupObjectKey("repo.zip"))
        store.writtenKeys.clear()
        store.deletedKeys.clear()
        val changed = verified.copy(expectedRepoId = "another-id")
        assertFailsWith<BackupDestinationException.Changed> { runner.run(changed) }
        assertFailsWith<BackupDestinationException.NotEmpty> { setup.confirm(config, review) }
        assertFailsWith<BackupDestinationException.Changed> { setup.inspect(changed) }
        assertTrue(store.writtenKeys.isEmpty())
        assertTrue(store.deletedKeys.isEmpty())
        store.objects.clear()
        assertFailsWith<BackupDestinationException.Missing> { runner.run(verified) }
        assertFailsWith<BackupDestinationException.Missing> { setup.confirm(config, existing) }
        assertTrue(store.writtenKeys.isEmpty())
        assertTrue(store.deletedKeys.isEmpty())
    }

    @Test
    fun `an encrypted backup imports with its attachment`() = runTest {
        backup(password = Password(PASSWORD))

        assertEquals(
            ImportOpenResult.Failure(ImportError.PasswordRequired),
            service.open(LOCATION, password = null),
        )
        assertEquals(
            ImportOpenResult.Failure(ImportError.WrongPassword),
            service.open(LOCATION, password = Password("wrong")),
        )

        val opened = service.open(LOCATION, password = Password(PASSWORD))
        val backup = assertIs<ImportOpenResult.Success>(opened).source
        val snapshot = backup.snapshots.single()
        assertEquals(1, snapshot.itemCount)
        assertEquals(1, snapshot.attachmentCount)

        val plan = assertIs<ImportResult.Success>(backup.parse(snapshot.id, IMPORT_TEST_NOW)).plan
        assertEquals("Keyguard", plan.source.displayName)
        val item = plan.items.single()
        assertEquals("Cipher", item.request.title)
        val attachment = item.attachments.single()
        assertEquals("file.txt", attachment.name)

        val files = backup.extract(setOf(attachment.ref)) { _, source ->
            source.readString()
        }
        assertEquals("payload", files.getValue(attachment.ref))
        backup.close()
    }

    @Test
    fun `an unencrypted backup opens without a password`() = runTest {
        backup(password = null, includeAttachments = false)

        val opened = service.open(LOCATION, password = null)
        val backup = assertIs<ImportOpenResult.Success>(opened).source
        val snapshot = backup.snapshots.single()
        val plan = assertIs<ImportResult.Success>(backup.parse(snapshot.id, IMPORT_TEST_NOW)).plan
        // Listed by the vault, but the snapshot stored no file for it.
        assertTrue(plan.items.single().attachments.isEmpty())
        assertEquals(1, plan.skips[ImportSkipReason.Attachment])
    }

    @Test
    fun `a corrupt snapshot reports a parse error`() = runTest {
        backup(password = null, includeAttachments = false)
        val opened = assertIs<ImportOpenResult.Success>(service.open(LOCATION, password = null))
        val backup = opened.source
        try {
            val key = store.objects.keys.single { it.value.startsWith("snapshots/") }
            store.objects[key] = store.objects.getValue(key).copyOf(12)
            assertEquals(
                ImportResult.Failure(ImportError.Parse),
                backup.parse(backup.snapshots.single().id, IMPORT_TEST_NOW),
            )
        } finally {
            backup.close()
        }
    }

    @Test
    fun `a location without a backup is not one`() = runTest {
        assertEquals(
            ImportOpenResult.Failure(BackupImportError.NotFound),
            service.open(LOCATION, password = null),
        )
        assertEquals(1, store.closeCalls)
    }

    @Test
    fun `a cancelled open closes the location`() = runTest {
        val reading = CompletableDeferred<Unit>()
        // Never answers, so the open is still reading when it is cancelled.
        val stalled = object : BackupObjectStore by store {
            override suspend fun stat(
                key: BackupObjectKey,
            ): BackupObjectInfo? {
                reading.complete(Unit)
                awaitCancellation()
            }

            override suspend fun read(
                key: BackupObjectKey,
                range: BackupByteRange?,
            ): Source {
                reading.complete(Unit)
                awaitCancellation()
            }
        }
        val service = serviceFor(stalled)

        val job = launch {
            service.open(LOCATION, password = null)
        }
        reading.await()
        job.cancelAndJoin()
        assertEquals(1, store.closeCalls)
    }

    @Test
    fun `a backup without snapshots is empty`() = runTest {
        repository.getOrCreateMetadata(
            store = store,
            password = null,
            nowProvider = { IMPORT_TEST_NOW },
            repoIdProvider = { "repo-1" },
        )

        assertEquals(
            ImportOpenResult.Failure(BackupImportError.Empty),
            service.open(LOCATION, password = null),
        )
    }

    @Test
    fun `a location that rejects the credentials denies access`() = runTest {
        val service = BackupImportServiceImpl(
            storeFactory = object : BackupObjectStoreFactory {
                override suspend fun open(
                    store: BackupStoreConfig,
                ): BackupObjectStore = throw BackupObjectStoreException.AuthenticationFailed()
            },
            backupRepository = repository,
            cryptoGenerator = NativeCryptoGenerator(),
            cipherEncryptor = NativeCipherEncryptor(
                cryptoGenerator = NativeCryptoGenerator(),
                base64Service = Base64ServiceImpl(),
            ),
            sshKeyImportService = FakeSshKeyImportService(),
        )

        assertEquals(
            ImportOpenResult.Failure(BackupImportError.AccessDenied),
            service.open(LOCATION, password = null),
        )
    }

    @Test
    fun `a missing Google Drive folder has no backup`() = runTest {
        val service = BackupImportServiceImpl(
            storeFactory = object : BackupObjectStoreFactory {
                override suspend fun open(
                    store: BackupStoreConfig,
                ): BackupObjectStore = throw GoogleDriveBackupFolderMissingException()
            },
            backupRepository = repository,
            cryptoGenerator = NativeCryptoGenerator(),
            cipherEncryptor = NativeCipherEncryptor(
                cryptoGenerator = NativeCryptoGenerator(),
                base64Service = Base64ServiceImpl(),
            ),
            sshKeyImportService = FakeSshKeyImportService(),
        )

        assertEquals(
            ImportOpenResult.Failure(BackupImportError.NotFound),
            service.open(LOCATION, password = null),
        )
    }
}

private const val PASSWORD = "backup password"

/**
 * The vault of [testCipher], as the exporter writes it: the item under its
 * remote id, listing its one remote attachment.
 */
private object StaticVaultExport : ExportVaultDataService {
    override suspend fun create(
        filter: DFilter,
    ): ExportVaultData = ExportVaultData(
        ciphers = listOf(testCipher()),
        folders = emptyList(),
        collections = emptyList(),
        organizations = emptyList(),
    )

    override fun exportJson(
        data: ExportVaultData,
        target: JsonExportTarget,
    ): String {
        assertEquals(JsonExportTarget.Keyguard, target)
        return """
            {
              "encrypted": false,
              "items": [{
                "id": "remote-cipher-1", "type": 2, "name": "Cipher", "secureNote": {"type": 0},
                "attachments": [{"id": "attachment-1", "fileName": "file.txt", "size": 7}]
              }]
            }
        """.trimIndent()
    }
}
