package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.exception.NativeFileUnreadableException
import com.artemchep.keyguard.common.exception.NativeSaveRefusedException
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.FolderHierarchyMode
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.service.imports.ImportAttachmentSink
import com.artemchep.keyguard.common.service.imports.ImportAttachmentSource
import com.artemchep.keyguard.common.service.imports.ImportPlan
import com.artemchep.keyguard.common.service.imports.importSkips
import com.artemchep.keyguard.common.usecase.AddCipher
import com.artemchep.keyguard.common.usecase.AddFolder
import com.artemchep.keyguard.common.usecase.AddFolderRequest
import com.artemchep.keyguard.common.usecase.CommitImportPlanRequest
import com.artemchep.keyguard.common.usecase.CommitImportPlanResult
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetCollections
import com.artemchep.keyguard.common.usecase.ImportCommitStage
import com.artemchep.keyguard.common.usecase.ResolveFolderHierarchyMode
import com.artemchep.keyguard.feature.confirmation.organization.FolderInfo
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.body.FormatNames
import com.artemchep.keyguard.provider.bitwarden.upload.FailingPendingUploadCoordinator
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadCoordinator
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadFile
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadRef
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadTarget
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRefusal
import com.artemchep.keyguard.test.IdentityBase64Service
import com.artemchep.keyguard.test.TestCryptoGenerator
import com.artemchep.keyguard.test.createAccount
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import kotlinx.io.Source
import kotlinx.io.readString
import kotlinx.io.writeString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class CommitImportPlanImplTest {
    private val stages = mutableListOf<ImportCommitStage>()
    private val failedItems = mutableListOf<Int>()
    private val addFolder = CommitRecordingAddFolder()
    private val addCipher = CommitRecordingAddCipher()
    private val coordinator = CommitRecordingPendingUploadCoordinator()
    private val nativeWrites = mutableListOf<Pair<ImportBatch, ImportAttachmentSource>>()
    private var accounts = listOf(createAccount(ACCOUNT_ID, AccountType.BITWARDEN))
    private fun collection(id: String, readOnly: Boolean = false) = DCollection(
        id = id,
        externalId = null,
        organizationId = "org",
        accountId = ACCOUNT_ID,
        revisionDate = TEST_INSTANT,
        name = id,
        readOnly = readOnly,
        hidePasswords = false,
    )

    private var collections = listOf(collection("a"))
    private var nativeKinds = FormatNames.V1.item.kinds.keys

    private fun commitImportPlan() = CommitImportPlanImpl(
        resolveFolderHierarchyMode = object : ResolveFolderHierarchyMode {
            override fun invoke(accountId: AccountId): IO<FolderHierarchyMode> = {
                FolderHierarchyMode.ParentId
            }
        },
        addFolder = addFolder,
        addCipher = addCipher,
        cryptoGenerator = CommitSequentialCryptoGenerator(),
        pendingUploadCoordinator = coordinator,
        base64Service = IdentityBase64Service,
        getAccounts = object : GetAccounts {
            override fun invoke(): Flow<List<DAccount>> = flowOf(accounts)
        },
        getCollections = object : GetCollections {
            override fun invoke() = flowOf(collections)
        },
        nativeImportWriter = NativeImportWriter { batch, source -> nativeWrites += batch to source },
        nativeKinds = nativeKinds,
    )

    @Test
    fun `shared imports resolve the writable destination before creating any folders`() = runTest {
        accounts = listOf(createAccount(ACCOUNT_ID, AccountType.NATIVE))
        val plan = plan(
            folders = listOf(ImportPlan.Folder("work", null, "Work")),
            items = listOf(item(title = "Login", folderKey = "work")),
        )
        collections = listOf(collection("a", readOnly = true))
        assertEquals(NativeRefusal.NoEdit, assertFailsWith<NativeSaveRefusedException> { commit(plan) }.reason)
        collections = listOf(collection("a"), collection("b"))
        assertEquals(
            NativeRefusal.CollectionNotNamed,
            assertFailsWith<NativeSaveRefusedException> { commit(plan) }.reason,
        )
        // The chosen collection disappeared. Do not fall back to a different one.
        collections = listOf(collection("a"))
        assertFailsWith<NativeSaveRefusedException> { commit(plan, collectionId = "b") }
        assertTrue(addFolder.ids.isEmpty())
        assertTrue(addCipher.requests.isEmpty())

        commit(plan)
        assertEquals(setOf("a"), addCipher.requests.single().single().ownership2?.collectionIds)
        collections = listOf(collection("a"), collection("b"))
        commit(plan, collectionId = "b")
        val ownership = addCipher.requests.last().single().ownership2
        assertEquals("org", ownership?.organizationId)
        assertEquals(setOf("b"), ownership?.collectionIds)
    }

    @Test
    fun `items are written to the account filed and titled`() = runTest {
        val plan = plan(
            folders = listOf(ImportPlan.Folder("work", null, "Work")),
            items = listOf(
                item(title = " ", folderKey = "work"),
                item(title = "Root"),
            ),
        )

        val result = commit(plan)

        assertEquals(CommitImportPlanResult(itemCount = 2, folderCount = 1), result)
        assertEquals(listOf(ImportCommitStage.Destination, ImportCommitStage.Folders, ImportCommitStage.Save), stages)
        val folderId = addFolder.ids.single()
        val written = addCipher.requests.single()
        assertEquals(listOf(UNTITLED, "Root"), written.map { it.title })
        assertEquals(
            listOf(FolderInfo.Id(folderId), FolderInfo.None),
            written.map { it.ownership2?.folder },
        )
        assertTrue(written.all { it.ownership2?.accountId == ACCOUNT_ID })
    }

    @Test
    fun `the default folder takes only the items without a planned folder`() = runTest {
        val plan = plan(
            folders = listOf(ImportPlan.Folder("work", null, "Work")),
            items = listOf(
                item(title = "Filed", folderKey = "work"),
                item(title = "Root"),
            ),
        )

        commit(plan, folder = FolderInfo.Id("existing"))

        val folderId = addFolder.ids.single()
        assertEquals(
            listOf(FolderInfo.Id(folderId), FolderInfo.Id("existing")),
            addCipher.requests.single().map { it.ownership2?.folder },
        )
    }

    @Test
    fun `a new default folder is created for the items without a planned folder`() = runTest {
        val plan = plan(
            folders = listOf(ImportPlan.Folder("work", null, "Work")),
            items = listOf(
                item(title = "Filed", folderKey = "work"),
                item(title = "Root"),
            ),
        )

        val result = commit(plan, folder = FolderInfo.New("Imported"))

        assertEquals(CommitImportPlanResult(itemCount = 2, folderCount = 2), result)
        assertEquals(listOf("Work", "Imported"), addFolder.names)
        val (workId, importedId) = addFolder.ids
        assertEquals(
            listOf(FolderInfo.Id(workId), FolderInfo.Id(importedId)),
            addCipher.requests.single().map { it.ownership2?.folder },
        )
    }

    @Test
    fun `archived and trashed items are created archived and trashed in the one write`() = runTest {
        val plan = plan(
            items = listOf(
                item(title = "Live"),
                item(title = "Archived").copy(archived = true),
                item(title = "Trashed").copy(trashed = true),
            ),
        )

        commit(plan)

        val written = addCipher.requests.single()
        assertEquals(listOf(null, TEST_INSTANT, null), written.map { it.archivedDate })
        assertEquals(listOf(null, null, TEST_INSTANT), written.map { it.deletedDate })
    }

    @Test
    fun `Bitwarden and KeePass still receive staged attachments`() = runTest {
        val plan = plan(
            items = listOf(
                item(title = "Note").copy(attachments = listOf(ImportPlan.Attachment("a", "a.txt", null))),
            ),
        )
        for (type in listOf(AccountType.BITWARDEN, AccountType.KEEPASS)) {
            accounts = listOf(createAccount(ACCOUNT_ID, type))
            commit(plan, attachments = CommitMemoryAttachmentSource("a" to "alpha"))
            val attachment = addCipher.requests.last().single().attachments.single()
            val staged = assertIs<CreateRequest.Attachment.Staged>(attachment)
            assertEquals("a.txt", staged.name)
            assertEquals(coordinator.staged.last(), staged.file)
        }
        assertTrue(nativeWrites.isEmpty())
        assertTrue(coordinator.deleted.isEmpty())
    }

    @Test
    fun `a failed folder write discards the staged attachments and writes no items`() = runTest {
        addFolder.fail = true
        val plan = plan(
            folders = listOf(ImportPlan.Folder("work", null, "Work")),
            items = listOf(
                item(title = "With file", folderKey = "work").copy(
                    attachments = listOf(ImportPlan.Attachment("a", "a.txt", null)),
                ),
            ),
        )

        assertFailsWith<IllegalStateException> {
            commit(plan, attachments = CommitMemoryAttachmentSource("a" to "alpha"))
        }

        assertEquals(1, coordinator.staged.size)
        assertEquals(coordinator.staged, coordinator.deleted)
        assertEquals(ImportCommitStage.Folders, stages.last())
        assertTrue(addCipher.requests.isEmpty())
    }

    @Test
    fun `a plan with attachments and no source fails before any write`() = runTest {
        val plan = plan(
            folders = listOf(ImportPlan.Folder("work", null, "Work")),
            items = listOf(
                item(title = "With file").copy(
                    attachments = listOf(ImportPlan.Attachment("a", "a.txt", null)),
                ),
            ),
        )

        assertFailsWith<IllegalStateException> {
            commit(plan, attachments = null)
        }

        assertEquals(ImportCommitStage.Attachments, stages.last())
        assertTrue(addFolder.ids.isEmpty())
        assertTrue(addCipher.requests.isEmpty())
    }

    @Test
    fun `native imports pass only retained items and folders to the file writer`() = runTest {
        accounts = listOf(createAccount(ACCOUNT_ID, AccountType.NATIVE))
        nativeKinds = FormatNames.V1.item.kinds.keys - "Login"
        collections = listOf(collection("a"), collection("b"))
        val plan = plan(
            folders = listOf(
                ImportPlan.Folder("work", null, "Work"),
                ImportPlan.Folder("other", null, "Other"),
            ),
            items = listOf(
                item(title = "With file", folderKey = "work").copy(
                    attachments = listOf(ImportPlan.Attachment("a", "a.txt", null)),
                ),
                item(title = "Skipped", folderKey = "other", type = DSecret.Type.Login).copy(
                    attachments = listOf(ImportPlan.Attachment("b", "b.txt", null)),
                ),
            ),
        )
        val source = CommitMemoryAttachmentSource("a" to "alpha")
        assertFailsWith<NativeFileUnreadableException> { commit(plan, collectionId = "a") }
        assertFailsWith<NativeSaveRefusedException> {
            commit(plan, attachments = source, collectionId = "gone")
        }
        assertTrue(nativeWrites.isEmpty())
        val result = commit(plan.copy(items = plan.items.reversed()), attachments = source, collectionId = "b")
        assertEquals(1, result.itemCount)
        assertEquals(1, result.folderCount)
        assertEquals(1, result.skipped?.count)
        val (batch, received) = nativeWrites.single()
        assertEquals(source, received)
        assertTrue(failedItems.isEmpty())
        batch.onItemFailure(0)
        assertEquals(listOf(1), failedItems)
        assertEquals(listOf(plan.items.first()), batch.plan.items)
        assertEquals(listOf(plan.folders.first()), batch.folders)
        val request = batch.createRequests(mapOf("work" to "id")).single()
        assertEquals(setOf("b"), request.ownership2?.collectionIds)
        assertEquals(FolderInfo.Id("id"), request.ownership2?.folder)
        assertTrue(coordinator.staged.isEmpty())
        assertTrue(addFolder.ids.isEmpty())
        assertTrue(addCipher.requests.isEmpty())
    }

    @Test
    fun `unsupported native items and folders used only by those items are skipped`() = runTest {
        accounts = listOf(createAccount(ACCOUNT_ID, AccountType.NATIVE))
        // Stands for a model with a kind the format lacks.
        nativeKinds = FormatNames.V1.item.kinds.keys - "SecureNote"
        val plan = plan(
            folders = listOf(
                ImportPlan.Folder("shared", null, "Shared"),
                ImportPlan.Folder("notes", null, "Notes"),
                ImportPlan.Folder("notes-sub", "notes", "Sub"),
                ImportPlan.Folder("parent", null, "Parent"),
                ImportPlan.Folder("parent-deep", "parent", "Deep"),
                ImportPlan.Folder("empty", null, "Empty"),
            ),
            items = listOf(
                item(title = "Shared login", folderKey = "shared", type = DSecret.Type.Login),
                item(title = "Shared note", folderKey = "shared"),
                // Its file is skipped with it, so it fails nothing.
                item(title = "Sub note", folderKey = "notes-sub").copy(
                    attachments = listOf(ImportPlan.Attachment("a", "a.txt", null)),
                ),
                item(title = "Parent note", folderKey = "parent"),
                item(title = "Deep login", folderKey = "parent-deep", type = DSecret.Type.Login),
                item(title = "Root note"),
            ),
        )

        val result = commit(plan)

        assertEquals(
            CommitImportPlanResult(
                itemCount = 2,
                folderCount = 4,
                skipped = CommitImportPlanResult.Skipped(
                    count = 4,
                    reason = CommitImportPlanResult.Skipped.Reason.KindNotInFormat,
                ),
            ),
            result,
        )
        assertEquals(listOf("Shared", "Parent", "Empty", "Deep"), addFolder.names)
        val written = addCipher.requests.single()
        assertEquals(listOf("Shared login", "Deep login"), written.map { it.title })
        assertTrue(nativeWrites.isEmpty())
        assertEquals(
            listOf(FolderInfo.Id("folder-0"), FolderInfo.Id("folder-3")),
            written.map { it.ownership2?.folder },
        )
        assertTrue(coordinator.staged.isEmpty())
    }

    @Test
    fun `a native account's format skips nothing the model holds`() = runTest {
        accounts = listOf(createAccount(ACCOUNT_ID, AccountType.NATIVE))
        val plan = plan(
            items = DSecret.Type.entries
                .filter { it != DSecret.Type.None }
                .map { item(title = it.name, type = it) },
        )

        val result = commit(plan)

        assertNull(result.skipped)
        assertEquals(plan.items.size, result.itemCount)
    }

    @Test
    fun `an import into another account skips no kind`() = runTest {
        nativeKinds = FormatNames.V1.item.kinds.keys - "SecureNote"
        val plan = plan(
            folders = listOf(ImportPlan.Folder("notes", null, "Notes")),
            items = listOf(
                item(title = "Note", folderKey = "notes"),
                item(title = "Login", type = DSecret.Type.Login),
            ),
        )

        val result = commit(plan)

        assertEquals(CommitImportPlanResult(itemCount = 2, folderCount = 1), result)
        assertEquals(listOf("Notes"), addFolder.names)
    }

    private suspend fun commit(
        plan: ImportPlan,
        attachments: ImportAttachmentSource? = null,
        folder: FolderInfo = FolderInfo.None,
        collectionId: String? = null,
    ): CommitImportPlanResult = commitImportPlan()(
        CommitImportPlanRequest(
            plan = plan,
            accountId = AccountId(ACCOUNT_ID),
            untitledTitle = UNTITLED,
            attachments = attachments,
            folder = folder,
            collectionId = collectionId,
            onStage = { stages += it },
            onItemFailure = { failedItems += it },
        ),
    ).bind()
}

private const val ACCOUNT_ID = "account-1"

private const val UNTITLED = "Untitled"

private val TEST_INSTANT = Instant.parse("2024-01-01T00:00:00Z")

private fun plan(
    folders: List<ImportPlan.Folder> = emptyList(),
    items: List<ImportPlan.Item>,
) = ImportPlan(
    source = ImportPlan.Source(),
    folders = folders,
    items = items,
    skips = importSkips(),
)

private fun item(
    title: String,
    folderKey: String? = null,
    type: DSecret.Type = DSecret.Type.SecureNote,
) = ImportPlan.Item(
    request = CreateRequest(
        type = type,
        title = title,
        now = TEST_INSTANT,
    ),
    folderKey = folderKey,
)

private class CommitRecordingAddFolder : AddFolder {
    var fail = false

    val ids = mutableListOf<String>()

    val names = mutableListOf<String>()

    override fun invoke(requests: Collection<AddFolderRequest>): IO<List<String>> = {
        check(!fail) { "AddFolder failed" }
        requests.mapIndexed { index, request ->
            names += request.name
            "folder-${ids.size + index}"
        }
            .also { ids += it }
    }
}

private class CommitRecordingAddCipher : AddCipher {
    val requests = mutableListOf<List<CreateRequest>>()

    val ids = mutableListOf<List<String>>()

    override fun invoke(requests: Map<String?, CreateRequest>): IO<List<String>> = {
        this.requests += requests.values.toList()
        requests.keys.map { "cipher-$it" }
            .also { ids += it }
    }
}

/**
 * A source of the given files.
 */
private class CommitMemoryAttachmentSource(
    vararg files: Pair<String, String>,
) : ImportAttachmentSource {
    private val files = files.toMap()

    override suspend fun <T> extract(
        refs: Set<String>,
        sink: ImportAttachmentSink<T>,
    ): Map<String, T> = refs.associateWith { ref ->
        val source = Buffer().apply { writeString(files.getValue(ref)) }
        sink.write(ref, source)
    }
}

private class CommitRecordingPendingUploadCoordinator : PendingUploadCoordinator by FailingPendingUploadCoordinator {
    val staged = mutableListOf<PendingUploadFile>()

    val deleted = mutableListOf<PendingUploadFile>()

    override suspend fun stage(
        target: PendingUploadTarget,
        source: Source,
        fileKey: ByteArray,
    ): PendingUploadFile {
        val content = source.readString()
        return PendingUploadFile(
            ref = PendingUploadRef("/pending/${target.namespace}/${target.fileId}.bin"),
            plainSize = content.length.toLong(),
            encryptedSize = content.length.toLong() + 32L,
        ).also { staged += it }
    }

    override suspend fun delete(
        pendingUpload: PendingUploadFile,
    ) {
        deleted += pendingUpload
    }
}

private class CommitSequentialCryptoGenerator : TestCryptoGenerator() {
    private var next = 0

    override fun uuid(): String = "id-${next++}"

    override fun seed(length: Int): ByteArray = "key-${next++}".encodeToByteArray()
}
