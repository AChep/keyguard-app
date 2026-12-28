package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.common.usecase.CipherSnapshot
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestPasswordStrength
import com.artemchep.keyguard.provider.bitwarden.usecase.CipherSnapshotLoader
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobIdOf
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.loginRow
import com.artemchep.keyguard.provider.nativeaccount.newCipherId
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRefusal
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.store.NativeBlobState
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.handOverByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.laterBuildSettings
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import com.artemchep.keyguard.provider.nativeaccount.text
import com.artemchep.keyguard.util.io.toKotlinxIoPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.io.buffered
import kotlinx.io.readByteArray
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days

/**
 * Kept copies in the app, on the cast of a host with two devices and three guests with four: each
 * loss fixes a copy, in the transaction that took the statement, on each device of the person; its
 * rows hold what the collection's rows held, read-only, with ids of their own; nothing taken
 * afterwards changes them; the clock erases nothing of them; discarding removes them and what only
 * they held. Every step is compared with a rebuild of what the device holds.
 */
@Suppress("LargeClass", "TooManyFunctions") // One test for each thing a kept copy must leave true.
class NativeKeptCopyTest {
    @Test
    fun `a viewer can distinguish a kept login from the live login after a new grant and restart`() {
        val cast = cast()
        val host = cast.h1
        val viewer = cast.b1
        val item = loginRow("Bank", password = "before")
        host.saved(NativeChange.NewItem(item, cast.family.toString()))
        settleRecorded(cast.devices)
        val loader = CipherSnapshotLoader(Dispatchers.Unconfined, UploadTestPasswordStrength)
        fun snapshots(previous: Map<String, CipherSnapshot> = emptyMap()) =
            viewer.locked { db -> runBlocking { loader.load(db, previous).snapshotsByCipherId } }
        val before = snapshots()
        host.hostRemove(RemovalTarget.Revoke(host.grantOf(cast.family, cast.ben)))
        handOver(host, viewer)
        val kept = assertNotNull(viewer.keptRowOf(cast.family, item.cipherId))
        val revoked = snapshots(before)
        assertTrue(revoked.getValue(kept.cipherId).cipher.isKeptCopy)
        val change = NativePartChange.Set("/login/password", text("after"))
        host.saved(NativeChange.Parts(item.cipherId, listOf(change)))
        host.hostGrant(cast.family, cast.ben, GrantLevel.View)
        handOver(host, viewer)
        val regranted = snapshots(revoked)
        viewer.restart()
        for (rows in listOf(regranted, snapshots())) {
            val copy = rows.getValue(kept.cipherId).cipher
            val live = rows.getValue(item.cipherId).cipher
            assertEquals(live.name, copy.name)
            assertEquals("before", copy.login?.password)
            assertEquals("after", live.login?.password)
            assertTrue(copy.isKeptCopy)
            assertFalse(live.isKeptCopy)
        }
    }

    /** The cast, settled, with two items in Family that every reader of it shows. */
    private fun castWithItems(): Pair<Cast, List<BitwardenCipher>> {
        val cast = cast()
        val items = listOf(noteRow("Bank", notes = "pin 1234"), noteRow("Mail", notes = "secret"))
        items.forEach { cast.h1.saved(NativeChange.NewItem(it, cast.family.toString())) }
        settleRecorded(cast.devices)
        return cast to items
    }

    private fun Cast.revokeAnn(): Id = h1.hostRemove(RemovalTarget.Revoke(h1.grantOf(family, ann)))

    private fun SyncDevice.check() = checkAgainstRebuild()

    private fun SyncDevice.assertKept(
        collection: Id,
        original: BitwardenCipher,
    ) = assertKeptAs(collection, original, keptRowOf(collection, original.cipherId))

    private fun SyncDevice.count(sql: String): Int = rows(sql, 1).single().toInt()

    private fun whole(
        path: String,
        json: String,
    ) = NativePartChange.Set(path, json, whole = true)

    @Test
    fun `a revoke of the last grant and a new grant in one arrival fix a copy, and the collection is read again`() {
        val (cast, items) = castWithItems()
        val before = cast.a1.readRows(cast.family)
        assertEquals(items.size, before.size)
        val revoke = cast.revokeAnn()
        val grant = cast.h1.hostGrant(cast.family, cast.ann, GrantLevel.Edit)

        val bundles = handOverByHand(cast.h1, cast.a1).bundles
        assertTrue(cast.a1.statementsIn(bundles.first()).containsAll(listOf(revoke, grant)), "One arrival holds both.")
        bundles.forEach { takeByHand(cast.a1, cast.h1, it) }
        cast.a1.check()

        assertEquals(1, cast.a1.copyCount())
        val copy = cast.a1.copiesOf(cast.family).single()
        assertTrue(revoke in copy.statements && grant !in copy.statements, "The copy is fixed at the revoke.")
        // Both show, each with ids of its own.
        assertEquals(before.keys, cast.a1.readRows(cast.family).keys)
        val kept = cast.a1.keptRows(cast.family)
        assertEquals(items.size, kept.size)
        assertTrue(kept.keys.none { it in before.keys })
        before.values.forEach { cast.a1.assertKept(cast.family, it) }
        val collection = assertNotNull(cast.a1.collectionRow(checkNotNull(cast.a1.keptCollectionId(cast.family))))
        assertEquals("Family", collection.name)
        assertTrue(collection.readOnly)
        assertEquals(false, cast.a1.collectionRow(cast.family.toString())?.readOnly)
    }

    @Test
    fun `a revoke and then a purge in one arrival fix a copy with the purged item as it was held at the loss`() {
        val (cast, items) = castWithItems()
        val bank = cast.a1.readRows(cast.family).getValue(items[0].cipherId)
        val entries = cast.a1.entriesOf(cast.family, items[0].cipherId)
        val revoke = cast.revokeAnn()
        val purged = cast.h1.purge(listOf(cast.h1.read(items[0].cipherId)))
        val purge = assertIs<NativeHostAnswer.Signed>(purged).statements.single()

        val bundles = handOverByHand(cast.h1, cast.a1).bundles
        val first = cast.a1.statementsIn(bundles.first())
        assertTrue(first.containsAll(listOf(revoke, purge)), "One arrival holds both: $first")
        bundles.forEach { takeByHand(cast.a1, cast.h1, it) }
        cast.a1.check()

        // The purge was taken, after the revoke: the copy has the item as it was held at the loss.
        val held = "SELECT state FROM nativeStatement WHERE accountId = ? AND statementId = x'$purge'"
        assertEquals(listOf("held"), cast.a1.rows(held, 1))
        val copy = cast.a1.copiesOf(cast.family).single()
        assertTrue(revoke in copy.statements && purge !in copy.statements)
        assertTrue(copy.payloads.containsAll(entries), "The copy holds the item's payloads.")
        cast.a1.assertKept(cast.family, bank)
        assertEquals(emptyMap(), cast.a1.readRows(cast.family))
        assertTrue(cast.a1.payloadsOf(entries).values.all { it.startsWith("held|") })
    }

    @Test
    fun `a revoke of the last grant fixes a copy on each device of the person, and one of two grants none`() {
        val (cast, _) = castWithItems()
        // A second grant to Ben on Family: a revoke of one leaves him the other.
        cast.h1.hostGrant(cast.family, cast.ben, GrantLevel.Edit)
        settleRecorded(cast.devices)
        cast.h1.hostRemove(RemovalTarget.Revoke(cast.h1.grantOf(cast.family, cast.ben)))
        cast.revokeAnn()
        settleRecorded(cast.devices)
        cast.devices.forEach { it.check() }

        assertEquals(0, cast.b1.copyCount(), "Ben still reads Family.")
        listOf(cast.a1, cast.a2).forEach { device ->
            assertEquals(1, device.copyCount(), "$device")
            assertEquals(device.device, device.copiesOf(cast.family).single().device, "$device keeps its own.")
            assertEquals(2, device.keptRows(cast.family).size)
            assertEquals(emptyMap(), device.readRows(cast.family))
        }
        listOf(cast.h1, cast.h2, cast.c1).forEach { assertEquals(0, it.copyCount(), "$it") }
    }

    @Test
    fun `a personRemove fixes a copy of each collection the person read`() {
        val (cast, items) = castWithItems()
        val rows = cast.b1.readRows(cast.family)
        cast.h1.hostRemove(RemovalTarget.PersonRemove(cast.ben))
        byMailbox(cast.h1, cast.b1)
        cast.b1.check()
        assertEquals(1, cast.b1.copyCount())
        items.forEach { item ->
            cast.b1.assertKept(cast.family, rows.getValue(item.cipherId))
        }
        assertEquals(emptyMap(), cast.b1.readRows(cast.family))
    }

    @Test
    fun `a collectionDelete fixes a copy on a guest's device and none on an active device of the host`() {
        val cast = cast()
        val work = noteRow("Wiki", notes = "old")
        cast.h1.saved(NativeChange.NewItem(work, cast.work.toString()))
        settleRecorded(cast.devices)
        val rows = cast.c1.readRows(cast.work)
        val entries = cast.h1.entriesOf(cast.work, work.cipherId)
        assertTrue(entries.isNotEmpty())
        cast.h1.hostDelete(cast.work)
        settleRecorded(cast.devices)
        cast.devices.forEach { it.check() }

        assertEquals(1, cast.c1.copyCount())
        cast.c1.assertKept(cast.work, rows.getValue(work.cipherId))
        listOf(cast.h1, cast.h2).forEach { host ->
            assertEquals(0, host.copyCount(), "$host")
            assertEquals(emptyMap(), host.keptRows(cast.work))
        }
        // On the host's devices the payloads are erased after 30 days.
        val later = cast.h1.now + 31.days
        cast.h1.clockPass(later)
        cast.h1.clockPass(later + 1.days)
        assertTrue(cast.h1.payloadsOf(entries).values.all { it == "erased|NULL" }, "${cast.h1.payloadsOf(entries)}")
        cast.c1.clockPass(later)
        cast.c1.clockPass(later + 1.days)
        assertTrue(cast.c1.payloadsOf(entries).values.all { it.startsWith("held|") }, "${cast.c1.payloadsOf(entries)}")
    }

    @Test
    fun `a device's own deviceRemove and a deviceCut of it fix a copy of every collection it reads`() {
        val (cast, items) = castWithItems()
        cast.h1.hostGrant(cast.work, cast.ann, GrantLevel.View)
        cast.h1.saved(NativeChange.NewItem(noteRow("Wiki"), cast.work.toString()))
        settleRecorded(cast.devices)
        val rows = cast.a2.readRows(cast.family)
        // Ann removes her second device from her first; the second hears of it.
        assertIs<NativeHostAnswer.Signed>(runBlocking { cast.a1.removeDevice(cast.a2.device) })
        byMailbox(cast.a1, cast.a2)
        cast.a2.check()
        assertEquals(2, cast.a2.copyCount())
        val copies = cast.a2.copiesOf(cast.family) + cast.a2.copiesOf(cast.work)
        assertEquals(1, copies.map { it.statements.keys }.distinct().size, "One set of statements for both.")
        assertEquals(1, cast.a2.count("SELECT count(DISTINCT loss) FROM nativeCopyStatement WHERE accountId = ?"))
        items.forEach { item ->
            cast.a2.assertKept(cast.family, rows.getValue(item.cipherId))
        }
        assertEquals(emptyMap(), cast.a2.readRows(cast.family))
        assertEquals(emptyMap(), cast.a2.readRows(cast.work))
        // A stopped device refuses every save, the view of a copy's item included.
        val kept = checkNotNull(cast.a2.keptRowId(cast.family, ItemIds.item(items[0].cipherId)))
        val refused = cast.a2.save(NativeChange.View(kept, listOf(whole("/favorite", "true"))))
        assertEquals(NativeRefusal.Stopped, assertIs<NativeSaveAnswer.Refused>(refused).reason)

        // The host cuts Ben's device.
        val benRows = cast.b1.readRows(cast.family)
        cast.h1.hostRemove(RemovalTarget.DeviceCut(cast.b1.device))
        byMailbox(cast.h1, cast.b1)
        cast.b1.check()
        assertEquals(1, cast.b1.copyCount())
        items.forEach { item ->
            cast.b1.assertKept(cast.family, benRows.getValue(item.cipherId))
        }
    }

    @Test
    fun `in a private account a device's own deviceRemove fixes a copy of its collection`() {
        val a = firstDevice("A", type = AccountType.Private)
        val b = pairDevice(a, "B")
        val item = noteRow("Own", notes = "mine")
        a.saved(NativeChange.NewItem(item))
        settleRecorded(listOf(a, b))
        val collection = Id.parseHex(checkNotNull(b.cipher(item.cipherId)).data_.collectionIds.single())
        val row = checkNotNull(b.cipher(item.cipherId)).data_
        assertIs<NativeHostAnswer.Signed>(runBlocking { a.removeDevice(b.device) })
        byMailbox(a, b)
        b.check()
        assertEquals(1, b.copyCount())
        b.assertKept(collection, row)
        assertNull(b.cipher(item.cipherId))
        assertEquals(0, a.copyCount())
        assertNotNull(a.cipher(item.cipherId))
    }

    @Test
    fun `a copy's rows are read-only and a save of an item's part to one is refused`() {
        val (cast, items) = castWithItems()
        cast.revokeAnn()
        handOver(cast.h1, cast.a1)
        val kept = checkNotNull(cast.a1.keptRowOf(cast.family, items[0].cipherId))
        val parts = cast.a1.save(NativeChange.Parts(kept.cipherId, listOf(whole("/name", text("X")))))
        assertEquals(NativeRefusal.NoEdit, assertIs<NativeSaveAnswer.Refused>(parts).reason)
        val rows = cast.a1.save(
            NativeChange.Rows(before = kept, after = kept.copy(name = "X"), parts = setOf("/name")),
        )
        assertEquals(NativeRefusal.NoEdit, assertIs<NativeSaveAnswer.Refused>(rows).reason)
        assertEquals(kept, cast.a1.keptRowOf(cast.family, items[0].cipherId))
        // With edit on the collection again: the item's own row takes the change, its copy's does not.
        cast.h1.hostGrant(cast.family, cast.ann, GrantLevel.Edit)
        handOver(cast.h1, cast.a1)
        val again = cast.a1.save(NativeChange.Parts(kept.cipherId, listOf(whole("/name", text("X")))))
        assertEquals(NativeRefusal.NoEdit, assertIs<NativeSaveAnswer.Refused>(again).reason)
        cast.a1.saved(NativeChange.Parts(items[0].cipherId, listOf(whole("/name", text("Y")))))
        assertEquals("Y", cast.a1.cipher(items[0].cipherId)?.data_?.name)
        assertEquals(kept.name, cast.a1.keptRowOf(cast.family, items[0].cipherId)?.name)
    }

    @Test
    fun `nothing taken after the loss changes a copy`() {
        val (cast, items) = castWithItems()
        cast.revokeAnn()
        settleRecorded(cast.devices)
        val kept = cast.a1.keptRows(cast.family)
        val copies = cast.a1.copiesOf(cast.family)
        assertEquals(items.size, kept.size)
        assertEquals(1, copies.size)
        // An entry, a purge, a cut-off and a collectionDelete, all after the loss.
        cast.h1.saved(NativeChange.NewItem(noteRow("After"), cast.family.toString()))
        cast.h1.saved(NativeChange.Parts(items[1].cipherId, listOf(whole("/name", text("Renamed")))))
        cast.h1.purge(listOf(cast.h1.read(items[0].cipherId)))
        cast.h1.hostRemove(RemovalTarget.DeviceCut(cast.b1.device))
        cast.h1.hostDelete(cast.family)
        settleRecorded(cast.devices)
        cast.a1.check()
        assertEquals(copies, cast.a1.copiesOf(cast.family))
        assertEquals(kept, cast.a1.keptRows(cast.family))
    }

    @Test
    fun `an item deleted for good before the loss is not in the copy, and its payloads' bytes are gone`() {
        val (cast, items) = castWithItems()
        val entries = cast.a1.entriesOf(cast.family, items[0].cipherId)
        cast.h1.purge(listOf(cast.h1.read(items[0].cipherId)))
        settleRecorded(cast.devices)
        assertNull(cast.a1.cipher(items[0].cipherId))
        assertTrue(cast.a1.payloadsOf(entries).values.all { it.startsWith("held|") }, "Held until the clock.")
        cast.revokeAnn()
        handOver(cast.h1, cast.a1)
        cast.a1.check()
        assertNull(cast.a1.keptRowOf(cast.family, items[0].cipherId))
        assertNotNull(cast.a1.keptRowOf(cast.family, items[1].cipherId))
        assertEquals(entries.associateWith { "erased|NULL" }, cast.a1.payloadsOf(entries))
    }

    @Test
    fun `access back shows both, and a loss again joins the copy, an item purged in between staying`() {
        val (cast, items) = castWithItems()
        cast.revokeAnn()
        handOver(cast.h1, cast.a1)
        val first = checkNotNull(cast.a1.keptRowOf(cast.family, items[0].cipherId))
        cast.h1.hostGrant(cast.family, cast.ann, GrantLevel.Edit)
        handOver(cast.h1, cast.a1)
        cast.a1.check()
        val read = assertNotNull(cast.a1.cipher(items[0].cipherId))
        assertNotEquals(read.cipherId, first.cipherId)
        assertEquals(read.data_.name, first.name)
        // In between: an item purged, another written.
        cast.h1.purge(listOf(cast.h1.read(items[0].cipherId)))
        val later = noteRow("Later")
        cast.h1.saved(NativeChange.NewItem(later, cast.family.toString()))
        handOver(cast.h1, cast.a1)
        assertNull(cast.a1.cipher(items[0].cipherId))
        assertEquals(first, cast.a1.keptRowOf(cast.family, items[0].cipherId), "The purge leaves the copy.")

        cast.revokeAnn()
        handOver(cast.h1, cast.a1)
        cast.a1.check()
        assertEquals(2, cast.a1.copyCount())
        val collections = cast.a1.rows("SELECT collectionId FROM collection WHERE accountId = ?", 1)
        assertEquals(listOf(cast.a1.keptCollectionId(cast.family)), collections.filter { it != cast.work.toString() })
        val kept = cast.a1.keptRows(cast.family)
        assertEquals(3, kept.size, "${kept.values.map { it.name }}")
        assertNotNull(cast.a1.keptRowOf(cast.family, later.cipherId))
        assertEquals(first.copy(revisionDate = first.revisionDate), cast.a1.keptRowOf(cast.family, items[0].cipherId))
    }

    @Test
    fun `below the minimum a kept copy is still discarded, and nothing is signed`() {
        val (cast, _) = castWithItems()
        cast.revokeAnn()
        handOver(cast.h1, cast.a1)
        takeByHand(cast.a1, cast.h1, Bundle(statements = listOf(cast.h1.laterBuildSettings(2uL))))
        assertTrue(cast.a1.locked { cast.a1.store().isBelowMinimum() })
        val statements = cast.a1.synced().getValue("statements")
        assertTrue(cast.a1.discardCopy(cast.family))
        assertEquals(0, cast.a1.count("SELECT count(*) FROM nativeCopy WHERE accountId = ?"))
        val after = cast.a1.synced().getValue("statements")
        assertEquals(statements, after, "A discard below the minimum signed something.")
    }

    @Test
    fun `discarding removes the copy's rows, table rows and what only it held, not what the device reads`() {
        val (cast, items) = castWithItems()
        cast.revokeAnn()
        handOver(cast.h1, cast.a1)
        cast.h1.hostGrant(cast.family, cast.ann, GrantLevel.Edit)
        handOver(cast.h1, cast.a1)
        val read = cast.a1.readRows(cast.family)
        assertEquals(2, read.size)
        val collectionId = checkNotNull(cast.a1.keptCollectionId(cast.family))
        assertTrue(cast.a1.discardCopy(cast.family))
        assertEquals(emptyMap(), cast.a1.keptRows(cast.family))
        assertNull(cast.a1.collectionRow(collectionId))
        val tables = listOf("nativeCopy", "nativeCopyStatement", "nativeCopyBytes") +
            listOf("nativeCopyEntry", "nativeCopyBlob", "nativeCopyRow")
        tables.forEach { table ->
            assertEquals(0, cast.a1.count("SELECT count(*) FROM $table WHERE accountId = ?"), table)
        }
        assertEquals(read, cast.a1.readRows(cast.family))
        items.forEach { item ->
            val payloads = cast.a1.payloadsOf(cast.a1.entriesOf(cast.family, item.cipherId))
            assertTrue(payloads.values.all { it.startsWith("held|") })
        }
        assertEquals(false, cast.a1.discardCopy(cast.family), "A second discard does nothing.")
    }

    @Test
    fun `the clock erases nothing of a copy nor on a stopped device, and with access back a copy keeps its bytes`() {
        val (cast, items) = castWithItems()
        // Ann reads Work too, where a value of Wiki is replaced: its payload is due on her devices.
        cast.h1.hostGrant(cast.work, cast.ann, GrantLevel.View)
        val wiki = noteRow("Wiki", notes = "v1")
        cast.h1.saved(NativeChange.NewItem(wiki, cast.work.toString()))
        val wikiFirst = cast.h1.entriesOf(cast.work, wiki.cipherId)
        cast.h1.saved(NativeChange.Parts(wiki.cipherId, listOf(whole("/notes", text("v2")))))
        val wikiSecond = cast.h1.entriesOf(cast.work, wiki.cipherId) - wikiFirst
        cast.h1.saved(NativeChange.Parts(wiki.cipherId, listOf(whole("/notes", text("v3")))))
        val bank = items[0].cipherId
        val first = cast.h1.entriesOf(cast.family, bank)
        cast.h1.saved(NativeChange.Parts(bank, listOf(whole("/notes", text("pin 2")))))
        val second = cast.h1.entriesOf(cast.family, bank) - first
        cast.h1.saved(NativeChange.Parts(bank, listOf(whole("/notes", text("pin 3")))))
        settleRecorded(cast.devices)
        assertEquals(1, second.size)
        cast.revokeAnn()
        settleRecorded(cast.devices)
        val copy = cast.a1.copiesOf(cast.family).single()
        assertTrue(second.single() in copy.payloads, "The copy holds the replaced value.")
        val kept = cast.a1.keptRows(cast.family)
        val payloads = cast.a1.payloadsOf(copy.payloads)
        assertTrue(payloads.values.all { it.startsWith("held|") && !it.endsWith("|NULL") })
        // 31 days later, twice: nothing of a copy is erased.
        val later = cast.a1.now + 31.days
        cast.a1.clockPass(later)
        cast.a1.clockPass(later + 1.days)
        assertEquals(payloads, cast.a1.payloadsOf(copy.payloads))

        // A stopped device erases nothing: it stops while Wiki's replaced value is due on it.
        val due = "SELECT count(*) FROM nativePayload WHERE accountId = ? AND entryId = x'${wikiSecond.single()}' " +
            "AND state = 'held' AND dueSince IS NOT NULL"
        assertEquals(listOf("1"), cast.a2.rows(due, 1), "Due when the device stops.")
        assertIs<NativeHostAnswer.Signed>(runBlocking { cast.a1.removeDevice(cast.a2.device) })
        byMailbox(cast.a1, cast.a2)
        val payloadRows = "SELECT hex(entryId), state, length(bytes) FROM nativePayload WHERE accountId = ? ORDER BY 1"
        val stopped = cast.a2.rows(payloadRows, 3)
        cast.a2.clockPass(later)
        cast.a2.clockPass(later + 1.days)
        assertEquals(stopped, cast.a2.rows(payloadRows, 3))
        val wikiAfter = cast.a2.payloadsOf(wikiSecond).getValue(wikiSecond.single())
        assertTrue(wikiAfter.startsWith("held|") && !wikiAfter.endsWith("|NULL"), wikiAfter)

        // Access back: the replaced value is due for the collection again, goes from it, and stays in the copy.
        cast.h1.hostGrant(cast.family, cast.ann, GrantLevel.Edit)
        handOver(cast.h1, cast.a1)
        val read = cast.a1.readRows(cast.family)
        val back = cast.a1.now + 31.days
        cast.a1.clockPass(back)
        cast.a1.clockPass(back + 1.days)
        val after = cast.a1.payloadsOf(second).getValue(second.single())
        assertTrue(after.startsWith("erased|") && !after.endsWith("|NULL"), after)
        assertEquals(kept, cast.a1.keptRows(cast.family))
        assertEquals(read, cast.a1.readRows(cast.family))
        // Once no copy holds it, its bytes go.
        assertTrue(cast.a1.discardCopy(cast.family))
        assertEquals("erased|NULL", cast.a1.payloadsOf(second).getValue(second.single()))
        assertEquals(read, cast.a1.readRows(cast.family))
    }

    @Test
    fun `the person's own entries a cut-off left out are in the copy as the module reads them`() {
        val cast = cast()
        settleRecorded(cast.devices)
        val inside = noteRow("Inside")
        cast.a1.saved(NativeChange.NewItem(inside, cast.family.toString()))
        settleRecorded(listOf(cast.h1, cast.a1))
        val insideRow = cast.a1.readRows(cast.family).getValue(inside.cipherId)
        // Written while the host's devices do not hear of it.
        val outside = noteRow("Outside")
        cast.a1.saved(NativeChange.NewItem(outside, cast.family.toString()))
        val left = cast.a1.entriesOf(cast.family, outside.cipherId)
        assertTrue(left.isNotEmpty())
        cast.revokeAnn()
        handOver(cast.h1, cast.a1)
        cast.a1.check()

        val copy = cast.a1.copiesOf(cast.family).single()
        assertTrue(copy.headers.keys.containsAll(left) && copy.payloads.containsAll(left))
        val merged = cast.a1.mergedOf(cast.family)
        val ownLeftOut = merged.beside.values.flatMap { it.ownLeftOut }.toSet()
        assertEquals(left, ownLeftOut intersect left, "$ownLeftOut")
        assertNotNull(cast.a1.keptRowOf(cast.family, inside.cipherId))
        // The row shows what the merged answer shows: no value of Outside counts.
        val outsideItem = merged.items.keys.single { it.item == ItemIds.item(outside.cipherId) }
        val shows = merged.items.getValue(outsideItem).fields.values.any {
            it.shown is com.artemchep.keyguard.feature.nativeaccount.item.Shown.Value
        }
        assertEquals(shows, cast.a1.keptRowOf(cast.family, outside.cipherId) != null)
        // The app's side: the row of Inside as it was, field for field; the entries left out kept
        // in the copy's table with their payloads, whose bytes the clock does not erase.
        cast.a1.assertKept(cast.family, insideRow)
        left.forEach { entry ->
            val kept = "SELECT payload FROM nativeCopyEntry WHERE accountId = ? AND entryId = x'$entry'"
            assertEquals(listOf("1"), cast.a1.rows(kept, 1), "$entry")
        }
        cast.a1.clockPass(cast.a1.now + 31.days)
        cast.a1.clockPass(cast.a1.now + 32.days)
        val bytes = cast.a1.payloadsOf(left)
        assertTrue(bytes.values.all { it.startsWith("held|") && !it.endsWith("|NULL") }, "$bytes")
    }

    @Test
    fun `a file the copy holds opens from the copy's item after the loss`() {
        val cast = cast()
        val bytes = kotlin.random.Random(7).nextBytes(3_000)
        val row = cast.h1.addItemWithFiles("Doc", cast.family, "a.bin" to bytes)
        settleRecorded(cast.devices)
        cast.revokeAnn()
        handOver(cast.h1, cast.a1)
        cast.a1.clockPass(cast.a1.now + 31.days)
        cast.a1.clockPass(cast.a1.now + 32.days)
        runBlocking { cast.a1.blobs.sweep(cast.a1.accountId) }
        val kept = assertNotNull(cast.a1.keptRowOf(cast.family, row.cipherId))
        val attachment = kept.attachments.single() as BitwardenCipher.Attachment.Remote
        val blob = assertNotNull(com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobIdOf(attachment.url))
        assertEquals(1, cast.a1.count("SELECT count(*) FROM nativeCopyBlob WHERE accountId = ? AND blobId = x'$blob'"))
        val key = kotlin.io.encoding.Base64.decode(checkNotNull(attachment.keyBase64))
        val open = {
            runBlocking { cast.a1.blobs.open(cast.a1.accountId, blob, key).buffered().use { it.readByteArray() } }
        }
        assertTrue(bytes.contentEquals(open()))
        // Access back, and the item deleted for good: its payloads are erased for the collection
        // 30 days on, and no held payload lists the file. It stays while the copy holds it.
        cast.h1.hostGrant(cast.family, cast.ann, GrantLevel.Edit)
        handOver(cast.h1, cast.a1)
        cast.h1.purge(listOf(cast.h1.read(row.cipherId)))
        handOver(cast.h1, cast.a1)
        cast.a1.clockPass(cast.a1.now + 61.days)
        cast.a1.clockPass(cast.a1.now + 62.days)
        val entries = cast.a1.entriesOf(cast.family, row.cipherId)
        val erased = cast.a1.payloadsOf(entries)
        assertTrue(erased.values.all { it.startsWith("erased|") }, "$erased")
        runBlocking { cast.a1.blobs.sweep(cast.a1.accountId) }
        assertTrue(bytes.contentEquals(open()))
        // Discarded, the file goes.
        assertTrue(cast.a1.discardCopy(cast.family))
        runBlocking { cast.a1.blobs.sweep(cast.a1.accountId) }
        assertEquals(0, cast.a1.count("SELECT count(*) FROM nativeBlob WHERE accountId = ? AND blobId = x'$blob'"))
        kotlin.test.assertFails { open() }
    }

    /**
     * Two files of Family on Ann's device A1. A fetch moved the whole file of the first into its
     * blob directory, and the process ended before its row said held. Ann's grant is then
     * revoked: the copy of Family holds the second blob, and not the first, whose row was not
     * held. A fetch and the sweep do not keep the first file, though the copy keeps a payload
     * that lists it: A1 reads no collection that lists it, and no copy holds it. A file the copy
     * holds is kept, also after the same crash.
     */
    @Test
    fun `a file moved in before a crash and a revoke is kept only where the copy holds it`() {
        val cast = cast()
        val row = cast.h1.addItemWithFiles(
            "Doc",
            cast.family,
            "a.bin" to kotlin.random.Random(9).nextBytes(3_000),
            "b.bin" to kotlin.random.Random(10).nextBytes(3_000),
        )
        settleRecorded(cast.devices)
        val (dropped, kept) = row.attachments.map {
            assertNotNull(nativeBlobIdOf((it as BitwardenCipher.Attachment.Remote).url))
        }
        val device = cast.a1
        val queries = device.database.nativeBlobQueries
        fun crashed(blob: Id) = device.locked {
            queries.updateState(NativeBlobState.WANTED, device.accountId, blob.toByteArray())
        }
        fun state(blob: Id) = device.locked {
            queries.getByBlobId(device.accountId, blob.toByteArray()).executeAsOneOrNull()?.state
        }
        val files = runBlocking { device.blobs.blobDirectory(device.accountId).path.toKotlinxIoPath().toString() }
        val fileOf = { blob: Id -> java.nio.file.Path.of(files, blob.toString()) }
        listOf(dropped, kept).forEach { assertEquals(NativeBlobState.HELD, state(it)) }

        crashed(dropped)
        cast.revokeAnn()
        handOver(cast.h1, device)
        assertEquals(1, device.copyCount())
        val copied = "SELECT count(*) FROM nativeCopyBlob WHERE accountId = ? AND blobId = x'%s'"
        assertEquals(0, device.count(copied.format(dropped)))
        assertEquals(1, device.count(copied.format(kept)))
        assertTrue(device.locked { device.store().listedBlobSizes(dropped) }.isNotEmpty(), "No held payload lists it.")

        runBlocking { device.blobs.beginFetch(device.accountId, dropped)?.let { device.blobs.abandonFetch(it) } }
        val stopped = "a file of a collection A1 stopped reading"
        assertNotEquals(NativeBlobState.HELD, state(dropped), "A fetch kept $stopped.")
        crashed(kept)
        runBlocking { device.blobs.sweep(device.accountId) }
        assertNotEquals(NativeBlobState.HELD, state(dropped), "The sweep kept $stopped.")
        assertFalse(java.nio.file.Files.exists(fileOf(dropped)))
        assertEquals(NativeBlobState.HELD, state(kept))
        assertTrue(java.nio.file.Files.exists(fileOf(kept)))
    }

    @Test
    fun `discarding a copy of a collection not read frees its headers, payloads and files`() {
        val cast = cast()
        val bytes = kotlin.random.Random(8).nextBytes(2_000)
        val row = cast.h1.addItemWithFiles("Doc", cast.family, "b.bin" to bytes)
        settleRecorded(cast.devices)
        val entries = cast.b1.entriesOf(cast.family, row.cipherId)
        assertTrue(entries.isNotEmpty())
        val blob = cast.b1.rows("SELECT hex(blobId) FROM nativeBlob WHERE accountId = ?", 1).single()
        cast.h1.hostRemove(RemovalTarget.PersonRemove(cast.ben))
        byMailbox(cast.h1, cast.b1)
        assertNotNull(cast.b1.keptRowOf(cast.family, row.cipherId))
        assertTrue(cast.b1.discardCopy(cast.family))
        assertEquals(emptyMap(), cast.b1.keptRows(cast.family))
        assertEquals(entries.associateWith { "none" }, cast.b1.payloadsOf(entries))
        assertEquals(emptySet(), cast.b1.entriesOf(cast.family, row.cipherId))
        assertEquals(0, cast.b1.count("SELECT count(*) FROM nativeBlob WHERE accountId = ? AND blobId = x'$blob'"))
        val files = java.nio.file.Files.walk(cast.b1.blobRoot).use { paths ->
            paths.filter { java.nio.file.Files.isRegularFile(it) }.map { it.fileName.toString().uppercase() }.toList()
        }
        assertTrue(files.none { blob in it }, "$files")
        assertEquals(false, cast.b1.discardCopy(cast.family))
    }

    @Test
    fun `a mark set on a copy's item shows on it, and on the item itself where both show`() {
        val (cast, items) = castWithItems()
        cast.revokeAnn()
        settleRecorded(cast.devices)
        val kept = checkNotNull(cast.a1.keptRowOf(cast.family, items[0].cipherId))
        assertEquals(false, kept.favorite)
        cast.a1.saved(NativeChange.View(kept.cipherId, listOf(whole("/favorite", "true"))))
        assertEquals(true, cast.a1.keptRowOf(cast.family, items[0].cipherId)?.favorite)
        // Her other device hears of it, as of any mark.
        settleRecorded(listOf(cast.a1, cast.a2))
        cast.a2.check()
        assertEquals(true, cast.a2.keptRowOf(cast.family, items[0].cipherId)?.favorite)
        // Access back: the item itself shows it too.
        cast.h1.hostGrant(cast.family, cast.ann, GrantLevel.Edit)
        handOver(cast.h1, cast.a1)
        cast.a1.check()
        assertEquals(true, cast.a1.cipher(items[0].cipherId)?.data_?.favorite)
        assertEquals(true, cast.a1.keptRowOf(cast.family, items[0].cipherId)?.favorite)
        cast.a1.saved(NativeChange.View(items[0].cipherId, listOf(whole("/favorite", "false"))))
        assertEquals(false, cast.a1.keptRowOf(cast.family, items[0].cipherId)?.favorite)

        val folder = BitwardenFolder(
            accountId = "",
            folderId = newCipherId(),
            revisionDate = cast.a1.now,
            service = BitwardenService(),
            name = "Work",
        )
        fun checkFolder(expected: String?) {
            assertEquals(expected, checkNotNull(cast.a1.cipher(items[0].cipherId)).data_.folderId)
            assertEquals(expected, checkNotNull(cast.a1.keptRowOf(cast.family, items[0].cipherId)).folderId)
            cast.a1.check()
        }
        cast.a1.saved(NativeChange.NewFolder(folder))
        cast.a1.saved(NativeChange.View(kept.cipherId, listOf(whole("/folderId", text(folder.folderId)))))
        checkFolder(folder.folderId)
        cast.a1.saved(NativeChange.DeleteFolder(folder.folderId))
        checkFolder(null)
        cast.a1.saved(NativeChange.NewFolder(folder))
        checkFolder(folder.folderId)
    }

    @Test
    fun `a copy of a copy's item into a collection the person writes holds its current values`() {
        val (cast, items) = castWithItems()
        cast.h1.hostGrant(cast.work, cast.ann, GrantLevel.Edit)
        settleRecorded(cast.devices)
        cast.revokeAnn()
        handOver(cast.h1, cast.a1)
        // Access back, and the item renamed since: the copy is made of the kept copy's values.
        cast.h1.hostGrant(cast.family, cast.ann, GrantLevel.Edit)
        cast.h1.saved(NativeChange.Parts(items[0].cipherId, listOf(whole("/name", text("Renamed")))))
        handOver(cast.h1, cast.a1)
        assertEquals("Renamed", cast.a1.cipher(items[0].cipherId)?.data_?.name)
        val kept = checkNotNull(cast.a1.keptRowOf(cast.family, items[0].cipherId))
        assertEquals("Bank", kept.name)
        val id = com.artemchep.keyguard.provider.nativeaccount.newCipherId()
        cast.a1.saved(NativeChange.Copy(cipherId = kept.cipherId, newCipherId = id, collection = cast.work.toString()))
        val copy = assertNotNull(cast.a1.cipher(id)).data_
        assertEquals(setOf(cast.work.toString()), copy.collectionIds)
        assertEquals(kept.name, copy.name)
        assertEquals(kept.notes, copy.notes)
        assertEquals(kept, cast.a1.keptRowOf(cast.family, items[0].cipherId))
    }
}
