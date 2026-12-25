package com.artemchep.keyguard.provider.nativeaccount.share

import app.cash.sqldelight.db.QueryResult
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeKind
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeLimits
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeMailboxFetch
import com.artemchep.keyguard.provider.nativeaccount.sync.TestMail
import com.artemchep.keyguard.provider.nativeaccount.sync.handOverByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.makeItem
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days

class NativeWaitingIntakeTest {
    private val cast = cast()
    private val reader = cast.h2
    private val writer = cast.a1
    private val other = cast.b1
    private val entries = IntakeKind.Entries
    private val first = Id.of(ByteArray(32) { 1 })
    private val second = Id.of(ByteArray(32) { 2 })

    init {
        settleRecorded(cast.devices)
        reader.now += 1.days
    }

    private fun note(): Bundle {
        writer.saved(NativeChange.NewItem(noteRow("Waiting"), cast.family.toString()))
        val row = handOverByHand(writer, reader).bundles.flatMap { it.entries }.single()
        return Bundle(removals = mapOf(cast.host to listOf(first)), entries = listOf(row))
    }

    @Test
    fun `a rewrite reserves just the new ids and copied payload or keeps the old row unchanged`() {
        val full = note()
        val row = full.entries.single()
        val bare = full.copy(entries = listOf(row.copy(payload = null)))
        takeByHand(reader, other, bare)
        assertEquals(71L, reader.intakeOf(cast.ben, entries))
        takeByHand(reader, writer, full)
        assertEquals(2L, reader.inboxCount())
        val prior = reader.intakeOf(cast.ann, entries)
        val growth = checkNotNull(row.payload).size.toLong() + 34
        val update = full.copy(removals = mapOf(cast.host to listOf(second)))
        reader.now += 1.days
        reader.intakeLimits = IntakeLimits(entries = growth)
        reader.useUp(cast.ben, entries, 1)
        val refused = takeByHand(reader, other, update)
        assertTrue(refused.putOff)
        assertFalse(refused.senderSpent)
        assertEquals(1L, reader.intakeOf(cast.ben, entries))
        assertEquals(0L, reader.intakeOf(cast.ann, entries))
        assertEquals(full.entriesWeigh() + row.header.size + 71L, prior)
        val kept = reader.rows(
            "SELECT payload IS NOT NULL FROM nativeInbox WHERE accountId = ? AND giver = x'${other.device}'",
            1,
        )
        assertEquals(listOf("0"), kept)
        reader.restart()
        assertTrue(takeByHand(reader, other, update).putOff)
        reader.now += 1.days
        assertFalse(takeByHand(reader, other, update).putOff)
        assertEquals(growth, reader.intakeOf(cast.ben, entries))
        assertFalse(takeByHand(reader, other, full).putOff)
        assertEquals(growth, reader.intakeOf(cast.ben, entries))
        assertEquals(0L, reader.intakeOf(cast.ann, entries))
    }

    @Test
    fun `a standalone payload waits in one column and wakes at no new cost`() {
        val row = note().entries.single()
        val payload = checkNotNull(row.payload)
        takeByHand(reader, writer, Bundle(entries = listOf(row.copy(payload = null))))
        val cut = cast.h1.hostRemove(RemovalTarget.DeviceCut(cast.c1.device))
        val bundle = Bundle(removals = mapOf(cast.host to listOf(cut)), payloads = listOf(payload))
        reader.now += 1.days
        takeByHand(reader, writer, bundle)
        val stored = reader.rows(
            "SELECT length(bytes), payload IS NULL FROM nativeInbox WHERE accountId = ? AND kind = 'payload'",
            2,
        )
        assertEquals(listOf("${payload.size}|1"), stored)
        assertEquals(payload.size + 71L, reader.intakeOf(cast.ann, entries))
        reader.restart()
        takeByHand(reader, writer, bundle)
        val proof = cast.h1.locked { PublicBytes(checkNotNull(cast.h1.store().statementBytes(cut))) }
        takeByHand(reader, cast.h1, Bundle(statements = listOf(proof)))
        assertEquals(0L, reader.inboxCount())
        assertEquals(payload.size + 71L, reader.intakeOf(cast.ann, entries))
        assertTrue(payload.toByteArray().toHexString().uppercase() in reader.payloadsHeld())
    }

    /** Cap this test database only, leaving 32 new pages for the removal and the wake. */
    @Test
    fun `a host removal still wakes two waiting copies with limited database space`() {
        val cut = cast.h1.hostRemove(RemovalTarget.DeviceCut(cast.c1.device))
        val bundle = note().copy(removals = mapOf(cast.host to listOf(cut)))
        takeByHand(reader, writer, bundle)
        takeByHand(reader, other, bundle)
        assertEquals(2L, reader.inboxCount())
        val paid = reader.intakeRows()
        val proof = cast.h1.locked { PublicBytes(checkNotNull(cast.h1.store().statementBytes(cut))) }
        fun pragma(name: String) = reader.driver.executeQuery(
            identifier = null,
            sql = "PRAGMA $name",
            mapper = { cursor ->
                check(cursor.next().value)
                QueryResult.Value(checkNotNull(cursor.getLong(0)))
            },
            parameters = 0,
        ).value
        val limit = pragma("page_count") + 32
        assertEquals(limit, pragma("max_page_count = $limit"))
        val result = takeByHand(reader, cast.h1, Bundle(statements = listOf(proof)))
        assertFalse(result.putOff)
        assertTrue(cut in reader.locked { reader.store().statements().statements })
        assertEquals(0L, reader.inboxCount())
        assertEquals(paid, reader.intakeRows())
        assertTrue(pragma("page_count") <= limit)
    }

    @Test
    fun `a second giver's mail waits until the copy fits and leaves the first giver's row intact`() {
        val bundle = note()
        takeByHand(reader, writer, bundle)
        val limit = bundle.entriesWeigh() + 71
        reader.now += 1.days
        reader.intakeLimits = IntakeLimits(entries = limit)
        reader.useUp(cast.ben, entries, 1)
        reader.restart()
        val mail = TestMail()
        mail.put(other, reader, listOf(makeItem(other, reader, bundle)))
        val fetch = NativeMailboxFetch(reader.manager, reader.primitives, reader.sessions, reader.clock)
        fun round() = runBlocking { fetch.round(reader.accountId, mail.mailbox, mail.ticket, mail.limits) }
        round()
        assertEquals(1, mail.slot(other, reader).size)
        assertEquals(1L, reader.inboxCount())
        assertEquals(1L, reader.intakeOf(cast.ben, entries))
        reader.now += 1.days
        round()
        assertTrue(mail.slot(other, reader).isEmpty())
        assertEquals(2L, reader.inboxCount())
        assertEquals(limit, reader.intakeOf(cast.ben, entries))
        assertEquals(0L, reader.intakeOf(cast.ann, entries))
    }
}
