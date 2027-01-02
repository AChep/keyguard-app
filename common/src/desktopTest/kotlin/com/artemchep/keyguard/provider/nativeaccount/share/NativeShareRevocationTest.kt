package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.common.exception.NativeItemChangedException
import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.nativeaccount.nativeSnapshot
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountRows
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeConflictIndex
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeArrivals
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.lockedTakingRemovals
import com.artemchep.keyguard.provider.nativeaccount.testNativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class NativeShareRevocationTest {
    @Test
    fun viewOnlyGrantsAllowComparisonAndTheKeptCopyLosesItsShortcut() = runBlocking<Unit> {
        val host = shareableHost()
        val home = host.hostCreate("Household")
        val writer = inviteGuest(host, "Writer")
        val reader = inviteGuest(host, "Reader")
        host.hostGrant(home, writer.person, GrantLevel.Edit)
        val view = host.hostGrant(home, reader.person, GrantLevel.View)
        val note = noteRow("Travel")
        host.saved(NativeChange.NewItem(note, home.toString()))
        handOver(host, writer)
        handOver(host, reader)
        writer.renameItem(note.cipherId, "From writer")
        host.renameItem(note.cipherId, "From owner")
        handOver(writer, host)
        handOver(host, reader)

        val review = testNativeAccountSave(reader.manager).review
        val account = reader.accountId
        val index = assertIs<NativeConflictIndex.Ready>(review.index(account, includeNames = true).first())
        val item = index.items.getValue(note.cipherId)
        assertEquals("Household", item.collection)
        assertFalse(item.target.canEdit)
        val shared = review.snapshot(account, item.target, refresh = false)
        val field = shared.fields.single()
        assertTrue(field.complete)
        assertFailsWith<NativeItemChangedException> { review.resolve(account, field, field.alternatives.first().entry) }

        host.hostRemove(RemovalTarget.Revoke(view))
        handOver(host, reader)
        assertNotNull(reader.keptRowOf(home, note.cipherId))
        assertTrue(reader.database.nativeItemConflictQueries.getByAccountId(account).executeAsList().isEmpty())
        assertFalse(review.isCurrent(account, shared).first())
        assertFailsWith<NativeItemChangedException> { review.snapshot(account, item.target, refresh = true) }
        reader.checkAgainstRebuild()
    }

    @Test
    fun isolatedCutPreservesUnrelatedRevisionsAndJudgesTheOfflineSuffix() {
        val host = shareableHost()
        val family = host.hostCreate("Family")
        val work = host.hostCreate("Work")
        val reader = inviteGuest(host, "Reader")
        val grant = host.hostGrant(family, reader.person, GrantLevel.Edit)
        host.hostGrant(work, reader.person, GrantLevel.View)
        val shared = noteRow("First")
        val other = noteRow("Other")
        val untouched = noteRow("Unrelated")
        host.saved(
            NativeChange.NewItem(shared, family.toString()),
            NativeChange.NewItem(other, work.toString()),
            NativeChange.NewItem(untouched, family.toString()),
        )
        handOver(host, reader)
        reader.renameItem(shared.cipherId, "Seen")
        handOver(reader, host)
        reader.renameItem(shared.cipherId, "Offline")
        val hostWork = host.revisions(work, other.cipherId)
        val guestWork = reader.revisions(work, other.cipherId)
        val sameCollection = checkNotNull(host.cipher(untouched.cipherId)).dataRevCounter
        host.hostRemove(RemovalTarget.Revoke(grant))
        assertEquals(hostWork, host.revisions(work, other.cipherId))
        assertEquals(sameCollection, checkNotNull(host.cipher(untouched.cipherId)).dataRevCounter)
        handOver(host, reader)
        assertEquals(guestWork, reader.revisions(work, other.cipherId))
        assertEquals("Seen", reader.keptRowOf(family, shared.cipherId)?.name)
        assertTrue(reader.readRows(family).isEmpty())
        reader.compareAsksAndTimers()
        host.compareAsksAndTimers()
    }

    @Test
    fun cancelledFirstLossRollsBackStatementTimersMappingsAndRevisions() {
        val host = shareableHost()
        val family = host.hostCreate("Family")
        val reader = inviteGuest(host, "Reader")
        val grant = host.hostGrant(family, reader.person, GrantLevel.View)
        val note = noteRow("Before")
        host.saved(NativeChange.NewItem(note, family.toString()))
        host.renameItem(note.cipherId, "After")
        handOver(host, reader)
        val revoke = host.hostRemove(RemovalTarget.Revoke(grant))
        val bytes = checkNotNull(host.store().statementBytes(revoke))
        val before = reader.snapshotAndAsks()
        val revision = reader.revisions(family, note.cipherId)
        val counter = reader.database.nativeAccountStateQueries.getByAccountId(reader.accountId)
        val initial = counter.executeAsOne().revision
        assertFailsWith<CancellationException> {
            reader.database.transaction {
                val store = reader.store()
                assertEquals(StatementAnswer.Take, store.takeStatement(bytes, reader.now))
                store.storeKeysOf(revoke)
                val rows = NativeAccountRows(reader.database, store, reader.primitives)
                rows.rebuildAfterStatements(reader.now, listOf(revoke)) {
                    if (reader.cipher(note.cipherId) == null) throw CancellationException()
                }
            }
        }
        assertEquals(initial, counter.executeAsOne().revision)
        assertEquals(0, reader.copyCount())
        assertEquals(null, reader.store().statementBytes(revoke))
        assertEquals(before, reader.snapshotAndAsks())
        assertEquals(revision, reader.revisions(family, note.cipherId))
        handOver(host, reader)
        assertEquals("After", reader.keptRowOf(family, note.cipherId)?.name)
        reader.compareAsksAndTimers()
    }

    @Test
    fun interruptedArrivalReleasesTheCopyAndCanBeRetried() {
        val host = shareableHost()
        val family = host.hostCreate("Family")
        val reader = inviteGuest(host, "Reader")
        val grant = host.hostGrant(family, reader.person, GrantLevel.View)
        val note = noteRow("Saved")
        host.saved(NativeChange.NewItem(note, family.toString()))
        handOver(host, reader)
        val revoke = host.hostRemove(RemovalTarget.Revoke(grant))
        val arrivals = NativeArrivals(reader.primitives)
        val statement = PublicBytes(checkNotNull(host.store().statementBytes(revoke)))
        val bundle = arrivals.read(Bundle(statements = listOf(statement)))
        val before = reader.snapshotAndAsks()
        assertFailsWith<CancellationException> {
            reader.lockedTakingRemovals { database, removals ->
                arrivals.takeIn(database, reader.accountId, host.device, bundle, emptySet(), reader.now, removals) {
                    if (reader.copyCount() > 0) throw CancellationException()
                }
            }
        }
        assertEquals(before, reader.snapshotAndAsks())
        assertEquals(0, reader.copyCount())
        handOver(host, reader)
        assertEquals("Saved", reader.keptRowOf(family, note.cipherId)?.name)
    }

    @Test
    fun staleModelRecomputesUnrelatedFactsAndKeepsLargeWinningValues() {
        val host = shareableHost()
        val family = host.hostCreate("Family")
        val work = host.hostCreate("Work")
        val reader = inviteGuest(host, "Reader")
        val grant = host.hostGrant(family, reader.person, GrantLevel.View)
        host.hostGrant(work, reader.person, GrantLevel.View)
        val large = "Big".repeat(4096)
        val shared = noteRow("Before", notes = large)
        val other = noteRow("Unrelated")
        host.saved(
            NativeChange.NewItem(shared, family.toString()),
            NativeChange.NewItem(other, work.toString()),
        )
        host.renameItem(shared.cipherId, "After")
        handOver(host, reader)
        val previous = reader.revisions(work, other.cipherId)
        val revoke = host.hostRemove(RemovalTarget.Revoke(grant))
        val bytes = checkNotNull(host.store().statementBytes(revoke))
        reader.database.transaction {
            val store = reader.store()
            assertEquals(StatementAnswer.Take, store.takeStatement(bytes, reader.now))
            store.storeKeysOf(revoke)
            store.recordRowsModel(-1L)
            reader.driver.execute(null, "UPDATE nativeEntry SET collection = NULL, verdict = NULL", 0)
            val rows = NativeAccountRows(reader.database, store, reader.primitives)
            rows.rebuildAfterStatements(reader.now, listOf(revoke))
        }
        val current = reader.revisions(work, other.cipherId)
        assertTrue(current[1] > previous[1])
        assertEquals(previous[2], current[2])
        val kept = checkNotNull(reader.keptRowOf(family, shared.cipherId))
        assertEquals(large, kept.notes)
        assertEquals("After", kept.name)
        reader.compareAsksAndTimers()
    }

    private fun SyncDevice.renameItem(
        item: String,
        name: String,
    ) {
        saved(NativeChange.Parts(item, listOf(NativePartChange.Set("/name", text(name)))))
    }

    private fun SyncDevice.revisions(
        collection: Id,
        item: String,
    ) = listOf(
        database.collectionQueries.getByCollectionId(collection.toString()).executeAsOne().revision,
        checkNotNull(cipher(item)).dataRevCounter,
        database.nativeAccountStateQueries.getByAccountId(accountId).executeAsOne().rowsModel,
    )

    private fun SyncDevice.snapshotAndAsks() = nativeSnapshot(driver, accountId) + mapOf(
        "asks" to rows(
            "SELECT hex(collection), hex(item), kind, hex(entryId) FROM nativeAsk " +
                "WHERE accountId = ? ORDER BY 1, 2, 3, 4",
            4,
        ),
    )

    private fun SyncDevice.compareAsksAndTimers() {
        val before = snapshotAndAsks()
        database.transaction {
            NativeAccountRows(database, store(), primitives).rebuild(now)
            assertEquals(before, snapshotAndAsks())
            rollback()
        }
    }
}
