package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioUnit
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentReconciler
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.write.WritePlace
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestMarkBackupAsDirty
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestWatchdog
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadGarbageCollector
import com.artemchep.keyguard.provider.bitwarden.usecase.RemoveAccountByIdImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.RemoveAccountsImpl
import com.artemchep.keyguard.provider.keyguard.session.SerializedTestDatabaseManager
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeHardwareKey
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeHardwareSecret
import com.artemchep.keyguard.provider.nativeaccount.pairing.NativePairingGuard
import com.artemchep.keyguard.provider.nativeaccount.store.NativeCleanupKind
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.io.Sink
import kotlinx.io.Source
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock

/** Removing a native account: its rows, and what it left outside the database. */
class NativeAccountRemovalTest {
    private val account = newTestNativeAccount()
    private val database = account.database
    private val manager = SerializedTestDatabaseManager(database)
    private val sessions = NativeSessions(manager, testNativeCrypto, Clock.System)
    private val files = RecordingFileService()
    private val hardware = RecordingHardwareKey()
    private val blobRoot = kotlin.io.path.createTempDirectory("native-blobs")
    private val cleanup = NativeAccountCleanup(manager, files, hardware, testNativeBlobStore(manager, blobRoot))

    @Test
    fun `removing the account removes every row of every table, and deletes its platform keys`() = runTest {
        val item = newItemId()
        val folder = newItemId()
        val place = WritePlace.Collection(account.collection)
        account.write(place, item, 1uL, listOf(value("/type", "\"SecureNote\""), value("/name", "\"Note\"")))
        account.write(WritePlace.PrivatePart, folder, 2uL, listOf(value("/name", "\"Work\"")))
        // A change that names the one before it, in `replaces`.
        account.write(place, item, 4uL, listOf(value("/name", "\"Renamed\"")))
        val view = ItemIds(account.primitives).view(account.collection, item)
        account.write(WritePlace.PrivatePart, view, 3uL, listOf(value("/favorite", "true")))
        account.rebuild()
        // The account's seed was wrapped with a key the platform keeps.
        val token = account.token.copy(signingSeed = account.token.signingSeed.copy(hardwareKey = "platform-key"))
        database.accountQueries.insert(accountId = token.id, data = token)
        // Exercise the foreign key even when the row was left behind by a previous projection.
        database.nativeVaultIconQueries.put(token.id, ByteArray(32), ByteArray(17))
        assertTrue(TABLES.all { count(it) > 0 }, TABLES.associateWith(::count).toString())

        removeAccount()(setOf(AccountId(account.accountId))).bind()

        assertEquals(TABLES.associateWith { 0L }, TABLES.associateWith(::count))
        assertEquals(listOf("platform-key"), hardware.deleted)
        assertEquals(emptyList(), database.nativeCleanupQueries.getAll().executeAsList())
    }

    @Test
    fun `bulk removal waits for recovery to finish outside the vault lock without a live session`() = runTest {
        val pairing = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                // Joining under the lock would prevent the pairing from finishing.
                withContext(NonCancellable) {
                    manager.mutate("pairing ended") { db ->
                        assertTrue(db.accountQueries.get().executeAsList().isEmpty())
                    }.bind()
                }
            }
        }
        val guard = NativePairingGuard(account.accountId)
        guard.watch(account.draft.account.device, account.account, pairing)
        val stop = sessions.addKeptListener(guard)
        try {
            RemoveAccountsImpl(
                db = manager,
                fileService = files,
                backups = noBackups(),
                markBackupAsDirty = UploadTestMarkBackupAsDirty,
                pendingUploadGarbageCollector = NoPendingUploads,
                offlineAttachmentReconciler = NoOfflineAttachments,
                nativeAccountCleanup = cleanup,
                nativeSessions = sessions,
            )().bind()
            assertTrue(guard.removed)
            assertTrue(pairing.isCompleted)
        } finally {
            stop()
            pairing.cancel()
        }
    }

    @Test
    fun `a cleanup an interruption left is finished, and a target that fails stays on the list`() = runTest {
        val queries = database.nativeCleanupQueries
        queries.insert(accountId = "gone", account = "aa", kind = NativeCleanupKind.FILE, target = "file:///blob")
        queries.insert(accountId = "gone", account = "aa", kind = NativeCleanupKind.PLATFORM_KEY, target = "key")
        files.existing += "file:///blob"
        hardware.failing += "key"
        assertFalse(cleanup.isFinished(database, "aa"))

        cleanup.finish().bind()
        assertEquals(listOf("file:///blob"), files.deleted)
        assertEquals(listOf(NativeCleanupKind.PLATFORM_KEY), queries.getAll().executeAsList().map { it.kind })
        assertFalse(cleanup.isFinished(database, "aa"))

        hardware.failing.clear()
        cleanup.finish().bind()
        assertTrue(cleanup.isFinished(database, "aa"))
        assertEquals(listOf("key"), hardware.deleted)
    }

    private fun removeAccount() = RemoveAccountByIdImpl(
        db = manager,
        fileService = files,
        backups = noBackups(),
        watchdog = UploadTestWatchdog,
        markBackupAsDirty = UploadTestMarkBackupAsDirty,
        pendingUploadGarbageCollector = NoPendingUploads,
        offlineAttachmentReconciler = NoOfflineAttachments,
        nativeAccountCleanup = cleanup,
        nativeSessions = sessions,
    )

    private fun count(table: String): Long = account.count(table)

    internal object NoPendingUploads : PendingUploadGarbageCollector {
        override fun invoke(accountId: String): IO<Unit> = ioUnit()

        override fun purge(accountId: String): IO<Unit> = ioUnit()
    }

    internal object NoOfflineAttachments : OfflineAttachmentReconciler {
        override fun launch(scope: CoroutineScope): Job = error("Not used by this test")

        override fun reconcile(
            accountId: String?,
            resetAttempts: Boolean,
        ): IO<Unit> = ioUnit()

        override fun purge(accountId: String): IO<Unit> = ioUnit()
    }

    private class RecordingFileService : FileService {
        val existing = mutableSetOf<String>()
        val deleted = mutableListOf<String>()

        override fun exists(uri: String): Boolean = uri in existing

        override fun readFromFile(uri: String): Source = error("Not used by this test")

        override fun writeToFile(uri: String): Sink = error("Not used by this test")

        override fun delete(uri: String): Boolean {
            deleted += uri
            return existing.remove(uri)
        }
    }

    private class RecordingHardwareKey : NativeHardwareKey {
        val failing = mutableSetOf<String>()
        val deleted = mutableListOf<String>()

        override fun create(): NativeHardwareSecret? = null

        override fun open(stored: String): ByteArray? = null

        override fun delete(stored: String): Boolean {
            if (stored in failing) return false
            deleted += stored
            return true
        }
    }

    private companion object {
        val TABLES = listOf(
            "account",
            "profile",
            "meta",
            "collection",
            "cipher",
            "folder",
            "nativeAccountState",
            "nativeStatement",
            "nativeEntry",
            "nativeEntryChain",
            "nativeCountingEnd",
            "nativeEntryNames",
            "nativeChainTip",
            "nativePayload",
            "nativeKey",
            "nativeName",
            "nativeVaultIcon",
            "nativeBox",
        )
    }
}
