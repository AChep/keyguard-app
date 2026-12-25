package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.BundleEntry
import com.artemchep.keyguard.feature.nativeaccount.codec.Entries
import com.artemchep.keyguard.feature.nativeaccount.codec.HeaderObject
import com.artemchep.keyguard.feature.nativeaccount.codec.NamedHeader
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementObject
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.give.WaitsFor
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.TEST_NOW
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * What waits and what is judged again, with two devices joined by hand, and the rows that
 * another account of the vault owns.
 */
@Suppress("TooManyFunctions") // One test for each way an object waits, and their helpers.
class NativeWaitingTest {
    private val a = firstDevice("A")
    private val b = pairDevice(a, "B")

    init {
        settle(listOf(a, b))
    }

    private fun header(row: BundleEntry): HeaderObject =
        assertIs<Read.Ok<HeaderObject>>(Entries(b.primitives).read(row.header.toByteArray())).value

    private fun idOf(row: BundleEntry): Id = header(row).id

    /** An item on A, written [edits] times after it was made: the rows A hands B of it, in A's order. */
    private fun item(edits: Int): Pair<String, List<BundleEntry>> {
        val item = noteRow("Item", notes = "Value 0")
        a.saved(NativeChange.NewItem(item))
        repeat(edits) { index ->
            val value = NativePartChange.Set("/notes", text("Value ${index + 1}"))
            a.saved(NativeChange.Parts(item.cipherId, listOf(value)))
        }
        return item.cipherId to handOverByHand(a, b).bundles.flatMap { it.entries }
    }

    private fun receivedAt(
        table: String,
        entry: Id,
    ): Long {
        val hex = entry.toString().uppercase()
        val sql = "SELECT receivedAt FROM $table WHERE accountId = ? AND hex(entryId) = '$hex'"
        return b.rows(sql, 1).single().toLong()
    }

    @Test
    fun `a payload taken for a header that a later row brings is stored after that header`() {
        val (_, rows) = item(edits = 2)
        val (one, two) = rows.takeLast(2)
        assertEquals(idOf(one), header(two).fields.place.prev)
        val deviceAdd = PublicBytes(checkNotNull(a.locked { a.store().statementBytes(a.device) }))
        // The first came before its own predecessor; the second names it in `replaces` and
        // carries its header.
        val bundle = Bundle(entries = listOf(one, two.copy(named = listOf(NamedHeader(one.header, deviceAdd)))))
        val taken = takeByHand(b, a, bundle)
        assertEquals(0, taken.refused)
        assertNotNull(b.locked { b.store().headerBytes(idOf(one)) })
        assertNotNull(b.locked { b.store().payloadBytes(idOf(one)) })
    }

    @Test
    fun `a header that waits and is offered again with its payload keeps the payload`() {
        val (cipherId, rows) = item(edits = 1)
        val second = rows.last()
        val first = rows.single { idOf(it) == header(second).fields.place.prev }
        assertNotNull(second.payload)
        takeByHand(b, a, Bundle(entries = listOf(second.copy(payload = null))))
        assertEquals(1L, b.inboxCount())
        takeByHand(b, a, Bundle(entries = listOf(second)))
        assertEquals(1L, b.inboxCount())
        // What it waited for.
        takeByHand(b, a, Bundle(entries = listOf(first)))
        assertEquals(0L, b.inboxCount())
        assertNotNull(b.locked { b.store().payloadBytes(idOf(second)) })
        assertEquals("Value 1", assertNotNull(b.cipher(cipherId)).data_.notes)
    }

    @Test
    fun `what waited is stored with the time it came, not the time it woke`() {
        val (_, rows) = item(edits = 1)
        val second = rows.last()
        val first = rows.single { idOf(it) == header(second).fields.place.prev }
        val came = TEST_NOW + 1.hours
        b.now = came
        takeByHand(b, a, Bundle(entries = listOf(second)))
        b.now = came + 2.hours
        takeByHand(b, a, Bundle(entries = listOf(first)))
        assertEquals(0L, b.inboxCount())
        assertEquals(came.toEpochMilliseconds(), receivedAt("nativeEntry", idOf(second)))
        assertEquals(came.toEpochMilliseconds(), receivedAt("nativePayload", idOf(second)))
        assertEquals((came + 2.hours).toEpochMilliseconds(), receivedAt("nativeEntry", idOf(first)))
    }

    @Test
    fun `an object offered again waits with the removals both of its offers named, in either order`() {
        val signer = a.device
        val r1 = Id.of(ByteArray(32) { 1 })
        val r2 = Id.of(ByteArray(32) { 2 })
        val orders = listOf(
            // First R1, then its payload with R1 and R2; and R2, then R1.
            mapOf(signer to listOf(r1)) to mapOf(signer to listOf(r1, r2)),
            mapOf(signer to listOf(r2)) to mapOf(signer to listOf(r1)),
        )
        val seen = HashSet<Id>()
        orders.forEachIndexed { index, (first, second) ->
            // The rows of a new item, offered by the same giver twice: first without payloads.
            val rows = item(edits = 0).second.filter { seen.add(idOf(it)) }
            assertTrue(rows.isNotEmpty())
            takeByHand(b, a, Bundle(removals = first, entries = rows.map { it.copy(payload = null) }))
            takeByHand(b, a, Bundle(removals = second, entries = rows))
            rows.filter { it.payload != null }.forEach { row ->
                val waiting = b.locked { database ->
                    NativeInboxStore(database, b.accountId).get(a.device, NativeInboxKind.Entry, idOf(row))
                }
                assertEquals(setOf(r1, r2), assertNotNull(waiting).removals.getValue(signer).toSet(), "Order $index.")
                assertNotNull(waiting.payload)
            }
        }
    }

    @Test
    fun `a header that waits with its payload and comes again without it beside what it waited for keeps both`() {
        val (cipherId, rows) = item(edits = 1)
        val second = rows.last()
        val first = rows.single { idOf(it) == header(second).fields.place.prev }
        assertNotNull(second.payload)
        val came = TEST_NOW + 1.hours
        b.now = came
        takeByHand(b, a, Bundle(entries = listOf(second)))
        assertEquals(1L, b.inboxCount())
        // The same giver offers it again, without its payload, beside the header it waited for.
        b.now = came + 2.hours
        takeByHand(b, a, Bundle(entries = listOf(first, second.copy(payload = null))))
        assertEquals(0L, b.inboxCount())
        assertNotNull(b.locked { b.store().payloadBytes(idOf(second)) }, "The payload that waited was lost.")
        assertEquals(came.toEpochMilliseconds(), receivedAt("nativeEntry", idOf(second)))
        assertEquals(came.toEpochMilliseconds(), receivedAt("nativePayload", idOf(second)))
        assertEquals("Value 1", assertNotNull(b.cipher(cipherId)).data_.notes)
    }

    @Test
    fun `a statement that waited is stored with the time it came, not the time it woke`() {
        val item = noteRow("One")
        a.saved(NativeChange.NewItem(item))
        settle(listOf(a, b))
        assertIs<NativeHostAnswer.Signed>(a.purge(listOf(a.read(item.cipherId))))
        val held = b.locked { b.store().statements().statements.keys }
        val codec = Statements(b.primitives)
        val purge = handOverByHand(a, b).bundles.flatMap { it.statements }
            .map { assertIs<Read.Ok<StatementObject>>(codec.read(it.toByteArray())).value }
            .single { it.id !in held }
        // It waited in the inbox since it came, as a statement whose signer was not held yet
        // waits; the next arrival of a statement takes it.
        val came = TEST_NOW + 1.hours
        b.locked { database ->
            val bytes = purge.toByteArray()
            val kind = NativeInboxKind.Statement
            val waiting = NativeWaiting(a.device, kind, purge.id, bytes, null, null, emptyMap(), asked = false)
            NativeInboxStore(database, b.accountId).put(waiting, setOf(WaitsFor.Statement), came)
        }
        b.now = came + 2.hours
        // A statement B holds already: an arrival that offers none reads nothing that waits.
        val offered = PublicBytes(checkNotNull(b.locked { b.store().statementBytes(a.device) }))
        takeByHand(b, a, Bundle())
        assertEquals(1L, b.inboxCount())
        takeByHand(b, a, Bundle(statements = listOf(offered)))
        assertEquals(0L, b.inboxCount())
        val hex = purge.id.toString().uppercase()
        val sql = "SELECT receivedAt FROM nativeStatement WHERE accountId = ? AND hex(statementId) = '$hex'"
        assertEquals(came.toEpochMilliseconds(), b.rows(sql, 1).single().toLong())
    }

    @Test
    fun `a long chain whose links wait with two givers is taken whole after the one arrival it waited for`() {
        val c = pairDevice(a, "C")
        // B holds C's deviceAdd: C is a giver it takes from.
        settle(listOf(a, b))
        val items = List(CHAIN) { noteRow("Link $it") }
        a.saved(*items.map { NativeChange.NewItem(it) }.toTypedArray())
        val rows = handOverByHand(a, b).bundles.flatMap { it.entries }
        assertEquals(CHAIN, rows.size)
        val arrivals = NativeArrivals(b.primitives)
        fun offer(
            giver: SyncDevice,
            row: BundleEntry,
        ) = assertIs<NativeArrivalAnswer.Taken>(
            b.lockedTakingRemovals { database, removals ->
                val read = arrivals.read(Bundle(entries = listOf(row)))
                arrivals.takeIn(database, b.accountId, giver.device, read, emptySet(), b.now, removals)
            },
        )
        // Every link but the first, from A and from C in turn: each waits for the one before.
        rows.drop(1).forEachIndexed { index, row -> offer(if (index % 2 == 0) a else c, row) }
        assertEquals(CHAIN - 1L, b.inboxCount())
        offer(a, rows.first())
        assertEquals(0L, b.inboxCount())
        items.forEach { assertNotNull(b.cipher(it.cipherId)) }
        b.checkAgainstRebuild()
    }

    @Test
    fun `a folder whose id another account has is neither written nor filed into, by a pass or a rebuild`() {
        val folderId = Uuid.random().toString()
        val filed = noteRow("Filed").copy(folderId = folderId)
        a.saved(NativeChange.NewFolder(folder("", folderId, "Work")), NativeChange.NewItem(filed))
        assertEquals(folderId, assertNotNull(a.cipher(filed.cipherId)).folderId)
        // Another account of B's vault has a folder of that id.
        val other = "another account"
        b.locked { database ->
            database.accountQueries.insert(accountId = other, data = b.token.copy(id = other))
            val theirs = folder(other, folderId, "Theirs")
            database.folderQueries.insert(folderId = folderId, accountId = other, data = theirs)
        }
        // Each arrival is checked against a rebuild of the same facts.
        handOverByHand(a, b).bundles.forEach { takeByHand(b, a, it) }
        val row = assertNotNull(b.cipher(filed.cipherId))
        assertNull(row.folderId)
        val theirs = b.locked { it.folderQueries.getByFolderId(folderId).executeAsOne() }
        assertEquals(other, theirs.accountId)
        assertEquals("Theirs", theirs.data_.name)
    }

    private fun folder(
        accountId: String,
        folderId: String,
        name: String,
    ) = BitwardenFolder(
        accountId = accountId,
        folderId = folderId,
        revisionDate = Instant.fromEpochMilliseconds(0),
        service = BitwardenService(),
        name = name,
    )

    private companion object {
        /** The links of the long chain: more than the rounds an arrival once judged again. */
        const val CHAIN = 200
    }
}
