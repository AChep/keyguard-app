package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.write.StatementRefusal
import com.artemchep.keyguard.provider.keyguard.session.SerializedTestDatabaseManager
import com.artemchep.keyguard.provider.nativeaccount.host.NativeCollectionDeletePreviewAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostStatements
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeApproval
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeKeyWrapping
import com.artemchep.keyguard.provider.nativeaccount.keys.NoNativeHardwareKey
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeHandBack
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRead
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRefusal
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRowKind
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessions
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Deleting for good: the host's `purge`, signed with the app password
 * outside the lock and made for the state as it is under it; and `collectionDelete`.
 */
class NativeAccountPurgeTest {
    private val account = newTestNativeAccount(password = PASSWORD)
    private val host = NativeHostStatements(
        db = SerializedTestDatabaseManager(account.database),
        crypto = testNativeCrypto,
        wrapping = NativeKeyWrapping(NoNativeHardwareKey()),
        clock = object : Clock {
            override fun now(): Instant = account.now
        },
        blobs = testNativeBlobStore(SerializedTestDatabaseManager(account.database)),
        sessions = NativeSessions(SerializedTestDatabaseManager(account.database), testNativeCrypto, Clock.System),
    )

    @Test
    fun `a purge takes the rows away, and a save to the item writes nothing that shows`() = runBlocking {
        val gone = noteRow("Gone")
        val kept = noteRow("Kept")
        account.add(gone)
        account.add(kept)
        val read = account.read(gone.cipherId)
        val statements = account.count("nativeStatement")

        // A wrong password signs nothing.
        val wrong = host.purge(account.accountId, listOf(read), "wrong").bind()
        assertEquals(NativeHostAnswer.WrongPassword, wrong)
        assertEquals(statements, account.count("nativeStatement"))
        assertNotNull(account.cipher(gone.cipherId))

        assertIs<NativeHostAnswer.Signed>(host.purge(account.accountId, listOf(read), PASSWORD).bind())
        account.checkAgainstRebuild(account.now)
        assertEquals(statements + 1, account.count("nativeStatement"))
        assertNull(account.cipher(gone.cipherId))
        assertEquals("Kept", checkNotNull(account.cipher(kept.cipherId)).data_.name)

        val rename = NativeChange.Parts(gone.cipherId, listOf(NativePartChange.Set("/name", text("Back"))))
        assertEquals(
            NativeSaveAnswer.HandedBack(listOf(NativeHandBack.RowChanged(NativeRowKind.Cipher, gone.cipherId))),
            account.save(rename, reads = listOf(read)),
        )
        assertEquals(NativeSaveAnswer.Refused(NativeRefusal.NoSuchRow, gone.cipherId), account.save(rename))
        assertNull(account.cipher(gone.cipherId))

        // The row the user saw is gone: nothing is signed.
        val again = host.purge(account.accountId, listOf(read), PASSWORD).bind()
        assertEquals(NativeHostAnswer.Changed(listOf(gone.cipherId)), again)
        assertEquals(statements + 1, account.count("nativeStatement"))
    }

    @Test
    fun `a purge of items of two collections signs a statement for each`() = runBlocking {
        val second = account.createCollection()
        val first = noteRow("First")
        val other = noteRow("Other")
        account.counts(account.save(NativeChange.NewItem(first, collection = account.collection.toString())))
        account.counts(account.save(NativeChange.NewItem(other, collection = second.toString())))
        val statements = account.count("nativeStatement")

        val reads = listOf(account.read(first.cipherId), account.read(other.cipherId))
        val answer = host.purge(account.accountId, reads, PASSWORD).bind()
        assertEquals(2, assertIs<NativeHostAnswer.Signed>(answer).statements.size)
        account.checkAgainstRebuild(account.now)
        assertEquals(statements + 2, account.count("nativeStatement"))
        // Each is made once the one before is taken: the second follows the first.
        val numbers = account.store().statements().statements.values.map { it.base.n }
        assertEquals(numbers.size, numbers.toSet().size, "Two statements of one device have one number.")
        assertNull(account.cipher(first.cipherId))
        assertNull(account.cipher(other.cipherId))
    }

    @Test
    fun `a purge names the rows the user saw, and signs nothing where one changed`() = runBlocking {
        val changed = noteRow("Changed")
        val kept = noteRow("Kept")
        account.add(changed)
        account.add(kept)
        val reads = listOf(account.read(changed.cipherId), account.read(kept.cipherId))
        account.saved(NativeChange.Parts(changed.cipherId, listOf(NativePartChange.Set("/name", text("Since")))))
        val statements = account.count("nativeStatement")

        // A row written since the user saw it: nothing is signed, also for the other row.
        assertEquals(
            NativeHostAnswer.Changed(listOf(changed.cipherId)),
            host.purge(account.accountId, reads, PASSWORD).bind(),
        )
        assertEquals(statements, account.count("nativeStatement"))
        assertNotNull(account.cipher(changed.cipherId))
        assertNotNull(account.cipher(kept.cipherId))
        // A spelling of an id that is not the row's names no row the user saw.
        val upper = NativeRead(NativeRowKind.Cipher, kept.cipherId.uppercase(), reads[1].revision)
        assertEquals(
            NativeHostAnswer.Changed(listOf(upper.id)),
            host.purge(account.accountId, listOf(upper), PASSWORD).bind(),
        )

        // A caller that holds no revision: only that the row is there is checked.
        val answer = host.purge(account.accountId, emptyList(), PASSWORD, withoutRevision = listOf(changed.cipherId))
            .bind()
        assertIs<NativeHostAnswer.Signed>(answer)
        account.checkAgainstRebuild(account.now)
        assertNull(account.cipher(changed.cipherId))
        assertEquals(
            NativeHostAnswer.Changed(listOf(changed.cipherId)),
            host.purge(account.accountId, emptyList(), PASSWORD, withoutRevision = listOf(changed.cipherId)).bind(),
        )
    }

    @Test
    fun `the collection's own item is never deleted for good`() = runBlocking {
        val zeros = ItemIds.text(ItemIds.CollectionItem)
        val statements = account.count("nativeStatement")
        assertEquals(
            NativeHostAnswer.Refused(StatementRefusal.CollectionItem),
            host.purge(account.accountId, emptyList(), PASSWORD, withoutRevision = listOf(zeros)).bind(),
        )
        assertEquals(statements, account.count("nativeStatement"))
    }

    @Test
    fun `a collection deleted for good takes its rows away`() = runBlocking {
        val row = noteRow("Note")
        account.add(row)
        val collection = account.collection
        val answer = host.previewDelete(account.accountId, collection).bind()
        val preview = assertIs<NativeCollectionDeletePreviewAnswer.Ready>(answer).preview
        assertEquals(1, preview.items)
        assertEquals(emptyList(), preview.mayKeep)
        val approval = NativeApproval.Password(PASSWORD)
        assertIs<NativeHostAnswer.Signed>(
            host.deleteCollection(account.accountId, collection, preview.mark, approval).bind(),
        )
        account.checkAgainstRebuild(account.now)
        assertNull(account.cipher(row.cipherId))
        assertNull(account.database.collectionQueries.getByCollectionId(collection.toString()).executeAsOneOrNull())
    }

    private companion object {
        const val PASSWORD = "app password"
    }
}
