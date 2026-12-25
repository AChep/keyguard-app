package com.artemchep.keyguard.provider.nativeaccount.share

import app.cash.sqldelight.db.QueryResult
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.codec.Ask
import com.artemchep.keyguard.feature.nativeaccount.codec.AskKind
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.BundleEntry
import com.artemchep.keyguard.feature.nativeaccount.codec.CborBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.CborMap
import com.artemchep.keyguard.feature.nativeaccount.codec.CborText
import com.artemchep.keyguard.feature.nativeaccount.codec.CborUInt
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.Entries
import com.artemchep.keyguard.feature.nativeaccount.codec.HeaderObject
import com.artemchep.keyguard.feature.nativeaccount.codec.NamedHeader
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.codec.encodeCbor
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeKind
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pass.PayloadState
import com.artemchep.keyguard.feature.nativeaccount.write.ChangeRequest
import com.artemchep.keyguard.feature.nativeaccount.write.EntryWriter
import com.artemchep.keyguard.feature.nativeaccount.write.Finished
import com.artemchep.keyguard.feature.nativeaccount.write.WriteKey
import com.artemchep.keyguard.feature.nativeaccount.write.WritePlace
import com.artemchep.keyguard.feature.nativeaccount.write.WritePlan
import com.artemchep.keyguard.feature.nativeaccount.write.WriteValue
import com.artemchep.keyguard.feature.nativeaccount.write.planChange
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeFetchRound
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeHanding
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeMailboxFetch
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.TestMail
import com.artemchep.keyguard.provider.nativeaccount.sync.deviceSigner
import com.artemchep.keyguard.provider.nativeaccount.sync.entryNaming
import com.artemchep.keyguard.provider.nativeaccount.sync.entryWithWaitingPayload
import com.artemchep.keyguard.provider.nativeaccount.sync.entryWithWaitingWhat
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.handOverByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.intakeBytes
import com.artemchep.keyguard.provider.nativeaccount.sync.laterFormatObject
import com.artemchep.keyguard.provider.nativeaccount.sync.leaving
import com.artemchep.keyguard.provider.nativeaccount.sync.makeItem
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.sessionOf
import com.artemchep.keyguard.provider.nativeaccount.sync.settle
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.withWaitingPayload
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours

/**
 * What waits, told from the rest by the keys the device holds once an arrival's statements are
 * taken: neither counted, nor kept, nor refused, each
 * entry on its own; and a session told of it settles though the same bundle asks for something.
 */
@Suppress("TooManyFunctions") // One test for each way an object waits.
class NativeWaitingArrivalTest {
    /** A host and a guest with edit on Family, synced, with an item of the host's there. */
    private class Shared(
        val host: SyncDevice,
        val guest: SyncDevice,
        val family: Id,
        val cipherId: String,
    )

    private fun shared(): Shared {
        val host = shareableHost("H")
        val family = host.createCollection("Family")
        val guest = inviteGuest(host, "Ann")
        assertIs<NativeHostAnswer.Signed>(host.grant(family, guest.person, GrantLevel.Edit))
        val row = noteRow("Shared", notes = "Before")
        host.saved(NativeChange.NewItem(row, family.toString()))
        settle(listOf(host, guest))
        return Shared(host, guest, family, row.cipherId)
    }

    /**
     * Work, a collection the guest has no key of, with an item of the host's in it, and an entry
     * of that item whose payload waits; then the grant that gives the guest the key. Gives what
     * the host hands the guest now, as one bundle, and the entry.
     */
    private fun Shared.keyBesideWaitingPayload(): Pair<Bundle, Pair<PublicBytes, PublicBytes>> {
        val work = host.createCollection("Work")
        val row = noteRow("At work", notes = "Before")
        host.saved(NativeChange.NewItem(row, work.toString()))
        val entry = host.entryWithWaitingPayload(work, row.cipherId, size = WAITING_BYTES)
        assertIs<NativeHostAnswer.Signed>(host.grant(work, guest.person, GrantLevel.Edit))
        val all = handOverByHand(host, guest).bundles.reduce(Bundle::plus)
        return all to entry
    }

    private fun SyncDevice.inboxPayloads(): String =
        rows("SELECT count(*) FROM nativeInbox WHERE accountId = ? AND payload IS NOT NULL", 1).single()

    @Test
    fun `a payload that waits, beside the grant that gives its key, is neither counted nor kept`() {
        val shared = shared()
        val guest = shared.guest
        val (all, entry) = shared.keyBesideWaitingPayload()
        val id = Entries(guest.primitives).idOf(entry.first.toByteArray())
        val counted = guest.intakeBytes()

        val bundle = all.copy(entries = all.entries + BundleEntry(entry.first, payload = entry.second))
        val answer = takeByHand(guest, shared.host, bundle)
        assertEquals(0, answer.refused)
        assertTrue(id in answer.waiting, "The entry whose payload waits is not told.")
        guest.locked {
            assertNotNull(guest.store().headerBytes(id))
            assertEquals(PayloadState.Absent, guest.store().payload(id))
        }
        assertEquals("0", guest.inboxPayloads())
        val more = guest.intakeBytes() - counted
        assertTrue(more < WAITING_BYTES, "$more bytes counted.")
    }

    @Test
    fun `a payload that waits, beside its key, of a header that waits for its predecessor, is not kept in the inbox`() {
        val shared = shared()
        val guest = shared.guest
        val (all, entry) = shared.keyBesideWaitingPayload()
        val id = Entries(guest.primitives).idOf(entry.first.toByteArray())
        val counted = guest.intakeBytes()

        // The statements alone, and the entry: the item's first entry, its predecessor, is not handed.
        val row = BundleEntry(entry.first, payload = entry.second)
        val bundle = Bundle(statements = all.statements, entries = listOf(row))
        val answer = takeByHand(guest, shared.host, bundle)
        assertEquals(0, answer.refused)
        assertTrue(id in answer.waiting, "The entry whose payload waits is not told.")
        assertTrue(guest.inboxCount() > 0, "The header does not wait for its predecessor.")
        assertEquals("0", guest.inboxPayloads(), "The inbox keeps a payload this build cannot read.")
        val more = guest.intakeBytes() - counted
        assertTrue(more < WAITING_BYTES, "$more bytes counted.")
    }

    @Test
    fun `a payload kept in the inbox before its key is let go when the key comes and the header still waits`() {
        val shared = shared()
        val guest = shared.guest
        val (all, entry) = shared.keyBesideWaitingPayload()
        val hex = Entries(guest.primitives).idOf(entry.first.toByteArray()).toByteArray().toHexString()
        val sql = "SELECT receivedAt FROM nativeInbox WHERE accountId = ? AND objectId = x'$hex'"
        val receivedAt = { guest.rows(sql, 1) }

        // Before the key: the header and its payload wait in the inbox, the payload not yet told from the rest.
        takeByHand(guest, shared.host, Bundle(entries = listOf(BundleEntry(entry.first, payload = entry.second))))
        assertEquals("1", guest.inboxPayloads(), "The payload does not wait in the inbox before its key.")
        val came = receivedAt()
        assertEquals(1, came.size)

        // The grant brings the key, later: the header still waits for its predecessor, which is not handed.
        guest.now = guest.now + 1.hours
        val id = Entries(guest.primitives).idOf(entry.first.toByteArray())
        val expected = id.toByteArray()
        var headerReads = 0
        val counted = object : NativeAccountCrypto by testNativeCrypto {
            override fun sha256(data: ByteArray): ByteArray = testNativeCrypto.sha256(data).also {
                if (it.contentEquals(expected)) headerReads++
            }
        }
        guest.primitives = Primitives(counted)
        val answer = takeByHand(guest, shared.host, Bundle(statements = all.statements))
        assertTrue(id in answer.waiting)
        assertEquals(1, headerReads)
        assertEquals("0", guest.inboxPayloads(), "The inbox keeps a payload this build cannot read.")
        assertEquals(came, receivedAt(), "The header that still waits lost when it came.")
    }

    @Test
    fun `a header whose sealed what waits is left out with its payload, neither refused nor counted`() {
        val shared = shared()
        val guest = shared.guest
        val (header, payload) = shared.host.entryWithWaitingWhat(shared.family, shared.cipherId)
        val id = Entries(guest.primitives).idOf(header.toByteArray())
        val counted = guest.intakeBytes()

        val answer = takeByHand(guest, shared.host, Bundle(entries = listOf(BundleEntry(header, payload = payload))))
        assertEquals(0, answer.refused, "A header whose what waits is refused.")
        assertTrue(id in answer.waiting, "The header whose what waits is not told.")
        guest.locked { assertNull(guest.store().headerBytes(id)) }
        assertEquals(0L, guest.inboxCount())
        assertEquals(counted, guest.intakeBytes(), "What waits was counted.")
    }

    @Test
    fun `a payload that came alone is judged for each header that names it - one waiting hides no other`() {
        val shared = shared()
        val (host, guest) = shared.host to shared.guest
        val work = host.createCollection("Work")
        val row = noteRow("At work")
        host.saved(NativeChange.NewItem(row, work.toString()))
        assertIs<NativeHostAnswer.Signed>(host.grant(work, guest.person, GrantLevel.Edit))
        settle(listOf(host, guest))
        // A: its payload waits. B, of another collection: names the same bytes as its payload,
        // which do not open under its key.
        val (a, payload) = host.entryWithWaitingPayload(shared.family, shared.cipherId)
        val b = host.entryNaming(work, row.cipherId, payload)
        val entries = Entries(guest.primitives)
        val (idA, idB) = entries.idOf(a.toByteArray()) to entries.idOf(b.toByteArray())
        takeByHand(guest, host, Bundle(entries = listOf(BundleEntry(a), BundleEntry(b))))
        guest.locked {
            assertNotNull(guest.store().headerBytes(idA))
            assertNotNull(guest.store().headerBytes(idB))
        }

        val answer = takeByHand(guest, host, Bundle(payloads = listOf(payload)))
        assertEquals(setOf(idA), answer.waiting)
        assertEquals(setOf(idB), answer.payloads, "The payload was not matched to the header it does not wait for.")
        val hexB = idB.toByteArray().toHexString()
        val stored = guest.rows(
            "SELECT count(*) FROM nativePayload WHERE accountId = ? AND entryId = x'$hexB'",
            1,
        )
        assertEquals(listOf("1"), stored, "B's payload, which does not open, is not stored as unreadable.")
        guest.locked { assertEquals(PayloadState.Absent, guest.store().payload(idA)) }
    }

    /**
     * TEST ONLY: as [entryWithWaitingPayload], an entry of [this] device's in its person's private
     * part, of a new item there: its payload sealed under the private part's key, and holding a
     * field this build does not know that is needed. The device does not store it. Header and payload.
     */
    private fun SyncDevice.privateEntryWithWaitingPayload(): Pair<PublicBytes, PublicBytes> = locked {
        val store = store()
        val item = checkNotNull(ItemIds.item(java.util.UUID.randomUUID().toString()))
        val path = FieldPath("/notes")
        val time = now.toEpochMilliseconds().toULong()
        val request = ChangeRequest(WritePlace.PrivatePart, item, time, listOf(path), emptyList())
        val change = assertIs<WritePlan.Planned>(planChange(store, request, store::lastWritten)).change
        val key = assertIs<WriteKey.OfPrivatePart>(checkNotNull(store.writeKey(change)))
        try {
            val device = deviceSigner()
            val entries = Entries(primitives)
            val value = WriteValue(path, text("Of a later format"), emptyList())
            val written = assertIs<Finished.Written>(EntryWriter(primitives).finish(change, listOf(value), key, device))
            val header = assertIs<Read.Ok<HeaderObject>>(entries.read(written.entries.single().header)).value
            val place = header.fields.place
            // `KDF(person's sealing secret, "private-part", acct ‖ person, 32)`, the person standing
            // for the collection in the working keys; the person is the `auth`.
            val person = place.auth.toByteArray()
            val secret = primitives.kdf(key.sealingSecret, "private-part", place.acct.toByteArray() + person, 32)
            val payloadKey = primitives.kdf(secret, "key/payload", person + place.gen.toByteArray(), 32)
            secret.fill(0)
            withWaitingPayload(header, payloadKey, text("L".repeat(16)), device)
        } finally {
            key.sealingSecret.fill(0)
        }
    }

    @Test
    fun `a payload that waits, which came alone from a device that may not hand it, is refused - not left out`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        settle(listOf(a, b, c))
        // An entry of the person's private part whose payload waits: B holds its header.
        val (header, payload) = a.privateEntryWithWaitingPayload()
        val id = Entries(b.primitives).idOf(header.toByteArray())
        takeByHand(b, a, Bundle(entries = listOf(BundleEntry(header))))
        b.locked { assertNotNull(b.store().headerBytes(id)) }
        // C is removed: no active device of the person, it may not hand B what of the private part.
        runBlocking { a.removeDevice(c.device) }
        settle(listOf(a, b))

        val answer = takeByHand(b, c, Bundle(payloads = listOf(payload)))
        assertEquals(1, answer.refused, "The payload its giver may not hand was not refused.")
        assertTrue(id !in answer.waiting, "The payload its giver may not hand was left out as waiting.")
        b.locked { assertEquals(PayloadState.Absent, b.store().payload(id)) }
    }

    @Test
    fun `a named header that waits is left out with its deviceAdd, not refused, and its row is taken`() {
        val shared = shared()
        val (host, guest) = shared.host to shared.guest
        val row = noteRow("Fresh")
        host.saved(NativeChange.NewItem(row, shared.family.toString()))
        val handed = handOverByHand(host, guest).bundles.reduce(Bundle::plus)
        val named = laterFormatObject(size = 64, seed = 7)
        val deviceAdd = laterFormatObject(size = 64, seed = 8)
        val first = handed.entries.first()
        val bundle = handed.copy(
            entries = listOf(first.copy(named = first.named + NamedHeader(named, deviceAdd))) + handed.entries.drop(1),
        )
        val counted = guest.intakeBytes()

        val answer = takeByHand(guest, host, bundle)
        assertEquals(0, answer.refused)
        assertTrue(Entries(guest.primitives).idOf(named.toByteArray()) in answer.waiting)
        assertEquals("Fresh", assertNotNull(guest.cipher(row.cipherId)).data_.name)
        guest.locked { assertNull(guest.store().headerBytes(Entries(guest.primitives).idOf(named.toByteArray()))) }
        assertTrue(guest.intakeBytes() - counted < BESIDE_BYTES)
    }

    @Test
    fun `a waiting end beside an ask - the session is told what waits and settles`() {
        val shared = shared()
        val (host, guest) = shared.host to shared.guest
        val later = laterFormatObject(size = 64, seed = 9)
        val statementId = Statements(host.primitives).idOf(later.toByteArray())
        val ask = Ask(AskKind.Header, Id.of(testNativeCrypto.randomBytes(32)))
        val bundle = Bundle(statements = listOf(later), asks = listOf(ask))
        val ends = checkNotNull(
            host.locked { NativeHanding(host.primitives).view(it, host.accountId, guest.device, host.now) },
        ).ends
        // A later build counts its statement of a later format among the host's.
        val hosts = ends.statements.getValue(host.person)
            .let { it.copy(tips = it.tips + statementId, count = it.count + 1u) }
        val shown = Ends.of(ends.statements + (host.person to hosts), ends.chains)
        // A later build: its Hello's digest is not the guest's, its ends name its statement of a later
        // format, and its bundle, with an ask, comes last: the hand-over the ask wants is asked for
        // before the bundle is judged, and nothing comes after it.
        var done = false
        val run = sessionOf(host, guest) { message ->
            if (done || message !is SessionMessage.Hello) return@sessionOf listOf(message)
            done = true
            listOf(
                message.copy(digest = PublicBytes(testNativeCrypto.randomBytes(32))),
                SessionMessage.EndsPart(shown, more = false),
                SessionMessage.BundlePart(bundle, more = false),
            )
        }
        assertEquals(emptyMap(), run.ends)
        assertTrue(guest.name in run.settled, "The guest's side did not settle: it forgot what waits.")
    }

    @Test
    fun `a name record and a recovery box this build cannot read are neither stored nor refused`() {
        val shared = shared()
        val (host, guest) = shared.host to shared.guest
        val counted = guest.intakeBytes()
        val names = guest.rows("SELECT count(*) FROM nativeName WHERE accountId = ?", 1)
        val boxes = guest.rows("SELECT count(*) FROM nativeBox WHERE accountId = ?", 1)
        val bundle = Bundle(names = listOf(waitingName()), boxes = listOf(laterFormatObject(64, seed = 12)))
        val answer = takeByHand(guest, host, bundle)
        assertEquals(0, answer.refused, "What waits was refused.")
        assertEquals(names, guest.rows("SELECT count(*) FROM nativeName WHERE accountId = ?", 1))
        assertEquals(boxes, guest.rows("SELECT count(*) FROM nativeBox WHERE accountId = ?", 1))
        assertEquals(counted, guest.intakeBytes())
    }

    /** Key 4 is an unknown required field in this name record. */
    private fun waitingName(): PublicBytes {
        val name = mapOf(1uL to CborBytes(ByteArray(16) { 7 }), 2uL to CborText("Later"), 4uL to CborUInt(1uL))
        return PublicBytes(encodeCbor(CborMap(name)))
    }

    @Test
    fun `a name record with a required field keeps its mailbox item beside a readable entry`() {
        assertRecordWaits(Bundle(names = listOf(waitingName())))
    }

    @Test
    fun `a later recovery box keeps its mailbox item beside a readable entry`() {
        assertRecordWaits(Bundle(boxes = listOf(laterFormatObject(64, seed = 12))))
    }

    private fun assertRecordWaits(record: Bundle) {
        val shared = shared()
        val (host, guest) = shared.host to shared.guest
        val fresh = noteRow("Fresh")
        host.saved(NativeChange.NewItem(fresh, shared.family.toString()))
        val item = leaving(host, guest).items.single().bundle + record
        assertFalse(item.ends.isEmpty)
        val mail = TestMail()
        mail.put(host, guest, listOf(makeItem(host, guest, item)))
        val counted = guest.intakeOf(host.person, IntakeKind.Statements)
        val told = mutableListOf<Ends>()
        val fetch = NativeMailboxFetch(
            guest.manager,
            guest.primitives,
            guest.sessions,
            guest.clock,
            ends = { _, _, _, ends, _, _ ->
                told += ends
                if (told.size == 1) error("Could not store the giver's ends.")
            },
        )
        fun round() = runBlocking { fetch.round(guest.accountId, mail.mailbox, mail.ticket, mail.limits) }

        // The entry commits before the ends. If storing them fails, the item must still be fetched.
        assertFailsWith<IllegalStateException> { round() }
        assertEquals("Fresh", assertNotNull(guest.cipher(fresh.cipherId)).data_.name)
        assertEquals(NativeFetchRound(taken = 1, left = 1), round())
        assertEquals(listOf(item.ends, item.ends), told)
        assertEquals(NativeFetchRound(), round())
        assertEquals(2, mail.requests("GET"))
        assertEquals(0, mail.requests("DELETE"))
        assertEquals(1, mail.slot(host, guest).size)
        assertEquals(counted, guest.intakeOf(host.person, IntakeKind.Statements))
        guest.checkAgainstRebuild()
    }

    @Test
    fun `malformed names and boxes are refused and do not hold a readable entry on the relay`() {
        val shared = shared()
        val (host, guest) = shared.host to shared.guest
        val fresh = noteRow("Fresh")
        host.saved(NativeChange.NewItem(fresh, shared.family.toString()))
        val invalid = listOf(PublicBytes(byteArrayOf(0)))
        val item = leaving(host, guest).items.single().bundle.copy(names = invalid, boxes = invalid)
        val mail = TestMail()
        mail.put(host, guest, listOf(makeItem(host, guest, item)))
        val fetch = NativeMailboxFetch(guest.manager, guest.primitives, guest.sessions, guest.clock)
        val round = runBlocking { fetch.round(guest.accountId, mail.mailbox, mail.ticket, mail.limits) }
        assertEquals(NativeFetchRound(taken = 1, refused = 2, changed = true), round)
        assertEquals("Fresh", assertNotNull(guest.cipher(fresh.cipherId)).data_.name)
        assertTrue(mail.slot(host, guest).isEmpty())
    }

    @Test
    fun `any number of objects that wait makes the device store nothing - no row of any table grows`() {
        val shared = shared()
        val (host, guest) = shared.host to shared.guest
        val before = guest.tableCounts()
        repeat(ROUNDS) { round ->
            val statements = (0 until MANY).map { laterFormatObject(64, seed = 1_000 * round + it) }
            val headers = (0 until MANY).map { BundleEntry(laterFormatObject(64, seed = 1_000 * round + MANY + it)) }
            val records = (0 until MANY).map { laterFormatObject(64, seed = 1_000 * round + 2 * MANY + it) }
            val answer = takeByHand(guest, host, Bundle(statements = statements, entries = headers, boxes = records))
            assertEquals(0, answer.refused)
        }
        assertEquals(before, guest.tableCounts())
    }

    /** The count of rows of each native table of [this] device's database. */
    private fun SyncDevice.tableCounts(): Map<String, String> {
        val tables = strings("SELECT name FROM sqlite_master WHERE type = 'table' AND name LIKE 'native%'")
        return tables.associateWith { table -> strings("SELECT count(*) FROM $table").single() }
    }

    private fun SyncDevice.strings(sql: String): List<String> = driver.executeQuery(
        identifier = null,
        sql = sql,
        mapper = { cursor ->
            val rows = mutableListOf<String>()
            while (cursor.next().value) rows += cursor.getString(0).orEmpty()
            QueryResult.Value(rows)
        },
        parameters = 0,
    ).value

    private companion object {
        /** A payload that waits: more than all that is taken beside it. */
        const val WAITING_BYTES = 100_000

        const val ROUNDS = 3
        const val MANY = 50

        /** Far more than the named header and the `deviceAdd` beside it. */
        const val BESIDE_BYTES = 10_000L
    }
}
