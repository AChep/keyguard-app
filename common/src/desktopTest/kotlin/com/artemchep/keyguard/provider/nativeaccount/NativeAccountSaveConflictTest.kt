package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.pass.answerItem
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeHandBack
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRowKind
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * What hands a save back: a row written since it was
 * read, a row that went and came back, a value also there that its writer did not show; and
 * the folders and the person's view, whose rows a pass writes again.
 */
class NativeAccountSaveConflictTest {
    private val account = newTestNativeAccount()

    @Test
    fun `two saves from one read, the second is handed back`() {
        val row = noteRow("Note")
        account.add(row)
        val read = account.read(row.cipherId)
        account.counts(account.save(rename(row, "First"), reads = listOf(read)))
        assertEquals(
            NativeSaveAnswer.HandedBack(listOf(NativeHandBack.RowChanged(NativeRowKind.Cipher, row.cipherId))),
            account.save(rename(row, "Second"), reads = listOf(read)),
        )
        assertEquals("First", checkNotNull(account.cipher(row.cipherId)).data_.name)
    }

    @Test
    fun `a row that went and came back hands an old read back`() {
        val folderId = newCipherId()
        account.saved(NativeChange.NewFolder(folder(folderId, "Work")))
        val read = account.readFolder(folderId)
        account.saved(NativeChange.DeleteFolder(folderId))
        assertNull(account.database.folderQueries.getByFolderId(folderId).executeAsOneOrNull())
        val handedBack = NativeSaveAnswer.HandedBack(listOf(NativeHandBack.RowChanged(NativeRowKind.Folder, folderId)))
        val rename = NativeChange.Folder(folderId, listOf(NativePartChange.Set("/name", text("Gone"))))
        assertEquals(handedBack, account.save(rename, reads = listOf(read)))

        account.saved(NativeChange.NewFolder(folder(folderId, "Back")))
        val back = account.database.folderQueries.getByFolderId(folderId).executeAsOne()
        assertTrue(back.revision > read.revision)
        assertEquals(handedBack, account.save(rename, reads = listOf(read)))
    }

    @Test
    fun `a chain that branches shows a value also there, which a save must have shown`() {
        val row = noteRow("Note")
        account.add(row)
        account.backUp()
        val first = account.counts(account.save(notes(row, "one"))).entries.single()
        val second = account.counts(account.save(notes(row, "two"))).entries.single()
        val lost = listOf(account.entryBytes(first), account.entryBytes(second))

        // The device is put back to a backup from before the two saves, and saves again: its
        // chain branches. Then the two entries come back to it, as a peer would hand them on.
        account.restore()
        val third = account.counts(account.save(notes(row, "three"))).entries.single()
        account.arrive(lost)
        assertEquals("three", checkNotNull(account.cipher(row.cipherId)).data_.notes)
        assertEquals(setOf(second), alsoThere(row))

        assertEquals(
            NativeSaveAnswer.HandedBack(
                listOf(NativeHandBack.AlsoThere(NativeRowKind.Cipher, row.cipherId, listOf("/notes"))),
            ),
            account.save(notes(row, "four")),
        )
        val fourth = account.counts(account.save(notes(row, "four", shown = true))).entries.single()
        assertEquals(setOf(second, third), account.openedWhat(fourth).replaces.toSet())
        assertEquals("four", checkNotNull(account.cipher(row.cipherId)).data_.notes)
        assertEquals(emptySet(), alsoThere(row))
    }

    @Test
    fun `a folder renamed, deleted, back again, and deleted with what is in it`() {
        val folderId = newCipherId()
        account.saved(NativeChange.NewFolder(folder(folderId, "Work")))
        val first = noteRow("First").copy(folderId = folderId)
        val second = noteRow("Second").copy(folderId = folderId)
        account.add(first)
        account.add(second)
        assertEquals(folderId, checkNotNull(account.cipher(first.cipherId)).data_.folderId)

        account.counts(
            account.save(
                NativeChange.Folder(folderId, listOf(NativePartChange.Set("/name", text("Home")))),
                reads = listOf(account.readFolder(folderId)),
            ),
        )
        assertEquals("Home", account.database.folderQueries.getByFolderId(folderId).executeAsOne().data_.name)

        // Its name deleted: the folder's row goes, and the items show no folder.
        val deleted = account.counts(account.save(NativeChange.DeleteFolder(folderId)))
        assertEquals(listOf("/name"), account.openedWhat(deleted.entries.single()).deleted)
        assertNull(account.database.folderQueries.getByFolderId(folderId).executeAsOneOrNull())
        assertNull(checkNotNull(account.cipher(first.cipherId)).data_.folderId)
        assertTrue(first.cipherId in deleted.rows.ciphers, "The items filed in it are written again.")

        // Its name back: they show it again.
        account.saved(NativeChange.NewFolder(folder(folderId, "Back")))
        assertEquals(folderId, checkNotNull(account.cipher(first.cipherId)).data_.folderId)

        // Deleted with what is in it: one save.
        val all = account.counts(account.save(NativeChange.DeleteFolder(folderId, withItems = true)))
        assertEquals(3, all.entries.size)
        listOf(first, second).forEach { row ->
            assertNotNull(checkNotNull(account.cipher(row.cipherId)).data_.deletedDate)
        }
        assertNull(account.database.folderQueries.getByFolderId(folderId).executeAsOneOrNull())
    }

    @Test
    fun `the person's own read off two rows goes to their view`() {
        val row = noteRow("Note")
        account.add(row)
        val before = checkNotNull(account.cipher(row.cipherId)).data_
        val after = before.copy(
            favorite = true,
            ignoredAlerts = mapOf(
                BitwardenCipher.IgnoreAlertType.WEAK_SSH_KEY to
                    BitwardenCipher.IgnoreAlertData(Instant.parse("2026-11-18T00:00:00Z")),
            ),
        )
        val saved = account.counts(account.save(NativeChange.Rows(before, after, setOf("/favorite", "/ignoredAlerts"))))
        val what = account.openedWhat(saved.entries.single())
        val item = ItemIds.item(row.cipherId)!!
        assertEquals(ItemIds(account.primitives).view(account.collection, item), what.item)
        assertEquals(listOf("/favorite", "/ignoredAlerts/weakSshKey"), what.set)
        val shown = checkNotNull(account.cipher(row.cipherId)).data_
        assertEquals(true, shown.favorite)
        assertEquals(after.ignoredAlerts, shown.ignoredAlerts)
    }

    private fun alsoThere(row: BitwardenCipher) = account.database.transactionWithResult {
        val key = ItemKey(account.collection, ItemIds.item(row.cipherId)!!)
        answerItem(account.store(), key).fields.getValue(FieldPath("/notes")).field.alsoThere
    }

    private fun rename(
        row: BitwardenCipher,
        name: String,
    ) = NativeChange.Parts(row.cipherId, listOf(NativePartChange.Set("/name", text(name))))

    private fun notes(
        row: BitwardenCipher,
        notes: String,
        shown: Boolean = false,
    ) = NativeChange.Parts(row.cipherId, listOf(NativePartChange.Set("/notes", text(notes))), shown = shown)

    private fun folder(
        folderId: String,
        name: String,
    ) = BitwardenFolder(
        accountId = "",
        folderId = folderId,
        revisionDate = Instant.fromEpochMilliseconds(0),
        service = BitwardenService(),
        name = name,
    )
}
