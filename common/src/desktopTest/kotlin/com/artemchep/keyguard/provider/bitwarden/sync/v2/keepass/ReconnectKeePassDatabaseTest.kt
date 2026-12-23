package com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.encode
import app.keemobile.kotpass.database.modifiers.modifyCredentials
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.AccountTask
import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.common.service.backup.BackupConfig
import com.artemchep.keyguard.common.service.backup.BackupConfigRepositoryImpl
import com.artemchep.keyguard.common.service.backup.BackupStoreConfig
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.file.DocumentAccess
import com.artemchep.keyguard.common.service.file.DocumentAccessException
import com.artemchep.keyguard.common.service.file.FileAccessToken
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.service.keepass.rootGroupId
import com.artemchep.keyguard.common.service.keyvalue.impl.JsonKeyValueStore
import com.artemchep.keyguard.common.service.logging.LogRepositoryBridge
import com.artemchep.keyguard.common.usecase.QueueSyncById
import com.artemchep.keyguard.common.usecase.WatchdogImpl
import com.artemchep.keyguard.core.store.bitwarden.BitwardenMeta
import com.artemchep.keyguard.core.store.bitwarden.BitwardenProfile
import com.artemchep.keyguard.core.store.bitwarden.FileLocation
import com.artemchep.keyguard.core.store.bitwarden.KeePassToken
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestUnusedFileService
import com.artemchep.keyguard.provider.bitwarden.usecase.ReconnectKeePassDatabase
import com.artemchep.keyguard.provider.bitwarden.usecase.ReconnectKeePassDatabase.Result
import com.artemchep.keyguard.provider.bitwarden.usecase.RepairKeePassAccount
import com.artemchep.keyguard.provider.bitwarden.usecase.releaseUnusedGrants
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import kotlinx.io.Source
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertIs
import kotlin.test.assertTrue

@Suppress("TooManyFunctions")
class ReconnectKeePassDatabaseTest {
    private val db = createTestDatabase()
    private val source = createTestKeePassDatabase()
    private val token = insertAccount(db, uri = FILE).let {
        it.copy(database = it.database.copy(rootGroupId = source.rootGroupId))
    }.also { db.accountQueries.insert(accountId = it.id, data = it) }
    private val id = AccountId(token.id)
    private val backups = BackupConfigRepositoryImpl(JsonKeyValueStore(), testJson)
    private val watchdog = WatchdogImpl(LogRepositoryBridge(emptyList()))
    private val queued = mutableListOf<AccountId>()
    private val access = FakeAccess()
    private var bytes = source.encode()
    private var failure: Exception? = null
    private val files = object : FileService by UploadTestUnusedFileService {
        override val documentAccess = access
        override fun readFromFile(
            uri: String,
            accessToken: FileAccessToken?,
        ): Source {
            failure?.let { throw it }
            return Buffer().apply { write(bytes) }
        }
    }
    private val reconnect = reconnectWith(TestVaultDatabaseManager(db))

    private fun reconnectWith(manager: VaultDatabaseManager) = ReconnectKeePassDatabase(
        db = manager,
        files = files,
        base64 = testBase64Service,
        backups = backups,
        supervisor = watchdog,
        queueSyncById = object : QueueSyncById {
            override fun invoke(accountId: AccountId): IO<Unit> = { queued += accountId }
        },
    )

    private fun account() = db.accountQueries.get().executeAsOne().data_ as KeePassToken

    @Test
    fun `cancellation after reconnect still releases the old grant and queues sync`() = runTest {
        val job = Job()
        val repair = reconnectWith(cancellingManager(db, job))
        val target = requireNotNull(repair.target(id))
        launch(job) { repair(id, target, TREE, folder = true) }.join()
        assertEquals(CHILD, (account().database.location as FileLocation.Local).uri)
        assertEquals(listOf(FILE), access.released)
        assertEquals(listOf(id), queued)
    }

    @Test
    fun `an empty legacy account restores access without a confirmation`() = runTest {
        insertAccount(db, uri = FILE)
        val target = requireNotNull(reconnect.target(id))
        assertEquals(Result.Success, reconnect(id, target, TREE, folder = true))
        assertEquals(source.rootGroupId, account().database.rootGroupId)
        assertEquals(listOf(TREE), access.persisted)
        assertEquals(listOf(id), queued)
    }

    @Test
    fun `two existing local profiles can both migrate on their persisted document`() = runTest {
        val legacy = listOf(insertAccount(db, uri = FILE), insertAccount(db, accountId = "second", uri = FILE))
        access.persisted += FILE
        val coordinator = createOfflineCoordinator(db, files)
        for (account in legacy) {
            val profile = BitwardenProfile(
                accountId = account.id,
                profileId = account.id,
                name = "",
                keyBase64 = "",
                privateKeyBase64 = "",
                email = "",
                masterPasswordHint = null,
            )
            db.profileQueries.insert(profileId = account.id, accountId = account.id, data = profile)
            coordinator.sync(account)
            val saved = db.accountQueries.getByAccountId(account.id).executeAsOne().data_ as KeePassToken
            assertEquals(source.rootGroupId, saved.database.rootGroupId)
        }
    }

    @Test
    fun `a legacy account cannot take a root pinned by another account even with approval`() = runTest {
        val legacy = insertAccount(db, uri = FILE)
        val other = token.copy(id = "another-account")
        db.accountQueries.insert(accountId = other.id, data = other)
        val target = requireNotNull(reconnect.target(id))
        assertEquals(Result.WrongDocument, reconnect(id, target, FILE, folder = false) { true })
        assertEquals(legacy, db.accountQueries.getByAccountId(id.id).executeAsOne().data_)
        assertTrue(access.persisted.isEmpty())
        assertTrue(queued.isEmpty())
    }

    @Test
    fun `legacy grants with only local edits require confirmation before pinning the root`() = runTest {
        val legacy = insertAccount(db, uri = FILE)
        insertLocalCipher(db, testBitwardenCipher("pending"))
        val target = requireNotNull(reconnect.target(id))
        assertEquals(Result.Cancelled, reconnect(id, target, FILE, folder = false))
        assertEquals(legacy, account())
        assertTrue(access.persisted.isEmpty())
        assertTrue(queued.isEmpty())
        // The picker still allows a read of the same URI, even though the user declined.
        val coordinator = createOfflineCoordinator(db, files)
        assertIs<DocumentAccessException>(assertFails { coordinator.sync(legacy) })
        assertEquals(legacy, account())
        assertEquals("pending", db.cipherQueries.getByAccountId(id.id).executeAsOne().cipherId)
        // A provider can also replace the document without revoking an existing grant.
        access.persisted += FILE
        assertIs<DocumentAccessException>(assertFails { coordinator.sync(legacy) })
        assertEquals(legacy, account())
        assertEquals(Result.Success, reconnect(id, target, FILE, folder = false) { true })
        assertEquals(source.rootGroupId, account().database.rootGroupId)
        assertEquals(listOf(id), queued)
    }

    @Test
    fun `grant and changed password are committed together only after verification`() = runTest {
        val target = requireNotNull(reconnect.target(id))
        bytes = source.modifyCredentials { Credentials.from(EncryptedValue.fromString("new")) }.encode()
        assertEquals(Result.CredentialsRequired, reconnect(id, target, TREE, folder = true))
        assertEquals(token, account())
        assertTrue(access.persisted.isEmpty())
        assertTrue(queued.isEmpty())
        val credentials = RepairKeePassAccount.Credentials(Password("new"), false, null)
        assertEquals(Result.Success, reconnect(id, target, TREE, folder = true, credentials = credentials))
        assertEquals(testBase64Service.encodeToString("new"), account().key.passwordBase64)
        assertEquals(listOf(TREE), access.persisted)
        assertEquals(listOf(id), queued)
    }

    @Test
    fun `renewing the same file preserves the account and queues one retry`() = runTest {
        val target = requireNotNull(reconnect.target(id))
        assertEquals(Result.Success, reconnect(id, target, FILE, folder = false))
        assertEquals(token, account())
        assertEquals(listOf(FILE), access.persisted)
        assertEquals(listOf(id), queued)
        assertTrue(access.released.isEmpty())
    }

    @Test
    fun `a tree replaces only the location and retains pending edits`() = runTest {
        val target = requireNotNull(reconnect.target(id))
        val edit = testBitwardenCipher(cipherId = "pending", accountId = token.id, name = "Offline")
        insertLocalCipher(db, edit)
        assertEquals(Result.Success, reconnect(id, target, TREE, folder = true))
        val original = token.database.location as FileLocation.Local
        assertEquals(token.copy(database = token.database.copy(location = original.copy(uri = CHILD))), account())
        assertEquals(edit.name, db.cipherQueries.getByCipherId(edit.cipherId).executeAsOne().data_.name)
        assertEquals(listOf(TREE), access.persisted)
        assertEquals(listOf(FILE), access.released)
        assertEquals(Result.Unavailable, reconnect(id, target, FILE, folder = false))
        assertEquals(listOf(id), queued)
    }

    @Test
    fun `wrong selection invalid database and denied persistence leave the token untouched`() = runTest {
        val target = requireNotNull(reconnect.target(id))
        assertEquals(Result.WrongDocument, reconnect(id, target, "other", folder = false))
        assertEquals(Result.WrongFolder, reconnect(id, target, "other", folder = true))
        access.readOnly = true
        assertEquals(Result.PermissionDenied, reconnect(id, target, TREE, folder = true))
        bytes = createTestKeePassDatabase().encode().apply { this[0] = 0 }
        assertEquals(Result.InvalidDatabase, reconnect(id, target, TREE, folder = true))
        assertEquals(token, account())
        assertTrue(access.persisted.isEmpty())
        assertTrue(queued.isEmpty())
    }

    @Test
    fun `a pinned root protects both recovery and sync before the first profile exists`() = runTest {
        val pinned = token.copy(database = token.database.copy(rootGroupId = "a-different-root"))
        db.accountQueries.insert(accountId = token.id, data = pinned)
        val target = requireNotNull(reconnect.target(id))
        assertEquals(Result.WrongDocument, reconnect(id, target, TREE, folder = true))
        assertFails { createOfflineCoordinator(db, files).sync(pinned) }
        assertEquals(pinned, account())
        assertTrue(access.persisted.isEmpty())
        assertTrue(queued.isEmpty())
    }

    @Test
    fun `a different database with the same password fails both recovery and sync`() = runTest {
        val coordinator = createOfflineCoordinator(db, files)
        coordinator.sync(token)
        bytes = createTestKeePassDatabase().encode()
        val target = requireNotNull(reconnect.target(id))
        assertEquals(Result.WrongDocument, reconnect(id, target, TREE, folder = true))
        assertFails { coordinator.sync(token) }
        val meta = db.metaQueries.getByAccountId(id.id).executeAsOne().data_
        assertEquals("wrong_file", assertIs<BitwardenMeta.LastSyncResult.Failure>(meta.lastSyncResult).causeCode)
        assertTrue(access.persisted.isEmpty())
        assertTrue(queued.isEmpty())
    }

    @Test
    fun `access failures are specific to the database and preserve the last successful sync`() = runTest {
        val coordinator = createOfflineCoordinator(db, files)
        coordinator.sync(token)
        fun meta() = db.metaQueries.getByAccountId(id.id).executeAsOne().data_
        val lastSuccess = meta().lastSyncTimestamp
        for (uri in listOf(FILE, "content://attachments/other")) {
            failure = DocumentAccessException(uri, missing = false, cause = SecurityException())
            assertFails { coordinator.sync(token) }
            val result = assertIs<BitwardenMeta.LastSyncResult.Failure>(meta().lastSyncResult)
            assertEquals(uri == FILE, result.requiresFileAccess)
            assertEquals(lastSuccess, meta().lastSyncTimestamp)
        }
    }

    @Test
    fun `running sync or deleted account blocks stale picker results`() = runTest {
        val target = requireNotNull(reconnect.target(id))
        watchdog.track(id, AccountTask.SYNC) {
            assertEquals(Result.Busy, reconnect(id, target, TREE, folder = true))
        }.bind()
        db.accountQueries.deleteByAccountId(id.id)
        assertEquals(Result.Unavailable, reconnect(id, target, FILE, folder = false))
        assertTrue(access.persisted.isEmpty())
        assertTrue(queued.isEmpty())
    }

    @Test
    fun `release a tree only after the last database and backup stop using it`() = runTest {
        val other = insertAccount(db, accountId = "second", uri = CHILD)
        db.releaseUnusedGrants(access, backups, listOf(CHILD))
        assertTrue(access.released.isEmpty())
        backups.setConfig(BackupConfig(store = BackupStoreConfig.Local(TREE))).bind()
        db.accountQueries.deleteByAccountId(other.id)
        db.releaseUnusedGrants(access, backups, listOf(CHILD))
        assertTrue(access.released.isEmpty())
        backups.setConfig(BackupConfig()).bind()
        db.releaseUnusedGrants(access, backups, listOf(CHILD))
        assertEquals(listOf(TREE), access.released)
    }

    private class FakeAccess : DocumentAccess {
        val persisted = mutableListOf<String>()
        val released = mutableListOf<String>()
        var readOnly = false
        override fun supportsFolder(uri: String) = true
        override fun resolve(
            original: String,
            selection: String,
            folder: Boolean,
        ): String? = when {
            folder && selection == TREE -> CHILD
            !folder && selection == FILE -> FILE
            else -> null
        }
        override fun hasPersistedAccess(uri: String) = grantUri(uri) in persisted
        override fun persist(uri: String) {
            if (readOnly) throw SecurityException()
            persisted += grantUri(uri)
        }
        override fun grantUri(uri: String) = if (uri == CHILD) TREE else uri
        override fun release(grant: String) {
            released += grant
        }
    }

    private companion object {
        const val FILE = "content://provider/document/vault"
        const val TREE = "content://provider/tree/folder"
        const val CHILD = "$TREE/document/vault"
    }
}

internal fun cancellingManager(
    database: Database,
    caller: Job,
): VaultDatabaseManager = object : VaultDatabaseManager by TestVaultDatabaseManager(database) {
    override fun <T> mutate(
        tag: String,
        block: suspend (Database) -> T,
    ) = ioEffect {
        val result = block(database)
        caller.cancel()
        currentCoroutineContext().ensureActive()
        result
    }
}
