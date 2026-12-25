package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobIdOf
import com.artemchep.keyguard.provider.nativeaccount.everyRow
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostSigner
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeKeptIds
import com.artemchep.keyguard.provider.nativeaccount.newTestNativeAccount
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountRows
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRefusal
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaver
import com.artemchep.keyguard.provider.nativeaccount.save.NativeWorkedOut
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeFetchRound
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeMailboxFetch
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.TestMail
import com.artemchep.keyguard.provider.nativeaccount.sync.handOverByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.makeItem
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import com.artemchep.keyguard.provider.nativeaccount.testNativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Check kept copies against a rebuild after every operation. Copies keep their own row ids and
 * exclude computed values. A retained payload that has been purged must stay local. Discard only
 * deletes files it frees. Stopped devices refuse saves and incoming updates.
 */
@Suppress("LargeClass", "TooManyFunctions")
class NativeKeptCopyFixesTest {
    /** The cast, settled, with two items in Family that every reader of it shows. */
    private fun castWithItems(): Pair<Cast, List<BitwardenCipher>> {
        val cast = cast()
        val items = listOf(noteRow("Bank", notes = "pin 1234"), noteRow("Mail", notes = "secret"))
        items.forEach { cast.h1.saved(NativeChange.NewItem(it, cast.family.toString())) }
        settleRecorded(cast.devices)
        return cast to items
    }

    private fun Cast.revokeAnn(): Id = h1.hostRemove(RemovalTarget.Revoke(h1.grantOf(family, ann)))

    private fun Cast.revokeAnnOf(collection: Id): Id = h1.hostRemove(RemovalTarget.Revoke(h1.grantOf(collection, ann)))

    private fun itemOf(row: BitwardenCipher): Id = checkNotNull(ItemIds.item(row.cipherId))

    /** A rebuild of [this] device's rows, committed. */
    private fun SyncDevice.rebuildNow() = locked { database ->
        database.transaction { NativeAccountRows(database, store(), primitives).rebuild(now) }
    }.also { checkAgainstRebuild() }

    private fun SyncDevice.statementState(id: Id): String? =
        rows("SELECT state FROM nativeStatement WHERE accountId = ? AND statementId = x'$id'", 1).singleOrNull()

    private fun SyncDevice.workedOut(workedOut: NativeWorkedOut): NativeSaveAnswer =
        locked { NativeSaver(primitives).saveWorkedOut(it, accountId, workedOut) }.also { checkAgainstRebuild() }

    private fun SyncDevice.fetch(mail: TestMail): NativeFetchRound = runBlocking {
        NativeMailboxFetch(manager, primitives, sessions, clock)
            .round(accountId, mail.mailbox, mail.ticket, mail.limits)
    }.also { checkAgainstRebuild() }

    // ---------------------------------------------------------------- 1. a purged payload

    @Test
    fun `a purged item's payload an earlier copy keeps is erased for the collection when a later copy leaves it out`() {
        val (cast, items) = castWithItems()
        val bank = items[0].cipherId
        val entries = cast.a1.entriesOf(cast.family, bank)
        cast.revokeAnn()
        handOver(cast.h1, cast.a1)
        val first = checkNotNull(cast.a1.keptRowOf(cast.family, bank))
        // Access back; Bank deleted for good while Ann reads Family; access lost again.
        cast.h1.hostGrant(cast.family, cast.ann, GrantLevel.Edit)
        handOver(cast.h1, cast.a1)
        cast.h1.purge(listOf(cast.h1.read(bank)))
        handOver(cast.h1, cast.a1)
        assertTrue(cast.a1.payloadsOf(entries).values.all { it.startsWith("held|") }, "Held until the clock.")
        cast.revokeAnn()
        handOver(cast.h1, cast.a1)

        val copies = cast.a1.copiesOf(cast.family)
        assertEquals(2, copies.size)
        assertEquals(1, copies.count { copy -> entries.all { it in copy.payloads } }, "The first copy holds them.")
        assertEquals(1, copies.count { copy -> entries.none { it in copy.payloads } }, "The second does not.")
        // Erased for the collection as read: not held, so not handed on; its bytes stay for the first copy.
        val payloads = cast.a1.payloadsOf(entries)
        assertTrue(payloads.values.all { it.startsWith("erased|") && !it.endsWith("|NULL") }, "$payloads")
        cast.a1.locked {
            val store = cast.a1.store()
            entries.forEach { entry -> assertNull(store.payloadBytes(entry), "$entry is handed on.") }
        }
        assertEquals(first, cast.a1.keptRowOf(cast.family, bank))
    }

    // ---------------------------------------------------------------- 2. the ids of a copy's rows

    @Test
    fun `an item whose id is the one a copy's row had by the public derivation does not displace it`() {
        val (cast, items) = castWithItems()
        cast.revokeAnn()
        handOver(cast.h1, cast.a1)
        val kept = checkNotNull(cast.a1.keptRowOf(cast.family, items[0].cipherId))
        // Anyone who reads Family could work this id out before: H(label, collection ‖ item), cut to 16 bytes.
        val label = "app/kept-copy/item"
        val hash = cast.a1.primitives.hash(label, cast.family.toByteArray() + itemOf(items[0]).toByteArray())
        val aimed = ItemIds.text(Id.of(hash.copyOf(16)))
        cast.h1.hostGrant(cast.family, cast.ann, GrantLevel.Edit)
        cast.h1.saved(NativeChange.NewItem(noteRow("Aimed", cipherId = aimed), cast.family.toString()))
        handOver(cast.h1, cast.a1)

        assertNotEquals(aimed, kept.cipherId)
        assertEquals(kept, cast.a1.keptRowOf(cast.family, items[0].cipherId))
        assertEquals("Aimed", cast.a1.cipher(aimed)?.data_?.name)
    }

    @Test
    fun `a row of an item never replaces a copy's row, and an id an item holds makes the copy's row take the next`() {
        val (cast, items) = castWithItems()
        val (bank, mail) = items.map(::itemOf)
        val ids = cast.a1.keptIds
        cast.h1.hostGrant(cast.work, cast.ann, GrantLevel.Edit)
        // An item of Work, which Ann goes on reading, has the id Mail's row would take first.
        val held = ids.item(cast.family, mail, attempt = 0)
        cast.h1.saved(NativeChange.NewItem(noteRow("Early", cipherId = held), cast.work.toString()))
        handOver(cast.h1, cast.a1)
        val mailRow = cast.a1.readRows(cast.family).getValue(items[1].cipherId)
        cast.revokeAnn()
        handOver(cast.h1, cast.a1)
        assertEquals(ids.item(cast.family, bank, attempt = 0), cast.a1.keptRowId(cast.family, bank))
        assertEquals(ids.item(cast.family, mail, attempt = 1), cast.a1.keptRowId(cast.family, mail), "the next id")
        assertEquals("Early", cast.a1.cipher(held)?.data_?.name)
        cast.a1.assertKeptAs(cast.family, mailRow, cast.a1.keptRowOf(cast.family, items[1].cipherId))

        // An item that comes later with the id of Bank's row gets no row: the copy's stays.
        val bankRow = checkNotNull(cast.a1.keptRowOf(cast.family, items[0].cipherId))
        val late = ids.item(cast.family, bank, attempt = 0)
        cast.h1.saved(NativeChange.NewItem(noteRow("Late", cipherId = late), cast.work.toString()))
        handOver(cast.h1, cast.a1)
        assertEquals(bankRow, cast.a1.cipher(late)?.data_)
        assertEquals("Early", cast.a1.cipher(held)?.data_?.name)
    }

    @Test
    fun `two copies' rows that would have one id each get one of their own`() {
        val (cast, items) = castWithItems()
        val bank = itemOf(items[0])
        val ids = cast.a1.keptIds
        val wiki = noteRow("Wiki", notes = "w")
        cast.h1.hostGrant(cast.work, cast.ann, GrantLevel.View)
        cast.h1.saved(NativeChange.NewItem(wiki, cast.work.toString()))
        handOver(cast.h1, cast.a1)
        // Work's copy first; its row of Wiki has the id Bank's row would take first, as if their ids met.
        cast.revokeAnnOf(cast.work)
        handOver(cast.h1, cast.a1)
        val meeting = ids.item(cast.family, bank, attempt = 0)
        val before = checkNotNull(cast.a1.keptRowId(cast.work, itemOf(wiki)))
        cast.a1.locked { database ->
            database.transaction {
                cast.a1.driver.execute(
                    null,
                    "UPDATE nativeCopyRow SET rowId = '$meeting' " +
                        "WHERE accountId = '${cast.a1.accountId}' AND rowId = '$before'",
                    0,
                )
                NativeAccountRows(database, cast.a1.store(), cast.a1.primitives).rebuild(cast.a1.now)
            }
        }
        cast.a1.checkAgainstRebuild()
        assertEquals(meeting, cast.a1.keptRowId(cast.work, itemOf(wiki)))
        val wikiRow = checkNotNull(cast.a1.cipher(meeting)).data_
        assertEquals("Wiki", wikiRow.name)

        cast.revokeAnn()
        handOver(cast.h1, cast.a1)
        assertEquals(ids.item(cast.family, bank, attempt = 1), cast.a1.keptRowId(cast.family, bank))
        assertEquals(meeting, cast.a1.keptRowId(cast.work, itemOf(wiki)))
        assertEquals(wikiRow, cast.a1.cipher(meeting)?.data_)
        assertEquals("Bank", cast.a1.keptRowOf(cast.family, items[0].cipherId)?.name)
    }

    @Test
    fun `an id a row of another account holds makes the copy's row take the next, and the statement is stored`() {
        val (cast, items) = castWithItems()
        val bank = itemOf(items[0])
        val ids = cast.a1.keptIds
        val collectionId = ids.collection(cast.family, attempt = 0)
        val bankId = ids.item(cast.family, bank, attempt = 0)
        // Another account of Ann's vault has a collection and an item of those ids.
        val other = "another account"
        val family = checkNotNull(cast.a1.collectionRow(cast.family.toString()))
        val bankRow = checkNotNull(cast.a1.cipher(items[0].cipherId)).data_
        cast.a1.locked { database ->
            database.accountQueries.insert(accountId = other, data = cast.a1.token.copy(id = other))
            val collection = family.copy(accountId = other, collectionId = collectionId, name = "Theirs")
            database.collectionQueries.insertWithRevision(
                data = collection,
                revision = 0,
                accountId = other,
                collectionId = collectionId,
            )
            val cipher = bankRow.copy(accountId = other, cipherId = bankId, name = "Theirs")
            database.cipherQueries.insertWithRevision(
                folderId = null,
                data = cipher,
                updatedAt = cipher.revisionDate,
                revision = 0,
                accountId = other,
                cipherId = bankId,
            )
        }
        val revoke = cast.revokeAnn()
        handOver(cast.h1, cast.a1)

        assertEquals("held", cast.a1.statementState(revoke))
        assertEquals(ids.collection(cast.family, attempt = 1), cast.a1.keptCollectionId(cast.family))
        assertEquals(ids.item(cast.family, bank, attempt = 1), cast.a1.keptRowId(cast.family, bank))
        assertEquals("Bank", cast.a1.keptRowOf(cast.family, items[0].cipherId)?.name)
        cast.a1.locked { database ->
            val collection = database.collectionQueries.getByCollectionId(collectionId).executeAsOne()
            assertEquals(other to "Theirs", collection.accountId to collection.data_.name)
            val cipher = database.cipherQueries.getByCipherId(bankId).executeAsOne()
            assertEquals(other to "Theirs", cipher.accountId to cipher.data_.name)
        }
    }

    @Test
    fun `a copy's rows have the same ids by a pass, by a rebuild, and after a restart`() {
        val (cast, items) = castWithItems()
        cast.revokeAnn()
        handOver(cast.h1, cast.a1)
        val ids = cast.a1.keptIds
        val keys = listOf<Id?>(null) + items.map(::itemOf)
        val expected = keys.associateWith { item ->
            if (item == null) ids.collection(cast.family) else ids.item(cast.family, item)
        }
        val actual = { keys.associateWith { cast.a1.keptRowId(cast.family, it) } }
        assertEquals(expected, actual())
        // A pass writes a copy's row again for a mark.
        val bankId = checkNotNull(expected[itemOf(items[0])])
        cast.a1.saved(NativeChange.View(bankId, listOf(NativePartChange.Set("/favorite", "true", whole = true))))
        assertEquals(true, cast.a1.cipher(bankId)?.data_?.favorite)
        assertEquals(expected, actual())
        // A rebuild, and a restart: worked out again from the token, the same ids.
        cast.a1.rebuildNow()
        cast.a1.restart()
        cast.a1.rebuildNow()
        assertEquals(expected, actual())
        val again = NativeKeptIds.of(cast.a1.primitives, cast.a1.token)
        assertEquals(expected[null], again.collection(cast.family))
        assertEquals(bankId, again.item(cast.family, itemOf(items[0])))
        // Another device of the same person works out other ids.
        assertNotEquals(bankId, cast.a2.keptIds.item(cast.family, itemOf(items[0])))
    }

    // ---------------------------------------------------------------- 4. saves

    @Test
    fun `worked-out values go into no copy's row, and a stopped device refuses them and an empty save`() {
        val (cast, items) = castWithItems()
        cast.revokeAnn()
        handOver(cast.h1, cast.a1)
        val keptId = checkNotNull(cast.a1.keptRowId(cast.family, itemOf(items[0])))
        val before = checkNotNull(cast.a1.cipher(keptId))
        val onCopy = cast.a1.workedOut(NativeWorkedOut(keptId, before.dataRevCounter))
        assertEquals(NativeRefusal.NoEdit, assertIs<NativeSaveAnswer.Refused>(onCopy).reason)
        assertEquals(before, cast.a1.cipher(keptId))

        // Ann removes her second device from her first; the second hears of it, and stops.
        assertIs<NativeHostAnswer.Signed>(runBlocking { cast.a1.removeDevice(cast.a2.device) })
        byMailbox(cast.a1, cast.a2)
        val row = checkNotNull(cast.a2.keptRows(cast.family).values.firstOrNull())
        val revision = checkNotNull(cast.a2.cipher(row.cipherId)).dataRevCounter
        val stopped = cast.a2.workedOut(NativeWorkedOut(row.cipherId, revision))
        assertEquals(NativeRefusal.Stopped, assertIs<NativeSaveAnswer.Refused>(stopped).reason)
        val empty = cast.a2.save()
        assertEquals(NativeRefusal.Stopped, assertIs<NativeSaveAnswer.Refused>(empty).reason)
        assertEquals(revision, cast.a2.cipher(row.cipherId)?.dataRevCounter)
    }

    // ---------------------------------------------------------------- 5. discarding and files

    @Test
    fun `a file of a discarded copy open then is gone once closed and the app is back, and nothing else is swept`() {
        val cast = cast()
        val bytes = kotlin.random.Random(9).nextBytes(2_500)
        val row = cast.h1.addItemWithFiles("Doc", cast.family, "c.bin" to bytes)
        settleRecorded(cast.devices)
        cast.revokeAnn()
        handOver(cast.h1, cast.a1)
        val kept = assertNotNull(cast.a1.keptRowOf(cast.family, row.cipherId))
        val attachment = kept.attachments.single() as BitwardenCipher.Attachment.Remote
        val blob = assertNotNull(nativeBlobIdOf(attachment.url))
        val file = filesOf(cast.a1).single { it.fileName.toString() == blob.toString() }
        // A file nothing lists, which a sweep would delete: discarding leaves it.
        val stray = file.resolveSibling(Id.of(ByteArray(32) { 7 }).toString())
        Files.write(stray, byteArrayOf(1, 2, 3))
        val key = kotlin.io.encoding.Base64.decode(checkNotNull(attachment.keyBase64))
        val open = runBlocking { cast.a1.blobs.open(cast.a1.accountId, blob, key) }

        assertTrue(cast.a1.discardCopy(cast.family))
        assertTrue(Files.exists(file), "An open file is not deleted.")
        assertTrue(Files.exists(stray), "Discarding sweeps nothing.")
        val cleanup = "SELECT kind, target FROM nativeCleanup WHERE accountId = ?"
        assertEquals(listOf("blob|$blob"), cast.a1.rows(cleanup, 2))
        assertEquals(0, cast.a1.rows("SELECT count(*) FROM nativeBlob WHERE accountId = ?", 1).single().toInt())

        open.close()
        cast.a1.restart()
        runBlocking { cast.a1.blobs.sweep(cast.a1.accountId) }
        assertFalse(Files.exists(file))
        assertEquals(emptyList(), cast.a1.rows(cleanup, 2))
    }

    @Test
    fun `discarding one collection's copy keeps the copies the same loss fixed of other collections`() {
        val (cast, items) = castWithItems()
        cast.h1.hostGrant(cast.work, cast.ann, GrantLevel.View)
        cast.h1.saved(NativeChange.NewItem(noteRow("Wiki", notes = "w"), cast.work.toString()))
        settleRecorded(cast.devices)
        assertIs<NativeHostAnswer.Signed>(runBlocking { cast.a1.removeDevice(cast.a2.device) })
        byMailbox(cast.a1, cast.a2)
        assertEquals(2, cast.a2.copyCount())
        val work = cast.a2.copiesOf(cast.work)
        val workRows = cast.a2.keptRows(cast.work)
        val statements = "SELECT hex(loss), hex(statementId) FROM nativeCopyStatement WHERE accountId = ? ORDER BY 1, 2"
        val bytes = "SELECT hex(statementId), length(bytes) FROM nativeCopyBytes WHERE accountId = ? ORDER BY 1"
        val shared = cast.a2.rows(statements, 2) to cast.a2.rows(bytes, 2)

        assertTrue(cast.a2.discardCopy(cast.family))
        assertEquals(emptyMap(), cast.a2.keptRows(cast.family))
        assertEquals(1, cast.a2.copyCount())
        assertEquals(work, cast.a2.copiesOf(cast.work))
        assertEquals(workRows, cast.a2.keptRows(cast.work))
        assertEquals(shared, cast.a2.rows(statements, 2) to cast.a2.rows(bytes, 2), "The loss's statements stay.")

        assertTrue(cast.a2.discardCopy(cast.work))
        val tables = listOf("nativeCopy", "nativeCopyStatement", "nativeCopyBytes") +
            listOf("nativeCopyEntry", "nativeCopyBlob", "nativeCopyRow")
        tables
            .forEach { table ->
                assertEquals("0", cast.a2.rows("SELECT count(*) FROM $table WHERE accountId = ?", 1).single(), table)
            }
    }

    // ---------------------------------------------------------------- 6. a stopped device takes nothing

    /** The host cuts Ben's device and then grants Ben Work: the two statements, as bytes, in that order. */
    private fun Cast.cutThenGrant(): Triple<Id, Id, List<PublicBytes>> {
        val cut = h1.hostRemove(RemovalTarget.DeviceCut(b1.device))
        val grant = h1.hostGrant(work, ben, GrantLevel.View)
        val bytes = h1.locked {
            val store = h1.store()
            listOf(cut, grant).map { PublicBytes(checkNotNull(store.statementBytes(it))) }
        }
        return Triple(cut, grant, bytes)
    }

    @Test
    fun `a stopped device takes nothing from its mailbox, nor the rest of the item that stopped it`() {
        val cast = cast()
        settleRecorded(cast.devices)
        val (cut, grant, bytes) = cast.cutThenGrant()
        val mail = TestMail()
        mail.put(cast.h1, cast.b1, listOf(makeItem(cast.h1, cast.b1, Bundle(statements = bytes))))

        assertEquals(1, cast.b1.fetch(mail).taken)
        assertEquals("held", cast.b1.statementState(cut))
        assertNull(cast.b1.statementState(grant), "The rest of the item is not taken.")
        assertEquals(1, cast.b1.copyCount())

        // A later item: nothing of it is taken, and it is deleted unread.
        mail.put(cast.h1, cast.b1, listOf(makeItem(cast.h1, cast.b1, Bundle(statements = listOf(bytes[1])))))
        val state = cast.b1.stateNumber()
        val round = cast.b1.fetch(mail)
        assertEquals(0 to 1, round.taken to round.deleted)
        assertNull(cast.b1.statementState(grant))
        assertEquals(state, cast.b1.stateNumber())
        assertEquals(0, mail.slot(cast.h1, cast.b1).size)
    }

    @Test
    fun `a stopped device takes nothing of a session's bundle, nor the rest of the bundle that stopped it`() {
        val cast = cast()
        settleRecorded(cast.devices)
        val (cut, grant, bytes) = cast.cutThenGrant()

        takeByHand(cast.b1, cast.h1, Bundle(statements = bytes))
        assertEquals("held", cast.b1.statementState(cut))
        assertNull(cast.b1.statementState(grant), "The rest of the bundle is not taken.")

        val state = cast.b1.stateNumber()
        val later = takeByHand(cast.b1, cast.h1, Bundle(statements = listOf(bytes[1])))
        assertFalse(later.changed)
        assertNull(cast.b1.statementState(grant))
        assertEquals(state, cast.b1.stateNumber())
    }

    // ---------------------------------------------------------------- rollback and copy isolation

    @Test
    fun `a rollback after a copy was fixed leaves nothing of it`() {
        val account = newTestNativeAccount()
        val gone = noteRow("Gone", notes = "deleted for good")
        account.saved(NativeChange.NewItem(noteRow("Kept", notes = "kept")), NativeChange.NewItem(gone))
        val item = checkNotNull(ItemIds.item(gone.cipherId))
        account.purge(listOf(item))
        val goneRows = "SELECT state, length(bytes) FROM nativePayload WHERE accountId = ? AND entryId IN " +
            "(SELECT entryId FROM nativeEntry WHERE item = x'$item')"
        assertTrue(account.rows(goneRows, 2).all { it.startsWith("held|") }, "Held until the clock.")
        val before = everyRow(account.driver)
        account.database.transaction {
            val answer = NativeHostSigner(testNativeCrypto).removeDevice(
                database = account.database,
                accountId = account.accountId,
                device = Id.parseHex(checkNotNull(account.token.device)),
                lost = false,
                seed = account.draft.secrets.personSigningSeed.copyOf(),
                now = account.now,
            )
            assertIs<NativeHostAnswer.Signed>(answer, "$answer")
            // Fixed in this transaction: the copy, its rows, and the purged item's bytes gone.
            assertEquals(1L, account.count("nativeCopy"))
            assertTrue(account.count("nativeCopyRow") > 0)
            assertTrue(account.rows(goneRows, 2).all { it == "erased|NULL" }, "${account.rows(goneRows, 2)}")
            rollback()
        }
        assertEquals(before, everyRow(account.driver))
        account.checkAgainstRebuild(account.now)
    }

    @Test
    fun `an arrival in which access is lost and comes back, with entries of the collection, fixes a copy of none`() {
        val (cast, items) = castWithItems()
        val bank = items[0].cipherId
        val entries = cast.a1.entriesOf(cast.family, bank)
        // Bank deleted for good while Ann reads Family.
        val purge = assertIs<NativeHostAnswer.Signed>(cast.h1.purge(listOf(cast.h1.read(bank)))).statements.single()
        handOver(cast.h1, cast.a1)
        // In one arrival: the last grant revoked, a new grant, and a new item of Family.
        val revoke = cast.revokeAnn()
        val grant = cast.h1.hostGrant(cast.family, cast.ann, GrantLevel.Edit)
        val later = noteRow("Later", notes = "new")
        cast.h1.saved(NativeChange.NewItem(later, cast.family.toString()))
        val bundles = handOverByHand(cast.h1, cast.a1).bundles
        assertEquals(1, bundles.size, "One arrival.")
        assertTrue(cast.a1.statementsIn(bundles.single()).containsAll(listOf(revoke, grant)))
        assertTrue(bundles.single().entries.isNotEmpty())
        takeByHand(cast.a1, cast.h1, bundles.single())

        val copy = cast.a1.copiesOf(cast.family).single()
        assertTrue(purge in copy.statements && revoke in copy.statements && grant !in copy.statements)
        assertNull(cast.a1.keptRowOf(cast.family, bank), "Deleted for good before the loss.")
        assertNotNull(cast.a1.keptRowOf(cast.family, items[1].cipherId))
        assertNull(cast.a1.keptRowOf(cast.family, later.cipherId), "The copy holds nothing taken after the loss.")
        assertEquals("Later", cast.a1.cipher(later.cipherId)?.data_?.name)
        // Purged before the loss, read again by the end of the arrival: held for that reading.
        assertTrue(cast.a1.payloadsOf(entries).values.all { it.startsWith("held|") }, "${cast.a1.payloadsOf(entries)}")
    }

    @Test
    fun `a statement a later statement of the same arrival drops is read back in the copy`() {
        val (cast, _) = castWithItems()
        // Ben adds a device that Ann hears of and the host does not: its `deviceAdd` is Ben's.
        val b2 = pairDevice(cast.b1, "B2")
        handOver(cast.b1, cast.a1)
        assertEquals("held", cast.a1.statementState(b2.device))
        // In one arrival: Ann's last grant revoked, then Ben removed, which makes that `deviceAdd` void.
        val revoke = cast.revokeAnn()
        val remove = cast.h1.hostRemove(RemovalTarget.PersonRemove(cast.ben))
        val bundles = handOverByHand(cast.h1, cast.a1).bundles
        assertTrue(cast.a1.statementsIn(bundles.first()).containsAll(listOf(revoke, remove)), "One arrival holds both.")
        bundles.forEach { takeByHand(cast.a1, cast.h1, it) }

        val copy = cast.a1.copiesOf(cast.family).single()
        assertTrue(remove !in copy.statements)
        // What the personRemove dropped: held at the loss, its bytes gone from the statements now.
        val dropped = copy.statements.keys.filter { id ->
            cast.a1.rows("SELECT length(bytes) FROM nativeStatement WHERE accountId = ? AND statementId = x'$id'", 1)
                .singleOrNull() == "NULL"
        }
        assertTrue(b2.device in dropped, "$dropped")
        dropped.forEach { id ->
            val sql = "SELECT length(bytes) FROM nativeCopyBytes WHERE accountId = ? AND statementId = x'$id'"
            val stored = cast.a1.rows(sql, 1)
            assertTrue(stored.single().toInt() > 0, "$id")
        }
        cast.a1.restart()
        cast.a1.rebuildNow()
        assertEquals(copy, cast.a1.copiesOf(cast.family).single())
    }

    @Test
    fun `a header whose signature is checked after the loss leaves the copy as it was fixed`() {
        val (cast, items) = castWithItems()
        val entry = cast.a1.entriesOf(cast.family, items[1].cipherId).first()
        // Its signature not checked yet, as where the key was not there when it came.
        cast.a1.locked { database ->
            database.transaction {
                cast.a1.driver.execute(
                    null,
                    "UPDATE nativeEntry SET signed = NULL " +
                        "WHERE accountId = '${cast.a1.accountId}' AND entryId = x'$entry'",
                    0,
                )
                NativeAccountRows(database, cast.a1.store(), cast.a1.primitives).rebuild(cast.a1.now)
            }
        }
        cast.a1.checkAgainstRebuild()
        cast.revokeAnn()
        handOver(cast.h1, cast.a1)
        val signed = "SELECT signed FROM nativeCopyEntry WHERE accountId = ? AND entryId = x'$entry'"
        assertEquals(listOf("0"), cast.a1.rows(signed, 1))
        // The same arrival checked it once its key was there, after the copy was fixed: the copy
        // reads it as it was then.
        val live = "SELECT signed FROM nativeEntry WHERE accountId = ? AND entryId = x'$entry'"
        assertEquals(listOf("1"), cast.a1.rows(live, 1), "Checked now.")
        val copies = cast.a1.copiesOf(cast.family)
        assertFalse(copies.single().headers.getValue(entry).signed, "The copy reads it unchecked.")
        val rows = cast.a1.keptRows(cast.family)

        cast.a1.locked { database ->
            database.transaction {
                val store = cast.a1.store()
                store.checkUncheckedSignatures()
                NativeAccountRows(database, store, cast.a1.primitives).rebuild(cast.a1.now)
            }
        }
        cast.a1.checkAgainstRebuild()
        assertEquals(copies, cast.a1.copiesOf(cast.family))
        assertEquals(rows, cast.a1.keptRows(cast.family))
        assertEquals(listOf("0"), cast.a1.rows(signed, 1))
    }

    @Test
    fun excludedFieldStaysReadOnlyAcrossRegrantAndRepeatedLossUntilDiscard() {
        val (cast, items) = castWithItems()
        val id = items.first().cipherId
        val device = cast.a1
        val review = testNativeAccountSave(device.manager).review
        val original = device.entriesOf(cast.family, id)
        device.saved(NativeChange.Parts(id, listOf(NativePartChange.Set("/notes", text("Offline")))))
        val edit = (device.entriesOf(cast.family, id) - original).single()
        cast.revokeAnn()
        handOver(cast.h1, device)
        fun excluded() = runBlocking { review.excluded(device.accountId, cast.family) }
        val change = excluded().single { it.entry == edit }
        assertEquals(listOf("/notes"), change.paths.map { it.value })
        cast.h1.hostGrant(cast.family, cast.ann, GrantLevel.Edit)
        handOver(cast.h1, device)
        assertEquals("pin 1234", assertNotNull(device.cipher(id)).data_.notes)
        assertEquals(change, excluded().single { it.entry == edit })
        cast.revokeAnn()
        handOver(cast.h1, device)
        assertEquals(change, excluded().single { it.entry == edit })
        fun values() = runBlocking { review.values(device.accountId, cast.family, change) }
        assertEquals(text("Offline"), values().values.single())
        assertTrue(device.discardCopy(cast.family))
        assertTrue(excluded().isEmpty())
        assertTrue(values().isEmpty())
    }

    @Test
    fun excludedOfflineItemCanBeReviewedWithoutALiveRowAfterRestart() {
        val cast = cast()
        settleRecorded(cast.devices)
        // Written while the host's devices do not hear of it: the revoke's cut-off leaves it out.
        val outside = noteRow("Outside", notes = "left out")
        cast.a1.saved(NativeChange.NewItem(outside, cast.family.toString()))
        val left = cast.a1.entriesOf(cast.family, outside.cipherId)
        assertTrue(left.isNotEmpty())
        cast.revokeAnn()
        handOver(cast.h1, cast.a1)
        cast.a1.restart()
        cast.a1.rebuildNow()

        val merged = cast.a1.mergedOf(cast.family)
        assertEquals(left, merged.beside.values.flatMap { it.ownLeftOut }.toSet() intersect left)
        val values = cast.a1.locked {
            val store = cast.a1.store()
            left.flatMap { store.keptPayloadValues(it, cast.family).orEmpty() }
        }
        assertTrue(values.any { it.path == "/name" && it.value == text("Outside") }, "$values")
        assertTrue(values.any { it.path == "/notes" && it.value == text("left out") }, "$values")
        // The rows show current values only: an item whose every value is one a cut-off left out has none.
        assertNull(cast.a1.keptRowOf(cast.family, outside.cipherId))
        val review = testNativeAccountSave(cast.a1.manager).review
        runBlocking {
            val changes = review.excluded(cast.a1.accountId, cast.family)
            assertEquals(left, changes.map { it.entry }.toSet() intersect left)
            val fields = changes.filter { it.entry in left }.flatMap {
                review.values(cast.a1.accountId, cast.family, it).entries
            }.associate { it.key.value to it.value }
            assertEquals(text("Outside"), fields["/name"])
            assertEquals(text("left out"), fields["/notes"])
            assertNull(cast.a1.keptRowOf(cast.family, outside.cipherId))
        }
    }

    private fun filesOf(device: SyncDevice): List<Path> = Files.walk(device.blobRoot).use { paths ->
        paths.filter { Files.isRegularFile(it) }.toList()
    }
}
