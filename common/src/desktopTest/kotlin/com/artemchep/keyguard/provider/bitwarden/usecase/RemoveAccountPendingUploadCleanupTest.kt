package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessions
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlin.time.Clock
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentReconciler
import com.artemchep.keyguard.common.service.backup.BackupConfigRepositoryImpl
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.editor.DraftTarget
import com.artemchep.keyguard.common.service.editor.EditorDraftStore
import com.artemchep.keyguard.common.service.keyvalue.impl.JsonKeyValueStore
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestMarkBackupAsDirty
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestUnusedFileService
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestVaultDatabaseManager
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestWatchdog
import com.artemchep.keyguard.provider.bitwarden.sync.v2.createUploadTestDatabase
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.insertAccount
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.insertLocalCipher
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.testBitwardenCipher
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadGarbageCollector
import com.artemchep.keyguard.provider.nativeaccount.NativeAccountCleanup
import com.artemchep.keyguard.provider.nativeaccount.testNativeBlobStore
import com.artemchep.keyguard.provider.nativeaccount.keys.NoNativeHardwareKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@Suppress("FunctionNaming")
class RemoveAccountPendingUploadCleanupTest {
    private suspend fun Database.seedDraft(accountId: String) {
        val cipher = testBitwardenCipher("item-$accountId", accountId = accountId)
        insertLocalCipher(this, cipher)
        val target = DraftTarget(accountId, "note", cipherId = cipher.cipherId)
        val store = EditorDraftStore(UploadTestVaultDatabaseManager(this))
        assertNotNull(store.open(target, null)).checkpoint("unsaved")
        assertEquals("unsaved", draftPayload(accountId))
    }

    private fun Database.draftPayload(accountId: String) = editorDraftQueries
        .findDraft(accountId, "note", "item-$accountId", null, "", "other-session")
        .executeAsOneOrNull()?.payload

    @Test
    fun `single account removal purges only after its row is deleted`() = runTest {
        val database = createUploadTestDatabase()
        val manager = UploadTestVaultDatabaseManager(database)
        insertAccount(database, accountId = "account-1")
        insertAccount(database, accountId = "account-2")
        database.seedDraft("account-1")
        database.seedDraft("account-2")
        val garbageCollector = RecordingPendingUploadGarbageCollector(database)
        val offlineAttachments = RecordingOfflineAttachmentReconciler()
        val removeAccount = RemoveAccountByIdImpl(
            db = manager,
            fileService = UploadTestUnusedFileService,
            backups = BackupConfigRepositoryImpl(JsonKeyValueStore(), Json),
            watchdog = UploadTestWatchdog,
            markBackupAsDirty = UploadTestMarkBackupAsDirty,
            pendingUploadGarbageCollector = garbageCollector,
            offlineAttachmentReconciler = offlineAttachments,
            nativeAccountCleanup = noNativeAccountCleanup(manager),
            nativeSessions = NativeSessions(manager, testNativeCrypto, Clock.System),
        )

        removeAccount(setOf(AccountId("account-1"))).bind()

        assertNull(database.findAccount("account-1"))
        assertNotNull(database.findAccount("account-2"))
        assertNull(database.draftPayload("account-1"))
        assertEquals("unsaved", database.draftPayload("account-2"))
        assertEquals(listOf("account-1"), garbageCollector.purgeAccountIds)
        assertEquals(listOf(false), garbageCollector.accountExistedAtPurge)
        assertEquals(listOf("account-1"), offlineAttachments.purgeAccountIds)
    }

    @Test
    fun `bulk account removal purges every captured account after rows are deleted`() = runTest {
        val database = createUploadTestDatabase()
        val manager = UploadTestVaultDatabaseManager(database)
        insertAccount(database, accountId = "account-1")
        insertAccount(database, accountId = "account-2")
        database.seedDraft("account-1")
        database.seedDraft("account-2")
        val garbageCollector = RecordingPendingUploadGarbageCollector(database)
        val offlineAttachments = RecordingOfflineAttachmentReconciler()
        val removeAccounts = RemoveAccountsImpl(
            db = manager,
            fileService = UploadTestUnusedFileService,
            backups = BackupConfigRepositoryImpl(JsonKeyValueStore(), Json),
            markBackupAsDirty = UploadTestMarkBackupAsDirty,
            pendingUploadGarbageCollector = garbageCollector,
            offlineAttachmentReconciler = offlineAttachments,
            nativeAccountCleanup = noNativeAccountCleanup(manager),
            nativeSessions = NativeSessions(manager, testNativeCrypto, Clock.System),
        )

        removeAccounts().bind()

        assertEquals(emptyList(), database.accountQueries.get().executeAsList())
        assertNull(database.draftPayload("account-1"))
        assertNull(database.draftPayload("account-2"))
        assertEquals(
            setOf("account-1", "account-2"),
            garbageCollector.purgeAccountIds.toSet(),
        )
        assertEquals(listOf(false, false), garbageCollector.accountExistedAtPurge)
        assertEquals(
            setOf("account-1", "account-2"),
            offlineAttachments.purgeAccountIds.toSet(),
        )
    }

    @Test
    fun `single account removal finishes purge after caller cancellation`() = runTest {
        val database = createUploadTestDatabase()
        val manager = UploadTestVaultDatabaseManager(database)
        insertAccount(database, accountId = "account-1")
        val garbageCollector = SuspendingPendingUploadGarbageCollector()
        val offlineAttachments = RecordingOfflineAttachmentReconciler()
        val removeAccount = RemoveAccountByIdImpl(
            db = manager,
            fileService = UploadTestUnusedFileService,
            backups = BackupConfigRepositoryImpl(JsonKeyValueStore(), Json),
            watchdog = UploadTestWatchdog,
            markBackupAsDirty = UploadTestMarkBackupAsDirty,
            pendingUploadGarbageCollector = garbageCollector,
            offlineAttachmentReconciler = offlineAttachments,
            nativeAccountCleanup = noNativeAccountCleanup(manager),
            nativeSessions = NativeSessions(manager, testNativeCrypto, Clock.System),
        )
        val removalJob = launch {
            removeAccount(setOf(AccountId("account-1"))).bind()
        }
        garbageCollector.firstPurgeStarted.await()

        assertNull(database.findAccount("account-1"))
        removalJob.cancel()
        garbageCollector.allowFirstPurgeToFinish.complete(Unit)
        removalJob.join()

        assertEquals(
            listOf("account-1"),
            garbageCollector.completedPurgeAccountIds,
        )
    }

    @Test
    fun `bulk account removal finishes every purge after caller cancellation`() = runTest {
        val database = createUploadTestDatabase()
        val manager = UploadTestVaultDatabaseManager(database)
        insertAccount(database, accountId = "account-1")
        insertAccount(database, accountId = "account-2")
        val garbageCollector = SuspendingPendingUploadGarbageCollector()
        val offlineAttachments = RecordingOfflineAttachmentReconciler()
        val removeAccounts = RemoveAccountsImpl(
            db = manager,
            fileService = UploadTestUnusedFileService,
            backups = BackupConfigRepositoryImpl(JsonKeyValueStore(), Json),
            markBackupAsDirty = UploadTestMarkBackupAsDirty,
            pendingUploadGarbageCollector = garbageCollector,
            offlineAttachmentReconciler = offlineAttachments,
            nativeAccountCleanup = noNativeAccountCleanup(manager),
            nativeSessions = NativeSessions(manager, testNativeCrypto, Clock.System),
        )
        val removalJob = launch {
            removeAccounts().bind()
        }
        garbageCollector.firstPurgeStarted.await()

        assertEquals(emptyList(), database.accountQueries.get().executeAsList())
        removalJob.cancel()
        garbageCollector.allowFirstPurgeToFinish.complete(Unit)
        removalJob.join()

        assertEquals(
            setOf("account-1", "account-2"),
            garbageCollector.completedPurgeAccountIds.toSet(),
        )
    }

    @Test
    fun `failed account deletion does not purge staged uploads`() = runTest {
        val database = createUploadTestDatabase()
        val manager = UploadTestVaultDatabaseManager(database)
        insertAccount(database, accountId = "account-1")
        val failingDatabaseManager = object : VaultDatabaseManager by manager {
            override fun <T> mutate(
                tag: String,
                block: suspend (Database) -> T,
            ): IO<T> = {
                error("delete failed")
            }
        }
        val garbageCollector = RecordingPendingUploadGarbageCollector(database)
        val offlineAttachments = RecordingOfflineAttachmentReconciler()
        val removeAccount = RemoveAccountByIdImpl(
            db = failingDatabaseManager,
            fileService = UploadTestUnusedFileService,
            backups = BackupConfigRepositoryImpl(JsonKeyValueStore(), Json),
            watchdog = UploadTestWatchdog,
            markBackupAsDirty = UploadTestMarkBackupAsDirty,
            pendingUploadGarbageCollector = garbageCollector,
            offlineAttachmentReconciler = offlineAttachments,
            nativeAccountCleanup = noNativeAccountCleanup(failingDatabaseManager),
            nativeSessions = NativeSessions(failingDatabaseManager, testNativeCrypto, Clock.System),
        )

        assertFailsWith<IllegalStateException> {
            removeAccount(setOf(AccountId("account-1"))).bind()
        }

        assertNotNull(database.findAccount("account-1"))
        assertEquals(emptyList(), garbageCollector.purgeAccountIds)
        assertEquals(emptyList(), offlineAttachments.purgeAccountIds)
    }
}

/** No native account is removed by these tests: the cleanup finds an empty list. */
private fun noNativeAccountCleanup(db: VaultDatabaseManager) = NativeAccountCleanup(
    db = db,
    fileService = UploadTestUnusedFileService,
    hardwareKey = NoNativeHardwareKey(),
    blobs = testNativeBlobStore(db),
)

private class RecordingOfflineAttachmentReconciler : OfflineAttachmentReconciler {
    val purgeAccountIds = mutableListOf<String>()

    override fun launch(
        scope: CoroutineScope,
    ): Job = error("Not used by this test")

    override fun reconcile(
        accountId: String?,
        resetAttempts: Boolean,
    ): IO<Unit> = error("Not used by this test")

    override fun purge(
        accountId: String,
    ): IO<Unit> = {
        purgeAccountIds += accountId
    }
}

private class SuspendingPendingUploadGarbageCollector : PendingUploadGarbageCollector {
    val firstPurgeStarted = CompletableDeferred<Unit>()
    val allowFirstPurgeToFinish = CompletableDeferred<Unit>()
    val completedPurgeAccountIds = mutableListOf<String>()
    private var firstPurge = true

    override fun invoke(
        accountId: String,
    ): IO<Unit> = error("Not used by this test")

    override fun purge(
        accountId: String,
    ): IO<Unit> = {
        if (firstPurge) {
            firstPurge = false
            firstPurgeStarted.complete(Unit)
            allowFirstPurgeToFinish.await()
        }
        completedPurgeAccountIds += accountId
    }
}

private class RecordingPendingUploadGarbageCollector(
    private val database: Database,
) : PendingUploadGarbageCollector {
    val purgeAccountIds = mutableListOf<String>()
    val accountExistedAtPurge = mutableListOf<Boolean>()

    override fun invoke(
        accountId: String,
    ): IO<Unit> = error("Not used by this test")

    override fun purge(
        accountId: String,
    ): IO<Unit> = {
        purgeAccountIds += accountId
        accountExistedAtPurge += database.findAccount(accountId) != null
    }
}

private fun Database.findAccount(
    accountId: String,
) = accountQueries
    .getByAccountId(accountId)
    .executeAsOneOrNull()
