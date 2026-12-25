package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.common.exception.NativeAccountNotSupportedException
import com.artemchep.keyguard.common.exception.NativeItemChangedException
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.io
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DFolder
import com.artemchep.keyguard.common.model.FolderHierarchyMode
import com.artemchep.keyguard.common.model.FolderOwnership2
import com.artemchep.keyguard.common.service.logging.LogLevel
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.usecase.AddFolder
import com.artemchep.keyguard.common.usecase.AddFolderRequest
import com.artemchep.keyguard.common.usecase.RemoveFolderById
import com.artemchep.keyguard.common.usecase.ResolveFolderHierarchyMode
import com.artemchep.keyguard.common.usecase.TrashCipherByFolderId
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipherRepositoryImpl
import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolderRepositoryImpl
import com.artemchep.keyguard.crypto.CryptoGeneratorJvm
import com.artemchep.keyguard.crypto.NativeGpgKeyMetadataResolver
import com.artemchep.keyguard.feature.confirmation.organization.FolderInfo
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestPasswordStrength
import com.artemchep.keyguard.provider.bitwarden.usecase.AddFolderImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.ChangeCipherNameByIdImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.CipherSnapshotLoader
import com.artemchep.keyguard.provider.bitwarden.usecase.FavouriteCipherByIdImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.GetFoldersImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.MoveCipherToFolderByIdImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.RemoveFolderByIdImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.RenameFolderByIdImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.refreshTestCipher
import com.artemchep.keyguard.provider.bitwarden.usecase.util.CipherPart
import com.artemchep.keyguard.provider.bitwarden.usecase.util.CipherParts
import com.artemchep.keyguard.provider.nativeaccount.save.NativeHandBack
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRowKind
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.save.NativeWorkedOut
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Folders of a native account, calls with rows of several accounts, a stale revision, the
 * writers that must refuse a native row, and what a device works out.
 */
@Suppress("TooManyFunctions") // The cases, and how each reads a folder.
class NativeAccountFolderCommandsTest {
    private val harness = NativeCommandsHarness()
    private val account = harness.account
    private val modify = harness.modifyCipherById
    private val addFolder = AddFolderImpl(harness.modifyDatabase, CryptoGeneratorJvm(), harness.nativeSave)
    private val hierarchy = object : ResolveFolderHierarchyMode {
        override fun invoke(accountId: AccountId): IO<FolderHierarchyMode> = io(FolderHierarchyMode.ParentId)
    }

    /** The folder ids [TrashCipherByFolderId] was called with. */
    private val trashedByFolder = mutableListOf<Set<String?>>()
    private val removeFolder = RemoveFolderByIdImpl(
        modifyFolderById = harness.modifyFolderById,
        trashCipherByFolderId = object : TrashCipherByFolderId {
            override fun invoke(folderIds: Set<String?>): IO<Unit> = io(Unit).also { trashedByFolder += folderIds }
        },
    )

    private suspend fun newFolder(name: String): String =
        addFolder(listOf(AddFolderRequest(AccountId(account.accountId), name, hierarchyMode = PARENT_ID)))
            .bind()
            .single()

    @Test
    fun `a folder is made, renamed and deleted alone`() = runBlocking {
        lateinit var folderId: String
        val made = harness.signed { folderId = newFolder("Work") }
        assertEquals(1, made.size)
        assertTrue("/name" in made.single().setPaths)
        assertTrue(made.single().deleted.isEmpty())
        assertEquals("Work", account.database.folderQueries.getByFolderId(folderId).executeAsOne().data_.name)

        val renamed = harness.signed {
            RenameFolderByIdImpl(harness.modifyFolderById)(mapOf(folderId to "Home")).bind()
        }
        renamed.assertParts(setOf("/name"))
        assertEquals("Home", account.database.folderQueries.getByFolderId(folderId).executeAsOne().data_.name)

        val row = harness.add(noteRow("Filed").copy(folderId = folderId))
        assertEquals(folderId, row.folderId)
        val deleted = harness.signed {
            removeFolder(setOf(folderId), RemoveFolderById.OnCiphersConflict.IGNORE).bind()
        }
        deleted.assertParts(emptySet(), setOf("/name"))
        assertNull(account.database.folderQueries.getByFolderId(folderId).executeAsOneOrNull(), "No tombstone.")
        val after = harness.stored(row.cipherId)
        assertNull(after.folderId, "A folder with no name shows as no folder.")
        assertNull(after.deletedDate)
        assertEquals(emptyList(), trashedByFolder)
    }

    @Test
    fun `a folder renamed or deleted on a revision written since writes nothing`() = runBlocking {
        val folderId = newFolder("Work")
        // The screen reads the folder as the app's folders do, with its row's revision.
        val shown = folders().single { it.id == folderId }
        assertEquals(account.database.folderQueries.getByFolderId(folderId).executeAsOne().revision, shown.revision)
        // Another window renames it since.
        RenameFolderByIdImpl(harness.modifyFolderById)(mapOf(folderId to "Home")).bind()
        val reads = mapOf(shown.id to shown.revision)
        val signed = harness.signed {
            assertFailsWith<NativeItemChangedException> {
                RenameFolderByIdImpl(harness.modifyFolderById).withReads(mapOf(folderId to "Office"), reads).bind()
            }
            assertFailsWith<NativeItemChangedException> {
                removeFolder.withReads(setOf(folderId), RemoveFolderById.OnCiphersConflict.IGNORE, reads).bind()
            }
        }
        assertEquals(emptyList(), signed)
        assertEquals("Home", account.database.folderQueries.getByFolderId(folderId).executeAsOne().data_.name)
        // Read again, it is renamed.
        val again = folders().single { it.id == folderId }
        harness.signed {
            RenameFolderByIdImpl(harness.modifyFolderById)
                .withReads(mapOf(folderId to "Office"), mapOf(again.id to again.revision))
                .bind()
        }.assertParts(setOf("/name"))
        Unit
    }

    @Test
    fun `a folder with two names given at the same time is renamed further`() = runBlocking {
        val folder = folderWithTwoNames()
        val renamed = harness.signed {
            RenameFolderByIdImpl(harness.modifyFolderById)
                .withReads(mapOf(folder.id to "Office"), mapOf(folder.id to folder.revision))
                .bind()
        }
        renamed.assertParts(setOf("/name"))
        // One name again, over both.
        assertEquals(2, renamed.single().replaces.size)
        assertEquals("Office", folders().single().name)
    }

    @Test
    fun `a folder with two names given at the same time is deleted, alone or with what is in it`() = runBlocking {
        listOf(
            RemoveFolderById.OnCiphersConflict.IGNORE to emptySet(),
            RemoveFolderById.OnCiphersConflict.TRASH to setOf("/deletedDate"),
        ).forEach { (onConflict, trashed) ->
            val folder = folderWithTwoNames()
            harness.add(noteRow("Filed").copy(folderId = folder.id))
            harness.signed {
                removeFolder.withReads(setOf(folder.id), onConflict, mapOf(folder.id to folder.revision)).bind()
            }.assertParts(trashed, setOf("/name"))
            assertEquals(emptyList(), folders(), "Neither name brings the folder back.")
        }
    }

    /** A folder two devices renamed at the same time, as this one reads it once both names are here. */
    private suspend fun folderWithTwoNames(): DFolder {
        val rename = RenameFolderByIdImpl(harness.modifyFolderById)
        val folderId = newFolder("Work")
        account.backUp()
        val before = harness.entryIds()
        rename(mapOf(folderId to "Home")).bind()
        val first = account.entryBytes(Id.parseHex((harness.entryIds() - before).single()))
        account.restore()
        rename(mapOf(folderId to "House")).bind()
        account.arrive(listOf(first))
        return folders().single { it.id == folderId }
            .also { assertTrue(it.name in setOf("Home", "House"), it.name) }
    }

    /** The folders as the app reads them, through `GetFolders`. */
    private suspend fun folders(): List<DFolder> = coroutineScope {
        val scope = object : WindowCoroutineScope, CoroutineScope by this {}
        val getFolders = GetFoldersImpl(
            logRepository = SilentLog,
            folderRepository = BitwardenFolderRepositoryImpl(harness.manager, Dispatchers.IO),
            windowCoroutineScope = scope,
        )
        getFolders().first().also { scope.coroutineContext.cancelChildren() }
    }

    @Test
    fun `a folder deleted with what is in it is one save`() = runBlocking {
        val folderId = newFolder("Work")
        val first = harness.add(noteRow("First").copy(folderId = folderId))
        val second = harness.add(noteRow("Second").copy(folderId = folderId))
        val other = harness.add(noteRow("Elsewhere"))
        val signed = harness.signed {
            removeFolder(setOf(folderId), RemoveFolderById.OnCiphersConflict.TRASH).bind()
        }
        // One entry for the folder and one for each item, all of one save: one clock.
        assertEquals(3, signed.size)
        assertEquals(1, signed.map { it.time }.toSet().size, "One save signs at one time.")
        signed.assertParts(setOf("/deletedDate"), setOf("/name"))
        assertEquals(emptyList(), trashedByFolder, "Nothing trashes them again.")
        assertNull(account.database.folderQueries.getByFolderId(folderId).executeAsOneOrNull())
        assertNotNull(harness.stored(first.cipherId).deletedDate)
        assertNotNull(harness.stored(second.cipherId).deletedDate)
        assertNull(harness.stored(other.cipherId).deletedDate)
    }

    @Test
    fun `an item is moved into a new folder`() = runBlocking {
        val row = harness.add(noteRow("Note"))
        val signed = harness.signed {
            MoveCipherToFolderByIdImpl(modify, addFolder, hierarchy)(
                setOf(row.cipherId),
                FolderOwnership2(account.accountId, FolderInfo.New("New")),
            ).bind()
        }
        assertEquals(2, signed.size, "The folder, then the item's view.")
        val folders = account.database.folderQueries.getByAccountId(account.accountId).executeAsList()
        val folder = folders.single()
        assertEquals("New", folder.data_.name)
        assertEquals(folder.folderId, harness.stored(row.cipherId).folderId)
        assertTrue(signed.any { it.setPaths == listOf("/folderId") })
    }

    @Test
    fun `a call with a native and a KeePass row writes each its own way`() = runBlocking {
        val native = harness.add(noteRow("Native"))
        val keePass = harness.addKeePass("keepass", noteRow("KeePass"))
        val signed = harness.signed {
            FavouriteCipherByIdImpl(modify)(setOf(native.cipherId, keePass.cipherId), true).bind()
        }
        signed.assertParts(setOf("/favorite"))
        assertEquals(true, harness.stored(native.cipherId).favorite)
        val written = checkNotNull(account.database.cipherQueries.getByCipherId(keePass.cipherId).executeAsOne()).data_
        assertEquals(true, written.favorite)
        assertNotEquals(keePass.revisionDate, written.revisionDate, "Writing the KeePass row updates its revision.")
    }

    @Test
    fun `a stale revision is handed back and nothing of the call is written`() = runBlocking {
        val native = harness.add(noteRow("Native"))
        val keePass = harness.addKeePass("keepass", noteRow("KeePass"))
        val read = account.read(native.cipherId)
        harness.signed { FavouriteCipherByIdImpl(modify)(setOf(native.cipherId), true).bind() }
        val revision = checkNotNull(account.cipher(native.cipherId)).dataRevCounter

        val signed = harness.signed {
            assertFailsWith<NativeItemChangedException> {
                modify(
                    cipherIds = setOf(native.cipherId, keePass.cipherId),
                    parts = CipherParts.Of(CipherPart.Name),
                    reads = mapOf(native.cipherId to read.revision),
                ) { model -> model.copy(data_ = model.data_.copy(name = "Renamed")) }.bind()
            }
        }
        assertEquals(emptyList(), signed)
        assertEquals("Native", harness.stored(native.cipherId).name)
        assertEquals(revision, checkNotNull(account.cipher(native.cipherId)).dataRevCounter)
        val other = account.database.cipherQueries.getByCipherId(keePass.cipherId).executeAsOne()
        assertEquals("KeePass", other.data_.name)
    }

    @Test
    fun `a dialog gives the revision it read, as the row's snapshot carries it`() = runBlocking {
        val row = harness.add(noteRow("Note"))
        val loader = CipherSnapshotLoader(Dispatchers.Unconfined, UploadTestPasswordStrength)
        val read = loader.load(account.database, emptyMap()).snapshotsByCipherId.getValue(row.cipherId).cipher
        assertEquals(checkNotNull(account.cipher(row.cipherId)).dataRevCounter, read.revision)
        val rename = ChangeCipherNameByIdImpl(modify)
        harness.signed { FavouriteCipherByIdImpl(modify)(setOf(row.cipherId), true).bind() }

        val signed = harness.signed {
            assertFailsWith<NativeItemChangedException> {
                rename.withReads(mapOf(row.cipherId to "Renamed"), reads = mapOf(read.id to read.revision)).bind()
            }
        }
        assertEquals(emptyList(), signed)
        assertEquals("Note", harness.stored(row.cipherId).name)
        val fresh = checkNotNull(account.cipher(row.cipherId)).dataRevCounter
        harness.signed {
            rename.withReads(mapOf(row.cipherId to "Renamed"), reads = mapOf(row.cipherId to fresh)).bind()
        }.assertParts(setOf("/name"))
    }

    @Test
    fun `the repository's put refuses a native row`() = runBlocking {
        val row = harness.add(noteRow("Note"))
        val revision = checkNotNull(account.cipher(row.cipherId)).dataRevCounter
        val signed = harness.signed {
            val repository = BitwardenCipherRepositoryImpl(harness.manager, Dispatchers.Unconfined)
            assertFailsWith<NativeAccountNotSupportedException> {
                repository.put(row.copy(name = "Put")).bind()
            }
        }
        assertEquals(emptyList(), signed)
        assertEquals(revision, checkNotNull(account.cipher(row.cipherId)).dataRevCounter)
        assertEquals(1L, account.count("cipher"))
        assertEquals(0L, account.count("folder"))
    }

    @Test
    fun `what a device works out is written without an entry, and dropped where the row moved on`() = runBlocking {
        val key = refreshTestCipher(id = newCipherId())
        val row = harness.add(key.copy(gpgKey = key.gpgKey!!.copy(metadata = null)))
        assertNull(row.gpgKey!!.metadata)
        val revision = checkNotNull(account.cipher(row.cipherId)).dataRevCounter
        val loader = CipherSnapshotLoader(
            dbDispatcher = Dispatchers.Unconfined,
            getPasswordStrength = UploadTestPasswordStrength,
            gpgKeyMetadataResolver = NativeGpgKeyMetadataResolver,
            nativeAccountSave = harness.nativeSave,
        )
        val signed = harness.signed { loader.load(account.database, emptyMap()) }
        assertEquals(emptyList(), signed, "It signs nothing.")
        assertNotNull(harness.stored(row.cipherId).gpgKey!!.metadata)

        // The loader worked from a row that moved on: dropped.
        val moved = checkNotNull(account.cipher(row.cipherId)).dataRevCounter
        assertNotEquals(revision, moved)
        val answer = harness.nativeSave.workedOut(
            account.accountId,
            NativeWorkedOut(row.cipherId, revision, gpgKeyMetadata = null),
        ).bind()
        assertEquals(
            NativeSaveAnswer.HandedBack(listOf(NativeHandBack.RowChanged(NativeRowKind.Cipher, row.cipherId))),
            answer,
        )
        assertEquals(moved, checkNotNull(account.cipher(row.cipherId)).dataRevCounter)
    }

    private companion object {
        val PARENT_ID = FolderHierarchyMode.ParentId
    }

    private object SilentLog : LogRepository {
        override fun post(
            tag: String,
            message: String,
            level: LogLevel,
        ) = Unit

        override suspend fun add(
            tag: String,
            message: String,
            level: LogLevel,
        ) = Unit
    }
}
