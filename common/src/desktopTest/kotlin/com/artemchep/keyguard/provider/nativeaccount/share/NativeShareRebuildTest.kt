package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.keep.Loss
import com.artemchep.keyguard.feature.nativeaccount.keep.discard
import com.artemchep.keyguard.feature.nativeaccount.keep.fixCopies
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.nativeaccount.CountingDriver
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeCopyReader
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeKeptCopies
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.rebuildSnapshot
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountRows
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutbox
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutboxKind
import com.artemchep.keyguard.provider.nativeaccount.store.NativeRebuildBudget
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class NativeShareRebuildTest {
    @Test
    fun bothReadersKeepTheViewAndReserveCopyRevisionsInOriginalItemOrder() = eachVaultRole {
        val notes = List(3) { noteRow("Item $it") }.sortedBy { it.cipherId }
        peer.saved(*notes.reversed().map { NativeChange.NewItem(it, collection.toString()) }.toTypedArray())
        val marked = notes.first().cipherId
        peer.saved(NativeChange.View(marked, listOf(NativePartChange.Set("/favorite", "true"))))
        peer.compare()
        assertTrue(checkNotNull(peer.cipher(marked)).data_.favorite, role.name)
        receive(primary, stop())
        val first = peer.revision()
        peer.compare()
        assertEquals(first + 1 + notes.size, peer.revision(), role.name)
        for ((index, note) in notes.withIndex()) {
            val kept = checkNotNull(peer.keptRowOf(collection, note.cipherId))
            assertEquals(note.name, kept.name, role.name)
            assertEquals(index == 0, kept.favorite, role.name)
            assertEquals(first + 2 + index, checkNotNull(peer.cipher(kept.cipherId)).dataRevCounter, role.name)
        }
    }

    @Test
    fun guestAndHostMatchAcrossLossReadmissionAndSecondLoss() {
        val host = shareableHost()
        val collection = host.hostCreate("Family")
        val reader = inviteGuest(host, "Reader", CountingDriver(openDriver()))
        val grant = host.hostGrant(collection, reader.person, GrantLevel.Edit)
        val shared = noteRow("Original", notes = "First")
        host.saved(NativeChange.NewItem(shared, collection.toString()))
        handOver(host, reader)
        val change = NativePartChange.Set("/name", text("By reader"))
        reader.saved(NativeChange.Parts(shared.cipherId, listOf(change)))
        handOver(reader, host)
        host.compare()
        reader.compare()

        host.hostRemove(RemovalTarget.Revoke(grant))
        val next = host.hostGrant(collection, reader.person, GrantLevel.Edit)
        handOver(host, reader)
        assertEquals(1, reader.copyCount())
        reader.compare()
        assertEquals("By reader", reader.keptRowOf(collection, shared.cipherId)?.name)
        host.saved(NativeChange.NewItem(noteRow("Later"), collection.toString()))
        handOver(host, reader)
        host.hostRemove(RemovalTarget.Revoke(next))
        handOver(host, reader)
        assertEquals(2, reader.copyCount())
        reader.compare()
        assertEquals(2, reader.keptRows(collection).size)
        assertTrue(reader.discardCopy(collection))
        reader.compare()
    }

    @Test
    fun pagedFreezeAndDiscardMatchTheProtocolAndIgnoreLaterLiveChecks() {
        val host = shareableHost()
        val family = host.hostCreate("Family")
        val driver = CountingDriver(openDriver())
        val reader = inviteGuest(host, "Reader", driver)
        val grant = host.hostGrant(family, reader.person, GrantLevel.View)
        host.saved(*Array(513) { NativeChange.NewItem(noteRow("Item $it"), family.toString()) })
        handOver(host, reader)
        val loss = host.hostRemove(RemovalTarget.Revoke(grant))
        handOver(host, reader)
        val store = reader.store()
        val original = store.holdings()
        val expected = fixCopies(
            Loss(loss, setOf(family), store.statements()),
            original,
            { false },
            store::heldBlobsOf,
        ).getValue(family).copy
        assertEquals(expected, reader.copiesOf(family).single())
        reader.database.transaction {
            val reference = discard(listOf(expected), original, emptyList(), store::heldBlobsOf)
            // What each header names and is still to be left of it goes with it, and nothing else.
            val outbox = NativeOutbox(reader.database, reader.accountId)
            val names = reader.database.nativeEntryNamesQueries
            (reference.headers + loss).forEach { id ->
                names.insert(reader.accountId, named = loss.toByteArray(), entryId = id.toByteArray())
                outbox.add(host.device, NativeOutboxKind.ENTRY, id, at = 1)
            }
            val freed = NativeKeptCopies(reader.database, store).discard(family, reader.now)
            assertEquals(reference, freed)
            // More than one delete takes: the 513 items, and the name of the collection.
            assertEquals(514, freed?.headers?.size)
            assertEquals(listOf(loss), outbox.rows(host.device).entries)
            val namers = "SELECT lower(hex(entryId)) FROM nativeEntryNames WHERE accountId = ?"
            assertEquals(listOf(loss.toString()), reader.rows(namers, 1))
            rollback()
        }
        reader.checkBatchResets(driver)
        reader.checkCopyMembership(driver)
        reader.driver.execute(null, "UPDATE nativeEntry SET signed = 0", 0)
        reader.driver.execute(null, "UPDATE nativePayload SET state = 'erased'", 0)
        reader.checkFrozenFlags(driver)
        assertEquals(513, reader.keptRows(family).size)
    }

    private fun SyncDevice.checkCopyMembership(counts: CountingDriver) {
        val queries = database.nativeCopyQueries
        assertTrue(queries.hasLongCopyChain(accountId, 513L).executeAsOne())
        assertTrue(!queries.hasLongCopyChain(accountId, 514L).executeAsOne())
        // A later live header must be absent from the frozen walk. Keep
        // enough members to exercise the second page of the flag index.
        database.transaction {
            val sql = "DELETE FROM nativeCopyEntry WHERE rowid = (SELECT max(rowid) FROM nativeCopyEntry)"
            driver.execute(null, sql, 0)
            counts.copyChainLookups = 0
            compare()
            assertEquals(0, counts.copyChainLookups)
            rollback()
        }
        // A missing header must still fail the count check after the live scan.
        database.transaction {
            val sql = "UPDATE nativeEntry SET what = NULL WHERE rowid = (SELECT max(rowid) FROM nativeEntry)"
            driver.execute(null, sql, 0)
            val before = rebuildSnapshot()
            val error = assertFailsWith<IllegalStateException> {
                writer().rebuildAdaptive(now, NativeRebuildBudget(0)) {}
            }
            assertEquals("A header a kept copy holds is missing or unreadable.", error.message)
            assertEquals(before, rebuildSnapshot())
            rollback()
        }
    }

    private fun SyncDevice.checkFrozenFlags(counts: CountingDriver) {
        // Frozen signature and payload bits differ from the current columns.
        driver.execute(null, "UPDATE nativeEntry SET rowid = -rowid", 0)
        counts.copyFlagReads = 0
        counts.copyChainJoins = 0
        val before = rebuildSnapshot()
        assertFailsWith<CancellationException> {
            writer().rebuildAdaptive(now, NativeRebuildBudget(0)) {
                if (counts.copyFlagReads > 0) throw CancellationException()
            }
        }
        assertEquals(before, rebuildSnapshot())
        counts.copyFlagReads = 0
        counts.copyChainLookups = 0
        counts.rebuildChainPages = 0
        compare()
        assertEquals(2, counts.rebuildChainPages)
        assertEquals(0, counts.copyChainLookups)
        assertEquals(2, counts.copyFlagReads)
        assertEquals(0, counts.copyChainJoins)

        // Each member now needs its own block. Discard the partial cache and
        // read the complete chain again with every original membership.
        driver.execute(null, "UPDATE nativeEntry SET rowid = -rowid * 8192", 0)
        counts.copyFlagReads = 0
        counts.copyChangeReads = 0
        compare()
        assertEquals(1, counts.copyChangeReads)
        assertEquals(1, counts.copyFlagReads)
        assertTrue(counts.copyChainJoins > 0)
        assertEquals(1, counts.copyChainLookups)
    }

    private fun SyncDevice.checkBatchResets(counts: CountingDriver) {
        // Timers from the former grant. A payload's local position need not match its header's.
        driver.execute(
            null,
            """UPDATE nativePayload SET rowid = -rowid, dueSince = 1, dueRows = '{"Replaced":1}', lastFoundDue = 2""",
            0,
        )
        val before = rebuildSnapshot()
        counts.timerResetBatches = 0
        assertFailsWith<CancellationException> {
            writer().rebuildAdaptive(now, NativeRebuildBudget(0)) {
                if (counts.timerResetBatches > 0) throw CancellationException()
            }
        }
        assertEquals(before, rebuildSnapshot())
        counts.timerResetBatches = 0
        counts.copyRowInserts = 0
        counts.revisionAdvances = 0
        compare()
        assertTrue(counts.timerResetBatches in 2..4)
        assertEquals(0, counts.copyRowInserts)
        assertEquals(1, counts.revisionAdvances)
        counts.timerResetBatches = 0
        // The copy reads its own winners. With every old timer now clear,
        // none of the live histories should also fetch sealed values.
        counts.inlineHeaders = 0
        counts.inlinePayloads = 0
        counts.rebuildItemReads = 0
        counts.copyChangeReads = 0
        counts.cipherRevisionUpdates = 0
        counts.fullCipherReads = 0
        counts.viewUpdates = 0
        counts.cipherUpdates = 0
        writer().rebuildAdaptive(now, NativeRebuildBudget(0))
        assertEquals(513, counts.cipherRevisionUpdates)
        assertEquals(0, counts.fullCipherReads)
        assertEquals(0, counts.viewUpdates)
        assertEquals(0, counts.cipherUpdates)
        assertTrue(counts.rebuildItemReads > 0)
        // Only the collection name needs a separate copy read for 513 items.
        assertEquals(1, counts.copyChangeReads)
        assertEquals(0, counts.inlineHeaders)
        assertEquals(0, counts.inlinePayloads)
        assertEquals(0, counts.timerResetBatches)
    }

    @Test
    fun anExtraLiveEditCannotWinTheFrozenRowAndMissingMappingsUseTheOrderedReader() {
        val host = shareableHost()
        val family = host.hostCreate("Family")
        val counts = CountingDriver(openDriver())
        val reader = inviteGuest(host, "Reader", counts)
        val grant = host.hostGrant(family, reader.person, GrantLevel.View)
        val note = noteRow("At loss")
        host.saved(NativeChange.NewItem(note, family.toString()))
        handOver(host, reader)
        val original = reader.entriesOf(family, note.cipherId)
        host.saved(NativeChange.Parts(note.cipherId, listOf(NativePartChange.Set("/name", text("Later")))))
        handOver(host, reader)
        val later = (reader.entriesOf(family, note.cipherId) - original).single()
        host.hostRemove(RemovalTarget.Revoke(grant))
        handOver(host, reader)

        // Model the last header arriving after the copy was fixed.
        counts.execute(null, "DELETE FROM nativeCopyEntry WHERE entryId = ?", 1) {
            bindBytes(0, later.toByteArray())
        }
        counts.copyChangeReads = 0
        reader.compare()
        assertEquals(1, counts.copyChangeReads)
        assertEquals("At loss", reader.keptRowOf(family, note.cipherId)?.name)

        // A different live placement can leave even the original entry out of the batch.
        reader.database.transaction {
            val store = reader.store()
            val copies = NativeKeptCopies(reader.database, store)
            val copy = NativeCopyReader(reader.database, store, copies, family) {}
            val item = checkNotNull(ItemIds.item(note.cipherId))
            assertTrue(item in copy.prepare())
            val expected = checkNotNull(copy.answer(item))
            counts.copyChangeReads = 0
            assertEquals(expected, copy.sharedAnswer(item, emptyMap()))
            assertEquals(1, counts.copyChangeReads)
        }

        // Its old cipher id is still occupied. Allocation must follow reference order.
        counts.execute(null, "DELETE FROM nativeCopyRow WHERE item IS NOT NULL", 0)
        counts.copyChangeReads = 0
        reader.compare()
        assertEquals(2, counts.copyChangeReads)
        assertEquals("At loss", reader.keptRowOf(family, note.cipherId)?.name)
    }

    @Test
    fun oversizedFrozenHistoryUsesOnlyFrozenSignaturesAndPayloads() {
        val host = shareableHost()
        val family = host.hostCreate("Family")
        val counts = CountingDriver(openDriver())
        val reader = inviteGuest(host, "Reader", counts)
        val grant = host.hostGrant(family, reader.person, GrantLevel.View)
        val note = noteRow("At loss")
        host.saved(NativeChange.NewItem(note, family.toString()))
        handOver(host, reader)
        host.saved(NativeChange.Parts(note.cipherId, listOf(NativePartChange.Set("/name", text("Last")))))
        handOver(host, reader)
        host.hostRemove(RemovalTarget.Revoke(grant))
        handOver(host, reader)
        // Force more than one frozen page, and disable sharing a complete live history.
        val sql = "UPDATE nativeEntry SET signed = 0, what = what || printf('%550000s', '') WHERE item = ?"
        counts.execute(null, sql, 1) { bindBytes(0, checkNotNull(ItemIds.item(note.cipherId)).toByteArray()) }
        counts.execute(null, "UPDATE nativePayload SET state = 'erased'", 0)
        counts.copyChangeReads = 0
        reader.compare()
        assertTrue(counts.copyChangeReads >= 3)
        assertEquals("Last", reader.keptRowOf(family, note.cipherId)?.name)
    }

    @Test
    fun cancellationAfterWritingKeptRowsRollsBackTheWholePass() {
        val host = shareableHost()
        val family = host.hostCreate("Family")
        val reader = inviteGuest(host, "Reader", CountingDriver(openDriver()))
        val grant = host.hostGrant(family, reader.person, GrantLevel.View)
        host.saved(*Array(6) { NativeChange.NewItem(noteRow("Item $it"), family.toString()) })
        handOver(host, reader)
        host.hostRemove(RemovalTarget.Revoke(grant))
        handOver(host, reader)
        val before = reader.rebuildSnapshot()
        val initial = reader.revision()
        assertFailsWith<CancellationException> {
            reader.writer().rebuildAdaptive(reader.now, NativeRebuildBudget(Long.MAX_VALUE)) {
                if (reader.revision() >= initial + 3) throw CancellationException()
            }
        }
        assertEquals(before, reader.rebuildSnapshot())
        reader.compare()
    }

    private fun SyncDevice.writer() = NativeAccountRows(database, store(), primitives)

    private fun SyncDevice.compare() {
        driver.execute(null, "UPDATE nativeEntry SET collection = NULL, readable = NULL, verdict = NULL", 0)
        val expected = database.transactionWithResult {
            writer().rebuild(now)
            rollback(rebuildSnapshot())
        }
        val counting = driver as? CountingDriver
        counting?.fullRebuildReads = 0
        writer().rebuildAdaptive(now, NativeRebuildBudget(0))
        if (counting != null) assertEquals(0, counting.fullRebuildReads)
        assertEquals(expected, rebuildSnapshot())
    }
}

private fun SyncDevice.revision() = database.nativeAccountStateQueries.getByAccountId(accountId).executeAsOne().revision
