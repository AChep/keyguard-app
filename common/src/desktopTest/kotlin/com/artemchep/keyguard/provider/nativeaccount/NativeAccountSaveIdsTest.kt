package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRefusal
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The ids a save is given: one spelling only, never the collection's own
 * item, and a new row that shows once its entries are signed.
 */
class NativeAccountSaveIdsTest {
    private val account = newTestNativeAccount()

    private fun folder(folderId: String) = BitwardenFolder(
        accountId = account.accountId,
        folderId = folderId,
        revisionDate = TEST_NOW,
        service = BitwardenService(),
        name = "Folder",
    )

    @Test
    fun `an id is taken in its lower-case spelling only`() {
        val row = noteRow("Note")
        account.add(row)
        val upper = row.cipherId.uppercase()
        val entries = account.count("nativeEntry")

        // The upper-case spelling of an existing item's id would sign a new item over it.
        assertEquals(
            NativeSaveAnswer.Refused(NativeRefusal.NotAnId, upper),
            account.save(NativeChange.NewItem(noteRow("Over", cipherId = upper))),
        )
        assertEquals(
            NativeSaveAnswer.Refused(NativeRefusal.NotAnId, upper),
            account.save(NativeChange.Parts(upper, listOf(NativePartChange.Set("/name", text("A"))))),
        )
        assertEquals(
            NativeSaveAnswer.Refused(NativeRefusal.NotAnId, upper),
            account.save(NativeChange.Copy(upper, newCipherId())),
        )
        val copy = newCipherId().uppercase()
        assertEquals(
            NativeSaveAnswer.Refused(NativeRefusal.NotAnId, copy),
            account.save(NativeChange.Copy(row.cipherId, copy)),
        )
        val folderId = newCipherId().uppercase()
        assertEquals(
            NativeSaveAnswer.Refused(NativeRefusal.NotAnId, folderId),
            account.save(NativeChange.NewFolder(folder(folderId))),
        )
        val collection = account.collection.toString().uppercase()
        assertEquals(
            NativeSaveAnswer.Refused(NativeRefusal.NotAnId, collection),
            account.save(NativeChange.CollectionName(collection, "Renamed")),
        )
        assertEquals(
            NativeSaveAnswer.Refused(NativeRefusal.NotAnId, collection),
            account.save(NativeChange.NewItem(noteRow("Other"), collection = collection)),
        )
        assertEquals(entries, account.count("nativeEntry"))
        assertEquals("Note", account.cipher(row.cipherId)?.data_?.name)
    }

    @Test
    fun `the id of all zeros is never a new item, a copy or a new folder`() {
        val zeros = ItemIds.text(ItemIds.CollectionItem)
        val row = noteRow("Note")
        account.add(row)
        val name = account.database.collectionQueries.getByCollectionId(account.collection.toString())
            .executeAsOne().data_.name
        val entries = account.count("nativeEntry")

        assertEquals(
            NativeSaveAnswer.Refused(NativeRefusal.NotAnId, zeros),
            account.save(NativeChange.NewItem(noteRow("Renames the collection", cipherId = zeros))),
        )
        assertEquals(
            NativeSaveAnswer.Refused(NativeRefusal.NotAnId, zeros),
            account.save(NativeChange.Copy(row.cipherId, zeros)),
        )
        assertEquals(
            NativeSaveAnswer.Refused(NativeRefusal.NotAnId, zeros),
            account.save(NativeChange.NewFolder(folder(zeros))),
        )
        assertEquals(entries, account.count("nativeEntry"))
        assertEquals(
            name,
            account.database.collectionQueries.getByCollectionId(account.collection.toString())
                .executeAsOne().data_.name,
        )
    }

    @Test
    fun `a new item or a copy with an id deleted for good is refused, and nothing is written`() {
        val gone = noteRow("Gone")
        val source = noteRow("Source")
        account.add(gone)
        account.add(source)
        account.purge(listOf(checkNotNull(ItemIds.item(gone.cipherId))))
        assertNull(account.cipher(gone.cipherId))
        val entries = account.count("nativeEntry")
        val payloads = account.count("nativePayload")

        assertEquals(
            NativeSaveAnswer.Refused(NativeRefusal.RowExists, gone.cipherId),
            account.save(NativeChange.NewItem(noteRow("Back", cipherId = gone.cipherId))),
        )
        assertEquals(
            NativeSaveAnswer.Refused(NativeRefusal.RowExists, gone.cipherId),
            account.save(NativeChange.Copy(source.cipherId, gone.cipherId)),
        )
        assertEquals(entries, account.count("nativeEntry"))
        assertEquals(payloads, account.count("nativePayload"))
        assertNull(account.cipher(gone.cipherId))
    }
}
