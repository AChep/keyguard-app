package com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.encode
import app.keemobile.kotpass.database.modifiers.modifyCredentials
import app.keemobile.kotpass.models.Group
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.AccountTask
import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.file.FileAccessToken
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.service.googledrive.GoogleDriveClientFactory
import com.artemchep.keyguard.common.service.googledrive.InMemoryGoogleDriveClient
import com.artemchep.keyguard.common.service.keepass.rootGroupId
import com.artemchep.keyguard.common.service.logging.LogRepositoryBridge
import com.artemchep.keyguard.common.service.s3.InMemoryS3Client
import com.artemchep.keyguard.common.service.s3.S3ClientFactory
import com.artemchep.keyguard.common.service.webdav.WebDavClientFactory
import com.artemchep.keyguard.common.usecase.QueueSyncById
import com.artemchep.keyguard.common.usecase.WatchdogImpl
import com.artemchep.keyguard.core.store.bitwarden.BitwardenMeta
import com.artemchep.keyguard.core.store.bitwarden.BitwardenProfile
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.core.store.bitwarden.FileLocation
import com.artemchep.keyguard.core.store.bitwarden.KeePassToken
import com.artemchep.keyguard.core.store.bitwarden.OAuthAccount
import com.artemchep.keyguard.core.store.bitwarden.OAuthGrant
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestMarkBackupAsDirty
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestUnusedFileService
import com.artemchep.keyguard.provider.bitwarden.usecase.MAX_RECOVERY_KEY_FILE_BYTES
import com.artemchep.keyguard.provider.bitwarden.usecase.RepairKeePassAccount
import com.artemchep.keyguard.provider.bitwarden.usecase.RepairKeePassAccount.Result
import com.artemchep.keyguard.provider.bitwarden.usecase.recognizesDatabase
import com.artemchep.keyguard.util.webdav.KtorWebDavClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodedPath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import kotlinx.io.Source
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

@Suppress("TooManyFunctions")
class RepairKeePassAccountTest {
    private val db = createTestDatabase()
    private val source = createTestKeePassDatabase()
    private var bytes = source.encode()
    private var keyBytes = "replacement-key".encodeToByteArray()
    private val original = insertAccount(db).let {
        it.copy(database = it.database.copy(rootGroupId = source.rootGroupId))
    }
    private val id = AccountId(original.id)
    private val watchdog = WatchdogImpl(LogRepositoryBridge(emptyList()))
    private val queued = mutableListOf<AccountId>()
    private val drive = InMemoryGoogleDriveClient()
    private val bucket = InMemoryS3Client()
    private var onRead: () -> Unit = {}
    private var failQueue = false
    private val files = object : FileService by UploadTestUnusedFileService {
        override fun readFromFile(uri: String): Source = Buffer().apply { write(keyBytes) }
        override fun readFromFile(
            uri: String,
            accessToken: FileAccessToken?,
        ): Source {
            onRead()
            return Buffer().apply { write(bytes) }
        }
    }

    private fun store(token: KeePassToken) = db.accountQueries.insert(accountId = token.id, data = token)
    private fun current() = db.accountQueries.get().executeAsOne().data_ as KeePassToken
    private fun credentials(
        password: String = "password",
        keyFile: Boolean = false,
    ) = RepairKeePassAccount.Credentials(Password(password), false, if (keyFile) "file:///key" else null)

    private fun repair(
        webDav: WebDavClientFactory = WebDavClientFactory { error("Unexpected request") },
        manager: VaultDatabaseManager = TestVaultDatabaseManager(db),
    ) = RepairKeePassAccount(
        db = manager,
        files = files,
        base64 = testBase64Service,
        webDav = webDav,
        s3 = S3ClientFactory { bucket },
        drive = GoogleDriveClientFactory { drive },
        supervisor = watchdog,
        markBackupAsDirty = UploadTestMarkBackupAsDirty,
        queueSyncById = object : QueueSyncById {
            override fun invoke(accountId: AccountId): IO<Unit> = {
                queued += accountId
                if (failQueue) error("Queue unavailable")
            }
        },
    )

    @Test
    fun `a legacy local profile learns its root from normal sync before allowing a repair`() = runTest {
        val legacy = current()
        val profile = BitwardenProfile(
            accountId = legacy.id,
            profileId = legacy.id,
            name = "",
            keyBase64 = "",
            privateKeyBase64 = "",
            email = "",
            masterPasswordHint = null,
        )
        db.profileQueries.insert(profileId = legacy.id, accountId = legacy.id, data = profile)
        assertTrue(db.recognizesDatabase(legacy, source))
        createOfflineCoordinator(db, files).sync(legacy)
        assertEquals(legacy.id, db.profileQueries.getByAccountId(legacy.id).executeAsOne().profileId)
        assertEquals(original, current())
        bytes = source.modifyCredentials { Credentials.from(EncryptedValue.fromString("new")) }.encode()
        assertEquals(Result.Saved, repair()(current(), credentials = credentials("new")))
        assertEquals(listOf(id), queued)
    }

    @Test
    fun `a legacy password can be repaired from matching entry and folder IDs before sync`() = runTest {
        val legacy = current()
        val group = Group(uuid = Uuid.random(), name = "Original")
        val entry = buildEntry(title = "Saved")
        val mutator = KeePassDbMutator(source)
        mutator.addGroup(group)
        mutator.addEntry(entry, group.uuid)
        bytes = mutator.database.modifyCredentials { Credentials.from(EncryptedValue.fromString("new")) }.encode()

        fun linked(uuid: Uuid) = BitwardenService(
            remote = BitwardenService.Remote(uuid.toString(), kotlin.time.Instant.fromEpochSeconds(1), null),
        )
        val folder = testBitwardenFolder("folder").copy(service = linked(group.uuid))
        db.folderQueries.insert(folderId = folder.folderId, accountId = legacy.id, data = folder)
        val edit = testBitwardenCipher("pending", name = "Edited").copy(service = linked(entry.uuid))
        insertLocalCipher(db, edit)
        insertLocalCipher(db, testBitwardenCipher("local-only"))
        assertTrue(db.recognizesDatabase(legacy, mutator.database))
        assertTrue(!db.recognizesDatabase(legacy, source))

        assertEquals(Result.Saved, repair()(legacy, credentials = credentials("new")))
        assertEquals(source.rootGroupId, current().database.rootGroupId)
        assertEquals(testBase64Service.encodeToString("new"), current().key.passwordBase64)
        assertEquals(edit, db.cipherQueries.getByCipherId(edit.cipherId).executeAsOne().data_)
        assertEquals(listOf(id), queued)
    }

    @Test
    fun `partial matches require confirmation and a stale approval cannot overwrite the account`() = runTest {
        val legacy = current()
        val entry = buildEntry()
        bytes = KeePassDbMutator(source).apply { addEntry(entry) }.database.encode()
        val remote = BitwardenService.Remote(entry.uuid.toString(), kotlin.time.Instant.fromEpochSeconds(1), null)
        insertLocalCipher(db, testBitwardenCipher("known").copy(service = BitwardenService(remote = remote)))
        val missing = testBitwardenFolder("missing").copy(
            service = BitwardenService(remote = remote.copy(id = Uuid.random().toString())),
        )
        db.folderQueries.insert(folderId = missing.folderId, accountId = legacy.id, data = missing)
        assertEquals(Result.Cancelled, repair()(legacy, credentials = credentials()))
        assertEquals(legacy, current())
        val result = repair()(legacy, credentials = credentials()) {
            store(original)
            true
        }
        assertEquals(Result.Stale, result)
        assertEquals(original, current())
        assertTrue(queued.isEmpty())
    }

    @Test
    fun `an unrecognized vault can be confirmed when only pending edits exist`() = runTest {
        val legacy = current()
        val edit = testBitwardenCipher("pending")
        insertLocalCipher(db, edit)
        bytes = source.modifyCredentials { Credentials.from(EncryptedValue.fromString("new")) }.encode()
        var prompts = 0
        val result = repair()(legacy, credentials = credentials("new")) {
            prompts++
            true
        }
        assertEquals(Result.Saved, result)
        assertEquals(1, prompts)
        assertEquals(source.rootGroupId, current().database.rootGroupId)
        assertEquals(edit, db.cipherQueries.getByCipherId(edit.cipherId).executeAsOne().data_)
        assertEquals(listOf(id), queued)
    }

    @Test
    fun `cancellation while checking legacy contents cannot open a stale confirmation`() = runTest {
        val job = Job()
        val replace = repair(manager = cancellingManager(db, job))
        insertLocalCipher(db, testBitwardenCipher("pending"))
        var confirmations = 0
        launch(job) {
            replace(current(), credentials = credentials()) {
                confirmations++
                true
            }
        }.join()
        assertEquals(0, confirmations)
        assertTrue(queued.isEmpty())
    }

    @Test
    fun `cancellation after credential replacement still queues sync`() = runTest {
        val job = Job()
        val replace = repair(manager = cancellingManager(db, job))
        bytes = source.modifyCredentials { Credentials.from(EncryptedValue.fromString("new")) }.encode()
        launch(job) { replace(current(), credentials = credentials("new")) }.join()
        assertEquals(testBase64Service.encodeToString("new"), current().key.passwordBase64)
        assertEquals(listOf(id), queued)
    }

    @Test
    fun `oversized key file is rejected before credentials are saved`() = runTest {
        val account = current()
        keyBytes = ByteArray(MAX_RECOVERY_KEY_FILE_BYTES.toInt() + 1)
        assertEquals(Result.KeyFileTooLarge, repair()(account, credentials = credentials(keyFile = true)))
        assertEquals(account, current())
        assertTrue(queued.isEmpty())
    }

    @Test
    fun `password and key file change together only after the source opens`() = runTest {
        store(original)
        val edit = testBitwardenCipher(cipherId = "pending", accountId = original.id, name = "Offline")
        insertLocalCipher(db, edit)
        bytes = source.modifyCredentials { Credentials.from(EncryptedValue.fromString("changed"), keyBytes) }.encode()
        assertFails { createOfflineCoordinator(db, files).sync(original) }
        val meta = db.metaQueries.getByAccountId(id.id).executeAsOne().data_
        val failure = assertIs<BitwardenMeta.LastSyncResult.Failure>(meta.lastSyncResult)
        assertEquals(SyncFailureCause.DATABASE_CREDENTIALS.code, failure.causeCode)
        assertEquals(Result.CredentialsRequired, repair()(original, credentials = credentials("changed")))
        assertEquals(original, current())
        assertTrue(queued.isEmpty())
        assertEquals(Result.Saved, repair()(original, credentials = credentials("changed", keyFile = true)))
        assertEquals(testBase64Service.encodeToString("changed"), current().key.passwordBase64)
        assertEquals(testBase64Service.encodeToString(keyBytes), current().key.keyBase64)
        assertEquals(edit, db.cipherQueries.getByCipherId(edit.cipherId).executeAsOne().data_)
        assertEquals(listOf(id), queued)
    }

    @Test
    fun `a stale selection or cancellation cannot overwrite credentials`() = runTest {
        store(original)
        onRead = { throw CancellationException() }
        assertFailsWith<CancellationException> { repair()(original, credentials = credentials()) }
        assertEquals(original, current())
        val changed = original.copy(key = original.key.copy(passwordBase64 = "changed"))
        onRead = { store(changed) }
        assertEquals(Result.Stale, repair()(original, credentials = credentials()))
        assertEquals(changed, current())
        db.accountQueries.deleteByAccountId(original.id)
        assertEquals(Result.Stale, repair()(original, credentials = credentials()))
        assertTrue(queued.isEmpty())
    }

    @Test
    fun `busy and wrong root are rejected while a queue failure preserves a verified repair`() = runTest {
        store(original)
        watchdog.track(id, AccountTask.SYNC) {
            assertEquals(Result.Busy, repair()(original, credentials = credentials()))
        }.bind()
        bytes = createTestKeePassDatabase().encode()
        assertEquals(Result.WrongTarget, repair()(original, credentials = credentials()))
        assertTrue(queued.isEmpty())
        bytes = source.modifyCredentials { Credentials.from(EncryptedValue.fromString("updated")) }.encode()
        failQueue = true
        assertEquals(Result.SavedWithoutSync, repair()(original, credentials = credentials("updated")))
        assertEquals(testBase64Service.encodeToString("updated"), current().key.passwordBase64)
        assertEquals(listOf(id), queued)
    }

    @Test
    fun `Drive requires the same Google user and file and commits a renewed grant with the new key`() = runTest {
        val folder = drive.putFolder("Vaults")
        val changed = source.modifyCredentials { Credentials.from(EncryptedValue.fromString("new")) }.encode()
        val file = drive.putFile("vault.kdbx", folder.id, changed)
        val account = OAuthAccount(providerAccountId = "user", grant = OAuthGrant.GooglePlayServices)
        val old = FileLocation.GoogleDrive(account, file.id, displayName = file.name)
        val expected = original.copy(database = original.database.copy(location = old))
        store(expected)
        val next = old.copy(account = account.copy(grant = OAuthGrant.RefreshToken("client", Password("renewed"))))
        assertEquals(Result.WrongTarget, repair()(expected, next.copy(fileId = "another")))
        val other = next.copy(account = account.copy(providerAccountId = "other"))
        assertEquals(Result.WrongTarget, repair()(expected, other))
        assertEquals(Result.CredentialsRequired, repair()(expected, next))
        assertEquals(expected, current())
        assertEquals(Result.Saved, repair()(expected, next, credentials("new")))
        assertEquals(next, current().database.location)
        assertEquals(listOf(id), queued)
    }

    @Test
    fun `S3 repairs the region or access key but cannot switch objects`() = runTest {
        val old = FileLocation.S3(
            bucket = "vaults",
            key = "main.kdbx",
            displayName = "main.kdbx",
            accessKeyId = "old",
            secretAccessKey = Password("secret"),
        )
        val expected = original.copy(database = original.database.copy(location = old, rootGroupId = null))
        store(expected)
        bucket.objects[old.key] = bytes
        val next = old.copy(region = "eu-west-1", accessKeyId = "new")
        assertEquals(Result.WrongTarget, repair()(expected, next.copy(bucket = "other")))
        assertEquals(Result.WrongTarget, repair()(expected, next.copy(endpoint = "https://other.example.com")))
        assertEquals(Result.Saved, repair()(expected, next))
        assertEquals(next, current().database.location)
        assertEquals(source.rootGroupId, current().database.rootGroupId)
        assertTrue(bucket.preconditions.isEmpty())
        assertEquals(listOf(id), queued)
    }

    @Test
    fun `WebDAV validates with one read and never writes to a different address`() = runTest {
        val old = FileLocation.WebDav("https://example.com/vault.kdbx", "user", Password("old"), "vault.kdbx")
        val expected = original.copy(database = original.database.copy(location = old))
        store(expected)
        val next = old.copy(password = Password("new"))
        val requests = mutableListOf<HttpMethod>()
        val propfind = HttpMethod("PROPFIND")
        val client = HttpClient(
            MockEngine {
                requests += it.method
                val path = it.url.encodedPath
                val kind = if (path == "/") "<D:collection/>" else ""
                when (it.method) {
                    HttpMethod.Options -> respond("")

                    propfind -> respond(
                        """
                    <D:multistatus xmlns:D="DAV:"><D:response><D:href>$path</D:href><D:propstat>
                    <D:prop><D:resourcetype>$kind</D:resourcetype></D:prop>
                    <D:status>HTTP/1.1 200 OK</D:status>
                    </D:propstat></D:response></D:multistatus>
                        """.trimIndent(),
                        status = HttpStatusCode.MultiStatus,
                    )

                    HttpMethod.Get -> respond(bytes)

                    else -> error("Unexpected WebDAV write")
                }
            },
        )
        try {
            val save = repair(WebDavClientFactory { KtorWebDavClient(client, it) })
            assertEquals(Result.WrongTarget, save(expected, next.copy(url = "https://other.example.com/vault.kdbx")))
            val result = save(expected, next)
            assertEquals(listOf(HttpMethod.Options, propfind, propfind, HttpMethod.Get), requests)
            assertEquals(Result.Saved, result)
            assertEquals(next, current().database.location)
            assertEquals(listOf(id), queued)
        } finally {
            client.close()
        }
    }
}
