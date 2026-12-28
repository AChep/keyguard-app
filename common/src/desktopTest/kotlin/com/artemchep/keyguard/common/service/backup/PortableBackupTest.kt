package com.artemchep.keyguard.common.service.backup

import com.artemchep.keyguard.common.exception.S3ConditionalWritesUnsupportedException
import com.artemchep.keyguard.common.service.serialization.createApplicationJson
import com.artemchep.keyguard.feature.home.settings.backups.AutomaticBackupsSetupEditor
import com.artemchep.keyguard.feature.home.settings.backups.BackupSetupStep
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.error_backup_webdav_folder_missing
import com.artemchep.keyguard.res.import_backup_error_access_denied
import com.artemchep.keyguard.test.TestCryptoGenerator
import com.artemchep.keyguard.util.webdav.WebDavException
import com.artemchep.keyguard.util.webdav.WebDavOperation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.resources.getString
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PortableBackupTest : BackupAgeTestBase() {
    private val store = ProbeFakeBackupObjectStore()
    private val factory = object : BackupObjectStoreFactory {
        override suspend fun open(store: BackupStoreConfig) = this@PortableBackupTest.store
    }
    private val crypto = object : TestCryptoGenerator() {
        override fun uuid() = "repo-a"
    }
    private val enrollment = BackupEnrollment(factory, repository, crypto)
    private val config = BackupConfig(
        enabled = true,
        store = BackupStoreConfig.WebDav("https://example.com/vault/"),
        password = password,
    )

    @Test
    fun installedSettingsRemainUnchangedAndRequireExplicitPortableSetup() {
        val json = createApplicationJson()
        val legacy = json.encodeToString(config)
        assertFalse(legacy.contains("expectedRepoId"))
        assertEquals("{}", json.encodeToString(BackupConfig()))
        val original = json.decodeFromString<BackupConfig>(legacy)
        assertTrue(original.canRun(requireEnrollment = false))
        assertFalse(original.canRun(requireEnrollment = true))
        val saved = original.copy(expectedRepoId = "repo-a")
        assertEquals(saved, json.decodeFromString<BackupConfig>(json.encodeToString(saved)))
        assertTrue(saved.canRun(requireEnrollment = true))
        assertFalse(saved.copy(enabled = false).canRun(requireEnrollment = true))
        assertTrue(saved.copy(password = null).canRun(requireEnrollment = true))
        assertFalse(saved.copy(expectedRepoId = " ").canRun(requireEnrollment = true))
        val s3 = BackupStoreConfig.S3(bucket = "bucket", accessKeyId = "key", secretAccessKey = password)
        assertTrue(saved.copy(store = s3).canRun(requireEnrollment = true))
        assertTrue(saved.copy(store = s3.copy(endpoint = "http://example.com")).canRun(requireEnrollment = true))
        assertTrue(saved.copy(store = BackupStoreConfig.WebDav("http://example.com")).canRun(requireEnrollment = true))
        assertFalse(saved.copy(store = s3.copy(endpoint = "ftp://example.com")).canRun(requireEnrollment = true))
        val embeddedUsername = BackupStoreConfig.WebDav("http://user@example.com")
        assertFalse(saved.copy(store = embeddedUsername).canRun(requireEnrollment = true))
        val local = saved.copy(store = BackupStoreConfig.Local("file:///original"))
        assertFalse(local.canRun(requireEnrollment = true))
        assertTrue(local.canRun(requireEnrollment = false))
    }

    @Test
    fun setupRequiresExplicitConfirmationEvenWithoutAPassword() = runTest {
        val saved = mutableListOf<BackupConfig>()
        val editor = AutomaticBackupsSetupEditor(
            initial = BackupConfig(enabled = true, store = BackupStoreConfig.Local("/original")),
            scope = this,
            verify = { error("No probe before confirming") },
            save = { saved += it },
            onClose = {},
            workerDispatcher = StandardTestDispatcher(testScheduler),
            enrollment = enrollment,
        )
        editor.selectStore(BackupStoreKind.Local)
        assertEquals(BackupStoreConfig.WebDav(), editor.state.value.config.store)
        editor.destinationReceiver()(config.store)
        editor.next()
        assertEquals(BackupSetupStep.Protection, editor.state.value.step)
        assertTrue(editor.state.value.canContinue)
        editor.setPassword(password.value)
        assertFalse(editor.state.value.canContinue)
        editor.setPassword("")
        repeat(3) { editor.next() }
        testScheduler.advanceUntilIdle()
        assertEquals(BackupDestinationReview(null), editor.state.value.review)
        assertTrue(saved.isEmpty())
        assertTrue(store.writtenKeys.isEmpty())
        editor.back()
        assertNull(editor.state.value.review)
        repeat(2) { editor.next() }
        testScheduler.advanceUntilIdle()
        editor.next()
        testScheduler.advanceUntilIdle()
        assertEquals(config.copy(password = null, expectedRepoId = "repo-a"), saved.single())
        assertEquals(BackupRepositoryEncryption.None, repository.readMetadata(store, null)?.encryption)
    }

    @Test
    fun closeFailureCannotMaskTheDestinationError() = runTest {
        for (failure in listOf(IllegalStateException("close"), CancellationException("close"))) {
            val failing = object : BackupObjectStore by store {
                override suspend fun close() = throw failure
            }
            val stores = object : BackupObjectStoreFactory {
                override suspend fun open(store: BackupStoreConfig) = failing
            }
            val setup = BackupEnrollment(stores, repository, crypto)
            assertFailsWith<BackupDestinationException.Missing> {
                setup.inspect(config.copy(expectedRepoId = "missing"))
            }
        }
    }

    @Test
    fun adoptionRejectsAnIncompatibleMarkerWithoutOverwritingIt() = runTest {
        val other = ProbeFakeBackupObjectStore()
        repository.getOrCreateMetadata(other, password, { now }, { "other" })
        repository.getOrCreateMetadata(store, password, { now }, { "ours" })
        val marker = BackupObjectKey(BACKUP_REPO_FILE)
        store.objects[marker] = other.objects.getValue(marker)
        val review = enrollment.inspect(config)
        assertFailsWith<BackupDestinationException.Changed> { enrollment.confirm(config, review) }
        assertTrue(store.writtenKeys.any { it.value.startsWith("health-check/") })
        assertContentEquals(other.objects[marker], store.objects[marker])
    }

    @Test
    fun legacyEncryptedMetadataIsNotAMistypedBackupPassword() = runTest {
        repository.getOrCreateMetadata(store, password, { now }, { "ours" })
        withLegacy { root, _ ->
            val marker = BackupObjectKey(BACKUP_REPO_FILE)
            val legacy = root.resolve(BACKUP_REPO_FILE).readBytes()
            store.objects[marker] = legacy
            val review = enrollment.inspect(config)
            assertFailsWith<BackupDestinationException.Changed> { enrollment.confirm(config, review) }
            assertContentEquals(legacy, store.objects[marker])
        }
    }

    @Test
    fun lostCreationRaceCannotSilentlyAdoptAnotherWritersRepository() = runTest {
        val raced = object : BackupObjectStore by store {
            override suspend fun write(
                key: BackupObjectKey,
                mode: BackupWriteMode,
                write: suspend (kotlinx.io.Sink) -> Unit,
            ): BackupObjectInfo {
                if (key.value == BACKUP_AGE_REPO_FILE) {
                    repository.getOrCreateMetadata(store, password, { now }, { "other" })
                }
                return store.write(key, mode, write)
            }
        }
        assertFailsWith<BackupDestinationException.Changed> {
            repository.getOrCreateMetadata(raced, password, { now }, { "ours" }, BackupRepositoryAccess.CreateNew)
        }
        assertEquals("other", repository.readMetadata(store, password)?.repoId)
    }

    @Test
    fun setupDistinguishesAMissingWebDavFolderFromDeniedAccess() = runTest {
        val missing = BackupObjectStoreException.PermissionDenied(
            operation = BackupObjectStoreOperation.Open,
            cause = WebDavException.NotFound(WebDavOperation.Open, null),
        )
        val denied = BackupObjectStoreException.PermissionDenied(BackupObjectStoreOperation.Open)
        for (hideDetails in listOf(false, true)) {
            assertEquals(
                getString(Res.string.error_backup_webdav_folder_missing),
                missing.backupSetupErrorMessage(hideDetails),
            )
            assertEquals(
                getString(Res.string.import_backup_error_access_denied),
                denied.backupSetupErrorMessage(hideDetails),
            )
        }
    }

    @Test
    fun setupPreservesTheReasonForAnUnsupportedStorageServer() = runTest {
        val cause = S3ConditionalWritesUnsupportedException()
        val failure = BackupObjectStoreException.VerificationFailed(
            key = BackupObjectKey("health-check/probe"),
            reason = "Verification failed",
            cause = cause,
        )
        assertEquals(cause.toStatusMessage(), failure.backupSetupErrorMessage(hideDetails = true))
        assertEquals(cause.toStatusMessage(), failure.backupSetupErrorMessage())
        val unknown = IllegalStateException("provider details")
        assertEquals(unknown.message, unknown.backupSetupErrorMessage())
        assertFalse(unknown.backupSetupErrorMessage(hideDetails = true).orEmpty().contains("provider details"))
    }

    @Test
    fun upgradeChecksIdentityBeforeStartingResumingAndRepairing() = runTest {
        withLegacy { root, legacy ->
            val original = root.resolve(BACKUP_REPO_FILE).readBytes()
            assertFailsWith<BackupDestinationException.Changed> {
                repository.upgradeEncryption(legacy, password, "other")
            }
            assertFalse(root.resolve(BACKUP_AGE_MIGRATION_FILE).exists())
            repository.interruptBeforeMarker(legacy, password)
            assertFailsWith<BackupDestinationException.Changed> {
                repository.upgradeEncryption(legacy, password, "other")
            }
            assertTrue(root.resolve(BACKUP_AGE_MIGRATION_FILE).exists())
            assertContentEquals(original, root.resolve(BACKUP_REPO_FILE).readBytes())
            repository.upgradeEncryption(legacy, password, "legacy")
            assertFalse(root.resolve(BACKUP_AGE_MIGRATION_FILE).exists())
            assertEquals(BackupRepositoryEncryption.Age, repository.readMetadata(legacy, password)?.encryption)
            assertFailsWith<BackupDestinationException.Changed> {
                repository.upgradeEncryption(legacy, password, "other")
            }
        }
    }

    @Test
    fun rejectsPartialHistoryAndPendingUpgradesWithoutProbing() = runTest {
        val review = enrollment.inspect(config)
        store.objects[BackupObjectKey("indexes/old.zip")] = byteArrayOf(1)
        assertFailsWith<BackupDestinationException.NotEmpty> { enrollment.inspect(config) }
        assertFailsWith<BackupDestinationException.NotEmpty> { enrollment.confirm(config, review) }
        store.objects[BackupObjectKey(BACKUP_AGE_MIGRATION_FILE)] = byteArrayOf(1)
        assertFailsWith<BackupEncryptionUpgradePendingException> { enrollment.inspect(config) }
        assertFailsWith<BackupEncryptionUpgradePendingException> { enrollment.confirm(config, review) }
        assertTrue(store.writtenKeys.isEmpty())
        assertTrue(store.deletedKeys.isEmpty())
    }
}
