package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.keep.Loss
import com.artemchep.keyguard.feature.nativeaccount.keep.fixCopies
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.feature.nativeaccount.write.WritePlace
import com.artemchep.keyguard.provider.nativeaccount.newItemId
import com.artemchep.keyguard.provider.nativeaccount.newTestNativeAccount
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.value
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NativeKeptCopyFreezeTest {
    @Test
    fun copyRangesAdvancePastEmptyPagesAndKeepTheBoundaryEntry() {
        val account = newTestNativeAccount()
        val place = WritePlace.Collection(account.collection)
        repeat(7) { i ->
            account.write(place, newItemId(), 1_794_960_000_000uL + i.toULong(), listOf(value("/name", "\"Item\"")))
        }
        val queries = account.database.nativeCopyQueries
        val owner = account.accountId
        val key = account.collection.toByteArray()
        val loss = newItemId().toByteArray()
        account.database.transaction {
            val rows = account.database.nativeEntryQueries.getByAccountId(owner).executeAsList()
            val expected = rows.drop(2).filter { it.auth.contentEquals(key) }.map { Id.of(it.entryId) }
            assertTrue(expected.size >= 5)
            for (row in rows.take(2)) {
                account.driver.execute(null, "UPDATE nativeEntry SET what = NULL WHERE entryId = ?", 1) {
                    bindBytes(0, row.entryId)
                }
            }
            var first = byteArrayOf()
            for (page in rows.chunked(2)) {
                queries.insertCopyRange(owner, key, loss, first, 2L, listOf(key))
                val next = queries.getNextCopyRange(owner, first, 2L).executeAsOneOrNull()
                if (page.first() == rows.first()) {
                    assertEquals(0L, queries.countEntriesOf(owner, key, loss).executeAsOne())
                }
                first = next ?: break
            }
            val members = queries.getCopyFlagPage(owner, key, loss, byteArrayOf(), 100L).executeAsList()
            assertEquals(expected, members.map { Id.of(it.entryId) })
        }
    }

    @Test
    fun sparseRangesUseFrozenAuthoritiesAndKeepForeignWitnessesWithoutPayloads() {
        val host = shareableHost()
        val family = host.hostCreate("Family")
        val work = host.hostCreate("Work")
        val writer = inviteGuest(host, "Writer")
        val reader = inviteGuest(host, "Reader")
        val edit = host.hostGrant(work, writer.person, GrantLevel.Edit)
        val view = host.hostGrant(family, reader.person, GrantLevel.View)
        host.hostGrant(work, reader.person, GrantLevel.View)
        handOver(host, writer)
        val witness = noteRow("Work edit")
        writer.saved(NativeChange.NewItem(witness, work.toString()))
        handOver(writer, host)
        val items = List(6) { noteRow("Family $it") }
        host.saved(*items.map { NativeChange.NewItem(it, family.toString()) }.toTypedArray())
        handOver(host, reader)
        host.hostRemove(RemovalTarget.Revoke(edit))
        handOver(host, reader)
        val named = reader.entriesOf(work, witness.cipherId).single()
        val entries = items.map { reader.entriesOf(family, it.cipherId).single() }
        val removal = host.hostRemove(RemovalTarget.Revoke(view))
        val bytes = checkNotNull(host.store().statementBytes(removal))

        reader.database.transaction {
            reader.scatter(entries)
            val store = reader.store()
            val before = store.holdings()
            assertTrue(named in before.payloads)
            assertEquals(StatementAnswer.Take, store.takeStatement(bytes, reader.now))
            val loss = Loss(removal, setOf(family), store.statements())
            val expected = fixCopies(loss, before, { false }, store::heldBlobsOf).getValue(family).copy
            val copy = reader.copiesOf(family).single()
            assertEquals(expected, copy)
            assertTrue(named in copy.headers)
            assertFalse(named in copy.payloads)
            assertTrue(entries.first() in copy.payloads && entries.last() in copy.payloads)
            assertFalse(entries[4] in copy.headers)
            val chains = reader.database.nativeCopyQueries.getCopyChains(reader.accountId, family.toByteArray())
                .executeAsList().map { ChainId(Id.of(it.dev), Id.of(it.auth)) }.toSet()
            assertEquals(expected.headers.values.map { it.chain }.toSet(), chains)
        }
    }

    private fun SyncDevice.scatter(entries: List<Id>) {
        val positions = listOf(
            Long.MIN_VALUE,
            Long.MIN_VALUE + 65_535,
            Long.MIN_VALUE + 65_536,
            -7L,
            70_000L,
            Long.MAX_VALUE,
        )
        entries.forEachIndexed { i, id ->
            driver.execute(null, "UPDATE nativeEntry SET rowid = ?, collection = NULL WHERE entryId = ?", 2) {
                bindLong(0, positions[i])
                bindBytes(1, id.toByteArray())
            }
        }
        driver.execute(null, "UPDATE nativeEntry SET signed = NULL WHERE entryId = ?", 1) {
            bindBytes(0, entries[1].toByteArray())
        }
        driver.execute(null, "DELETE FROM nativePayload WHERE entryId = ?", 1) {
            bindBytes(0, entries[2].toByteArray())
        }
        driver.execute(null, "UPDATE nativePayload SET state = 'unreadable' WHERE entryId = ?", 1) {
            bindBytes(0, entries[3].toByteArray())
        }
        // A coincidentally matching position for a missing or unreadable payload must
        // never set its bit. Both displaced payloads still need to be found by id.
        listOf(2, 3).forEachIndexed { i, target ->
            driver.execute(null, "UPDATE nativePayload SET rowid = ? WHERE entryId = ?", 2) {
                bindLong(0, positions[target])
                bindBytes(1, entries[i].toByteArray())
            }
        }
        driver.execute(null, "UPDATE nativeEntry SET what = NULL WHERE entryId = ?", 1) {
            bindBytes(0, entries[4].toByteArray())
        }
    }
}
