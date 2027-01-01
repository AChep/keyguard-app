package com.artemchep.keyguard.provider.bitwarden.usecase

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.io
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.FolderHierarchyMode
import com.artemchep.keyguard.common.model.PatchSendRequest
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.model.create.CreateSendRequest
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.usecase.AddFolder
import com.artemchep.keyguard.common.usecase.AddFolderRequest
import com.artemchep.keyguard.common.usecase.GetCanWrite
import com.artemchep.keyguard.common.usecase.GetWriteAccess
import com.artemchep.keyguard.common.usecase.QueueSyncById
import com.artemchep.keyguard.common.usecase.ResolveFolderHierarchyMode
import com.artemchep.keyguard.common.usecase.createCiphers
import com.artemchep.keyguard.copy.Base64ServiceJvm
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.confirmation.organization.FolderInfo
import com.artemchep.keyguard.platform.leParseUri
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestCryptoGenerator
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestMarkBackupAsDirty
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestPasswordStrength
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestUnusedFileService
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestVaultDatabaseManager
import com.artemchep.keyguard.provider.bitwarden.sync.v2.createUploadTestDatabase
import com.artemchep.keyguard.provider.bitwarden.sync.v2.insertUploadTestAccount
import com.artemchep.keyguard.provider.bitwarden.upload.EncryptedFilePendingUploadService
import com.artemchep.keyguard.provider.bitwarden.upload.FailingEncryptedFilePendingUploadService
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadFile
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadRef
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadScope
import com.artemchep.keyguard.provider.bitwarden.upload.impl.PendingUploadCoordinatorImpl
import com.artemchep.keyguard.provider.bitwarden.upload.path
import com.artemchep.keyguard.provider.bitwarden.usecase.util.ModifyDatabase
import com.artemchep.keyguard.provider.bitwarden.usecase.util.ModifySendById
import com.artemchep.keyguard.provider.nativeaccount.testNativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.testNativeBlobStore
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.flowOf
import kotlinx.io.Source
import kotlinx.io.readByteArray
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

internal class AddCipherFixture(canWrite: Boolean = true) : AutoCloseable {
    val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
    val database = createUploadTestDatabase(driver.also { Database.Schema.create(it) })

    init {
        database.insertUploadTestAccount("account")
    }

    val uploads = RecordingEncryptedFilePendingUploadService()
    var beforeMutation: suspend () -> Unit = {}
    var afterMutation: suspend () -> Unit = {}
    var createFolders: suspend (Collection<AddFolderRequest>) -> List<String> = { error("Unexpected folder") }

    private val cryptoGenerator = object : CryptoGenerator by UploadTestCryptoGenerator {
        private var nextId = 0

        override fun uuid(): String = "generated-${++nextId}"

        // The recording upload service only needs a key of the requested length.
        override fun hkdf(
            seed: ByteArray,
            salt: ByteArray?,
            info: ByteArray?,
            length: Int,
        ) = ByteArray(length)

        override fun hashSha256(data: ByteArray): ByteArray =
            java.security.MessageDigest.getInstance("SHA-256").digest(data)
    }
    private val manager = object : VaultDatabaseManager by UploadTestVaultDatabaseManager(database) {
        override fun <T> mutate(
            tag: String,
            block: suspend (Database) -> T,
        ): IO<T> = ioEffect {
            beforeMutation()
            block(database).also { afterMutation() }
        }
    }
    private val modifyDatabase = ModifyDatabase(
        db = manager,
        getCanWrite = object : GetCanWrite {
            override fun invoke() = flowOf(canWrite)
        },
        getWriteAccess = object : GetWriteAccess {
            override fun invoke() = flowOf(true)
        },
        queueSyncById = object : QueueSyncById {
            override fun invoke(accountId: AccountId) = io(Unit)
        },
        markBackupAsDirty = UploadTestMarkBackupAsDirty,
    )
    val useCase = AddCipherImpl(
        modifyDatabase = modifyDatabase,
        addFolder = object : AddFolder {
            override fun invoke(requests: Collection<AddFolderRequest>): IO<List<String>> =
                ioEffect { createFolders(requests) }
        },
        resolveFolderHierarchyMode = object : ResolveFolderHierarchyMode {
            override fun invoke(accountId: AccountId) = io(FolderHierarchyMode.Path)
        },
        cryptoGenerator = cryptoGenerator,
        getPasswordStrength = UploadTestPasswordStrength,
        gpgKeyMetadataResolver = null,
        base64Service = Base64ServiceJvm(),
        pendingUploadCoordinator = PendingUploadCoordinatorImpl(uploads),
        nativeSave = testNativeAccountSave(manager),
        nativeBlobs = testNativeBlobStore(manager),
        fileService = UploadTestUnusedFileService,
    )

    fun staged(id: String): CreateRequest.Attachment.Staged {
        val file = PendingUploadFile(PendingUploadRef("/tmp/$id.bin"), plainSize = 6L, encryptedSize = 64L)
        uploads.existingPaths += file.path
        return CreateRequest.Attachment.Staged(
            id = id,
            name = "$id.pdf",
            keyBase64 = Base64ServiceJvm().encodeToString(ByteArray(64)),
            file = file,
        )
    }

    suspend fun create(vararg requests: CreateRequest) =
        useCase.createCiphers(requests.toList(), cryptoGenerator).bind()

    suspend fun save(requests: Map<String?, CreateRequest>) = useCase(requests).bind()

    suspend fun patchSend(
        id: String,
        patch: PatchSendRequest.Data,
    ) = PatchSendByIdImpl(ModifySendById(modifyDatabase), Base64ServiceJvm())(
        PatchSendRequest(mapOf(id to patch)),
    ).bind()

    suspend fun createSend(request: CreateSendRequest) = saveSend(null, request)

    suspend fun saveSend(
        sendId: String?,
        request: CreateSendRequest,
    ) = AddSendImpl(
        modifyDatabase = modifyDatabase,
        cryptoGenerator = cryptoGenerator,
        base64Service = Base64ServiceJvm(),
        pendingUploadCoordinator = PendingUploadCoordinatorImpl(uploads),
    )(mapOf(sendId to request)).bind().single()

    fun rows() = database.cipherQueries.get().executeAsList()

    fun insert(cipher: BitwardenCipher) {
        database.cipherQueries.insert(
            cipherId = cipher.cipherId,
            accountId = cipher.accountId,
            folderId = cipher.folderId,
            data = cipher,
            updatedAt = cipher.revisionDate,
        )
    }

    fun assertDiscarded(expectedPaths: Set<String>) {
        assertEquals(expectedPaths, uploads.deletedPaths)
        assertTrue(uploads.existingPaths.isEmpty())
        assertTrue(rows().isEmpty())
    }

    fun assertSavedFiles(
        expectedPaths: Set<String>,
        cipherCount: Int,
    ) {
        val rows = rows()
        assertEquals(cipherCount, rows.size)
        val savedPaths = rows.flatMap { row ->
            row.data_.attachments.map { attachment ->
                requireNotNull((attachment as BitwardenCipher.Attachment.Local).pendingUpload).path
            }
        }.toSet()
        assertEquals(expectedPaths, savedPaths)
        assertEquals(expectedPaths, uploads.existingPaths)
        assertTrue(uploads.deletedPaths.isEmpty())
    }

    override fun close() {
        driver.close()
    }

    /** Models file lifetime while the real coordinator owns persistence and cleanup. */
    class RecordingEncryptedFilePendingUploadService :
        EncryptedFilePendingUploadService by FailingEncryptedFilePendingUploadService {
        val existingPaths = mutableSetOf<String>()
        val stagedPaths = mutableSetOf<String>()
        val stagedSources = mutableListOf<String>()
        val stagedContents = mutableListOf<ByteArray>()
        val deletedPaths = mutableSetOf<String>()
        var beforeStage: suspend (String) -> Unit = {}

        override suspend fun stage(
            scope: PendingUploadScope,
            fileId: String,
            source: Source,
            fileKey: ByteArray,
        ): PendingUploadFile {
            val bytes = source.readByteArray()
            stagedContents += bytes
            val file = PendingUploadFile(
                ref = PendingUploadRef("/tmp/${scope.accountId}/${scope.namespace}/$fileId.bin"),
                plainSize = bytes.size.toLong(),
                encryptedSize = bytes.size + 64L,
            )
            existingPaths += file.path
            stagedPaths += file.path
            return file
        }

        override suspend fun stage(
            scope: PendingUploadScope,
            fileId: String,
            sourceUri: String,
            fileKey: ByteArray,
        ): PendingUploadFile {
            beforeStage(sourceUri)
            val file = PendingUploadFile(
                ref = PendingUploadRef("/tmp/${scope.accountId}/${scope.namespace}/$fileId.bin"),
                plainSize = 6L,
                encryptedSize = 64L,
            )
            existingPaths += file.path
            stagedPaths += file.path
            stagedSources += sourceUri
            return file
        }

        override suspend fun delete(pendingUpload: PendingUploadFile) {
            // Like the real service, which switches to the IO dispatcher first.
            currentCoroutineContext().ensureActive()
            deletedPaths += pendingUpload.path
            existingPaths -= pendingUpload.path
        }
    }

    companion object {
        fun local(id: String) = CreateRequest.Attachment.Local(
            id = id,
            uri = leParseUri("file:///tmp/$id.pdf"),
            name = "$id.pdf",
        )

        fun request(vararg attachments: CreateRequest.Attachment) = CreateRequest(
            ownership2 = CreateRequest.Ownership2("account", FolderInfo.None, null, emptySet()),
            title = "Report",
            type = DSecret.Type.SecureNote,
            favorite = false,
            reprompt = false,
            attachments = persistentListOf(*attachments),
            now = Instant.fromEpochSeconds(1_000L),
        )
    }
}
