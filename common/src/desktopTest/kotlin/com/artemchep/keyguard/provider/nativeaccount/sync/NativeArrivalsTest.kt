package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.BundleEntry
import com.artemchep.keyguard.feature.nativeaccount.codec.Entries
import com.artemchep.keyguard.feature.nativeaccount.codec.HeaderObject
import com.artemchep.keyguard.feature.nativeaccount.codec.NamedHeader
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.give.PeerHas
import com.artemchep.keyguard.feature.nativeaccount.give.WaitsFor
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.nativeSnapshot
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What arrives, with two devices joined by hand: bundles made by the one and handed to the
 * other as values.
 */
@Suppress("TooManyFunctions") // One test for each way an arrival goes, and what makes their bundles.
class NativeArrivalsTest {
    private val a = firstDevice("A")
    private val b = pairDevice(a, "B")
    private val c = pairDevice(a, "C")

    init {
        settle(listOf(a, b, c))
    }

    /** A's device C removed on A, then a new item on A: its bundles toward B name the removal. */
    private fun removalAndItem(): Pair<String, Bundle> {
        assertIs<NativeHostAnswer.Signed>(runBlocking { a.removeDevice(c.device) })
        val item = noteRow("After the removal")
        a.saved(NativeChange.NewItem(item))
        val bundle = handOverByHand(a, b).bundles.single()
        assertTrue(bundle.statements.isNotEmpty() && bundle.entries.isNotEmpty())
        assertTrue(bundle.removals.isNotEmpty())
        return item.cipherId to bundle
    }

    @Test
    fun `a bundle whose removals the receiver lacks waits, and is taken when they arrive`() {
        val (item, bundle) = removalAndItem()
        val withoutStatements = bundle.copy(statements = emptyList())
        val waited = takeByHand(b, a, withoutStatements)
        assertEquals(0, waited.refused)
        assertNull(b.cipher(item))
        assertTrue(b.inboxCount() > 0)

        val taken = takeByHand(b, a, Bundle(statements = bundle.statements))
        assertTrue(taken.statementsChanged)
        assertNotNull(b.cipher(item))
        assertEquals(0L, b.inboxCount())
        assertSynced(a, b)
    }

    @Test
    fun `a private account keeps the waiting entry without the rejected deviceAdd beside it`() {
        val (item, bundle) = removalAndItem()
        val other = firstDevice("Other")
        val foreign = other.locked { PublicBytes(checkNotNull(other.store().statementBytes(other.device))) }
        other.driver.close()
        val rows = bundle.entries.map { it.copy(deviceAdd = foreign) }
        val answer = takeByHand(b, a, bundle.copy(statements = emptyList(), entries = rows))
        assertTrue(Statements(b.primitives).idOf(foreign.toByteArray()) in answer.refusedStatements)
        assertNull(b.cipher(item))
        assertTrue(b.inboxCount() > 0)
        val sql = "SELECT count(deviceAdd) FROM nativeInbox WHERE accountId = ?"
        assertEquals("0", b.rows(sql, 1).single())

        takeByHand(b, a, Bundle(statements = bundle.statements))
        assertNotNull(b.cipher(item))
        assertEquals(0L, b.inboxCount())
    }

    @Test
    fun `one removal index row covers both missing removals until the last one arrives`() {
        val d = pairDevice(a, "D")
        settle(listOf(a, b, c, d))
        assertIs<NativeHostAnswer.Signed>(runBlocking { a.removeDevice(d.device) })
        val (item, bundle) = removalAndItem()
        val ids = bundle.removals.values.flatten().sorted()
        assertEquals(2, ids.size)
        val codec = Statements(b.primitives)
        val statements = bundle.statements.associateBy { codec.idOf(it.toByteArray()) }
        val sql = "SELECT hex(waitsId) FROM nativeInboxWait WHERE accountId = ? AND waitsKind = 'removal'"
        takeByHand(b, a, bundle.copy(statements = emptyList()))
        val count = b.inboxCount().toInt()
        assertTrue(count > 0)
        assertEquals(List(count) { ids.first().toString().uppercase() }, b.rows(sql, 1))

        // A statement wakes all removal waits. Only the missing id should remain.
        takeByHand(b, a, Bundle(statements = listOf(statements.getValue(ids.first()))))
        assertNull(b.cipher(item))
        assertEquals(List(count) { ids.last().toString().uppercase() }, b.rows(sql, 1))
        takeByHand(b, a, Bundle(statements = listOf(statements.getValue(ids.last()))))
        assertNotNull(b.cipher(item))
        assertEquals(0L, b.inboxCount())
        assertTrue(b.rows(sql, 1).isEmpty())
    }

    @Test
    fun `a device that is not enrolled takes what the module says it takes`() {
        val (item, bundle) = removalAndItem()
        // The vault put back where the device's keys are not: its token names no device.
        val notEnrolled = b.token.copy(device = null, deviceKeys = null)
        b.locked { it.accountQueries.insert(accountId = b.accountId, data = notEnrolled) }
        val arrivals = NativeArrivals(b.primitives)
        val read = arrivals.read(bundle)
        val answer = assertIs<NativeArrivalAnswer.Taken>(
            b.lockedTakingRemovals { database, removals ->
                arrivals.takeIn(database, b.accountId, a.device, read, emptySet(), b.now, removals)
            },
        )
        // Statements are taken; no entry is.
        assertTrue(answer.statementsChanged)
        assertNull(b.cipher(item))
        assertEquals(0L, b.inboxCount())
    }

    @Test
    fun `an arrival handed twice changes nothing`() {
        val (_, bundle) = removalAndItem()
        assertTrue(takeByHand(b, a, bundle).changed)
        val synced = b.synced()
        val facts = nativeSnapshot(b.driver, b.accountId)
        val number = b.stateNumber()
        val again = takeByHand(b, a, bundle)
        assertFalse(again.changed)
        assertFalse(again.statementsChanged)
        assertEquals(synced, b.synced())
        assertEquals(facts, nativeSnapshot(b.driver, b.accountId))
        assertEquals(number, b.stateNumber())
        assertEquals(0L, b.inboxCount())
    }

    @Test
    fun `an arrival whose transaction fails in the middle leaves nothing`() {
        val (_, bundle) = removalAndItem()
        val synced = b.synced()
        val facts = nativeSnapshot(b.driver, b.accountId)
        val number = b.stateNumber()
        val arrivals = NativeArrivals(b.primitives)
        val read = arrivals.read(bundle)
        assertFailsWith<IllegalStateException> {
            b.lockedTakingRemovals { database, removals ->
                database.transaction {
                    val answer = arrivals.takeIn(database, b.accountId, a.device, read, emptySet(), b.now, removals)
                    assertTrue(assertIs<NativeArrivalAnswer.Taken>(answer).statementsChanged)
                    error("The transaction fails after the arrival wrote.")
                }
            }
        }
        assertEquals(synced, b.synced())
        assertEquals(facts, nativeSnapshot(b.driver, b.accountId))
        assertEquals(number, b.stateNumber())
        assertEquals(0L, b.inboxCount())
        // And it is taken whole afterwards.
        assertTrue(takeByHand(b, a, bundle).changed)
        assertSynced(a, b)
    }

    @Test
    fun `every transaction that takes a statement raises the state's number, an arrival too`() {
        val (_, bundle) = removalAndItem()
        val before = b.stateNumber()
        takeByHand(b, a, bundle.copy(statements = emptyList()))
        assertEquals(before, b.stateNumber(), "Entries alone do not raise it.")
        takeByHand(b, a, Bundle(statements = bundle.statements))
        assertTrue(b.stateNumber() > before)
    }

    @Test
    fun `a statement whose signature is checked later raises the state's number`() {
        b.locked { database ->
            database.transaction {
                // C's `deviceAdd` on B, its signature not checked yet, as where the key was not there when it came.
                b.driver.execute(
                    null,
                    "UPDATE nativeStatement SET personSigned = NULL " +
                        "WHERE accountId = '${b.accountId}' AND statementId = x'${c.device}'",
                    0,
                )
                val store = b.store()
                val before = store.stateNumber()
                val giverState = store.giverState()
                store.checkUncheckedSignatures()
                assertTrue(store.stateNumber() > before, "What was made of the statements before is not current.")
                assertTrue(giverState !== store.giverState(), "The giver's state is made again.")
                val checked = store.stateNumber()
                store.checkUncheckedSignatures()
                assertEquals(checked, store.stateNumber(), "Nothing left to check: it stays.")
            }
        }
    }

    @Test
    fun `pairing and taking an unrelated device preserve existing revisions on both devices`() {
        val (item, bundle) = newItem("Existing")
        takeByHand(b, a, bundle)
        val original = a.read(item)
        val remote = b.read(item)
        val added = addDevice(a)
        val bytes = a.locked { PublicBytes(checkNotNull(a.store().statementBytes(added))) }
        assertEquals(original, a.read(item))
        assertTrue(takeByHand(b, a, Bundle(statements = listOf(bytes))).statementsChanged)
        assertEquals(remote, b.read(item))
        a.checkAgainstRebuild()
    }

    @Test
    fun `a remote purge only visits the affected items`() {
        val removed = noteRow("Gone")
        val kept = noteRow("Remains")
        a.saved(NativeChange.NewItem(removed), NativeChange.NewItem(kept))
        settle(listOf(a, b))
        val read = b.read(kept.cipherId)
        assertIs<NativeHostAnswer.Signed>(a.purge(listOf(a.read(removed.cipherId))))
        val bundle = handOverByHand(a, b).bundles.single()
        assertTrue(takeByHand(b, a, bundle).statementsChanged)
        assertNull(b.cipher(removed.cipherId))
        assertEquals(read, b.read(kept.cipherId))
    }

    @Test
    fun `a purge before the item leaves no view and applies when its header arrives`() {
        val (id, entries) = newItem("Delayed")
        assertIs<NativeHostAnswer.Signed>(a.purge(listOf(a.read(id))))
        val statements = handOverByHand(a, b).bundles.flatMap { it.statements }
        val views = "SELECT count(*) FROM nativeView WHERE accountId = ?"
        val before = b.rows(views, 1)
        assertTrue(takeByHand(b, a, Bundle(statements = statements)).statementsChanged)
        assertEquals(before, b.rows(views, 1))
        takeByHand(b, a, entries)
        assertNull(b.cipher(id))
    }

    @Test
    fun `a newly checked header still forces a rebuild when adding a device`() {
        val (item, bundle) = newItem("Waiting for a signature")
        takeByHand(b, a, bundle)
        val read = b.read(item)
        b.locked {
            val sql = "UPDATE nativeEntry SET signed = NULL, verdict = 'CannotTell' WHERE accountId = ?"
            b.driver.execute(null, sql, 1) { bindString(0, b.accountId) }
        }
        val added = addDevice(a)
        val bytes = a.locked { PublicBytes(checkNotNull(a.store().statementBytes(added))) }
        assertTrue(takeByHand(b, a, Bundle(statements = listOf(bytes))).statementsChanged)
        assertTrue(b.read(item).revision > read.revision)
    }

    @Test
    fun `a plan stays current across a save and expires on a purge`() {
        val handing = NativeHanding(a.primitives)
        fun plan() = a.locked { db ->
            checkNotNull(handing.plan(db, a.accountId, b.device, null, emptySet(), PeerHas()))
        }
        fun current(plan: NativeHandOverPlan) = a.locked { handing.isCurrent(it, a.accountId, plan) }

        val made = plan()
        assertTrue(current(made))
        val item = noteRow("Gone")
        a.saved(NativeChange.NewItem(item))
        assertTrue(current(made))
        assertIs<NativeHostAnswer.Signed>(a.purge(listOf(a.read(item.cipherId))))
        assertFalse(current(made))
        val again = plan()
        assertTrue(again.stateNumber > made.stateNumber)
        assertTrue(current(again))
    }

    /** A new item on A with a value, and the bundle A hands B of it. */
    private fun newItem(name: String): Pair<String, Bundle> {
        val item = noteRow(name, notes = "The value of $name")
        a.saved(NativeChange.NewItem(item))
        val bundle = handOverByHand(a, b).bundles.single()
        assertTrue(bundle.entries.any { it.payload != null })
        return item.cipherId to bundle
    }

    private fun payloadRows(): List<String> = b.rows(
        "SELECT hex(entryId), state FROM nativePayload WHERE accountId = ? ORDER BY 1",
        2,
    )

    @Test
    fun `an entry that comes in three rows keeps the payload of its first`() {
        val (item, bundle) = newItem("In three rows")
        // The giver splits an entry over several rows: only the first carries its payload.
        val split = bundle.copy(
            entries = bundle.entries.flatMap { row ->
                listOf(row, BundleEntry(header = row.header), BundleEntry(header = row.header))
            },
        )
        val before = payloadRows().size
        val taken = takeByHand(b, a, split)
        assertEquals(0, taken.refused)
        assertEquals(bundle.entries.count { it.payload != null }, payloadRows().size - before)
        assertEquals("The value of In three rows", assertNotNull(b.cipher(item)).data_.notes)
        assertEquals(0L, b.inboxCount())
        assertSynced(a, b)
    }

    @Test
    fun `a header that the entry of its row does not name is refused, and nothing of it is stored`() {
        val (named, first) = newItem("Its row")
        val (other, second) = newItem("Not named")
        val row = first.entries.single { it.payload != null }
        val stray = second.entries.single { it.payload != null && it.header != row.header }
        val bundle = first.copy(
            entries = listOf(row.copy(named = listOf(NamedHeader(stray.header, checkNotNull(stray.deviceAdd))))),
        )
        val strayId = assertIs<Read.Ok<HeaderObject>>(Entries(b.primitives).read(stray.header.toByteArray())).value.id
        val taken = takeByHand(b, a, bundle)
        assertEquals(1, taken.refused)
        assertNotNull(b.cipher(named))
        assertNull(b.cipher(other))
        assertNull(b.locked { b.store().header(strayId) })
        assertNull(b.locked { b.store().headerBytes(strayId) })
        assertEquals(0L, b.inboxCount())
    }

    @Test
    fun `a deviceAdd that comes once in a bundle is read once, and thrown away once with the rows that do not read`() {
        val (_, bundle) = newItem("Its deviceAdd once")
        val row = bundle.entries.single { it.payload != null }
        val deviceAdd = checkNotNull(row.deviceAdd)
        val garbage = { seed: Int ->
            BundleEntry(header = PublicBytes(Random(seed).nextBytes(GARBAGE_BYTES)), deviceAdd = deviceAdd)
        }
        val arrivals = NativeArrivals(b.primitives)
        // Two rows whose headers do not read name the one deviceAdd: its bytes are counted once, as a statement's.
        val thrown = arrivals.read(Bundle(entries = listOf(garbage(1), garbage(2))))
        assertEquals(2, thrown.unreadable)
        assertEquals(deviceAdd.size.toLong() to 2L * GARBAGE_BYTES, thrown.unreadableBytes)
        // A row that reads names it too: it is read, and not thrown away.
        val kept = arrivals.read(Bundle(entries = listOf(garbage(1), row, garbage(2))))
        assertEquals(2, kept.unreadable)
        assertEquals(0L to 2L * GARBAGE_BYTES, kept.unreadableBytes)
        assertEquals(1, kept.allStatements.size)
    }

    @Test
    fun `a named header of a later format comes with no deviceAdd, and waits`() {
        val (_, bundle) = newItem("Names a later header")
        val row = bundle.entries.single { it.payload != null }
        val later = laterFormatObject(size = 64, seed = 7)
        val named = row.copy(named = listOf(NamedHeader(later, deviceAdd = null)))
        val read = NativeArrivals(b.primitives).read(Bundle(entries = listOf(named)))
        assertEquals(0, read.unreadable)
        assertEquals(0L to 0L, read.unreadableBytes)
        assertTrue(Entries(b.primitives).idOf(later.toByteArray()) in read.waiting)
        assertTrue(read.rows.single().named.isEmpty())
    }

    @Test
    fun `a payload that comes alone finds its header by its hash, and one that no header names is refused`() {
        val (item, bundle) = newItem("Its payload later")
        val payload = bundle.entries.single { it.payload != null }.payload!!
        // The header first, without its payload: its values are not received, and the item,
        // whose type is among them, has no row.
        takeByHand(b, a, bundle.copy(entries = bundle.entries.map { it.copy(payload = null) }))
        assertNull(b.cipher(item))
        // The hash is present before the first lookup, even after reopening the receiver.
        b.restart()
        val hash = Entries(b.primitives).payloadHash(payload.toByteArray()).toHexString().uppercase()
        assertTrue(hash in b.rows("SELECT hex(payloadHash) FROM nativeEntry WHERE accountId = ?", 1))
        // The payload, not asked for: matched by its hash all the same.
        val taken = takeByHand(b, a, Bundle(payloads = listOf(payload)))
        assertEquals(0, taken.refused)
        assertEquals("The value of Its payload later", assertNotNull(b.cipher(item)).data_.notes)
        // Bytes no held header names are refused.
        val stray = takeByHand(b, a, Bundle(payloads = listOf(PublicBytes(ByteArray(64) { 7 }))))
        assertEquals(1, stray.refused)
        assertFalse(stray.changed)
        assertSynced(a, b)
    }

    // ---------------------------------------------------------------- the removals an object that waits keeps

    /** [bundle] from A, taken by B with [arrivals], under the wait for the writers a removal cancels. */
    private fun takeWith(
        arrivals: NativeArrivals,
        bundle: Bundle,
    ) = b.lockedTakingRemovals { database, removals ->
        arrivals.takeIn(database, b.accountId, a.device, arrivals.read(bundle), emptySet(), b.now, removals)
    }

    /** [bundle], naming [count] removals of A's person that nobody holds beside its own. */
    private fun naming(
        bundle: Bundle,
        count: Int,
    ): Bundle {
        val host = a.locked { a.store().statements().account.host }
        val unknown = List(count) { Id.of(Random.nextBytes(ID_BYTES)) }
        return bundle.copy(removals = bundle.removals + (host to bundle.removals[host].orEmpty() + unknown))
    }

    /** Each entry that waits in B's inbox: whether it keeps a payload, and how many removals it keeps. */
    private fun waitingEntries(): List<Pair<Boolean, Int>> =
        b.rows("SELECT payload IS NOT NULL, removals FROM nativeInbox WHERE accountId = ? AND kind = 'entry'", 2)
            .map { row ->
                val (payload, removals) = row.split("|", limit = 2)
                val ids = Json.decodeFromString<Map<String, List<String>>>(removals).values.sumOf { it.size }
                (payload == "1") to ids
            }

    @Test
    fun `an object offered again and again keeps no more removals than one bundle can name`() {
        val (_, bundle) = newItem("Offered again")
        val arrivals = NativeArrivals(b.primitives, removalsLimit = REMOVALS_LIMIT)
        repeat(OFFERS) {
            takeWith(arrivals, naming(bundle, PER_OFFER))
            val waiting = waitingEntries()
            assertTrue(waiting.isNotEmpty())
            assertTrue(waiting.all { (_, ids) -> ids <= REMOVALS_LIMIT }, "Removals kept: $waiting")
        }
    }

    @Test
    fun `past the bound an object waits as its latest offer alone, without an earlier offer's payload`() {
        val (_, bundle) = newItem("Its payload first")
        val arrivals = NativeArrivals(b.primitives, removalsLimit = REMOVALS_LIMIT)
        val withoutPayloads = bundle.copy(entries = bundle.entries.map { it.copy(payload = null) })
        // The first offer carries the payload; the second does not, and the row keeps the
        // payload with the removals of both, which are within the bound.
        takeWith(arrivals, naming(bundle, PER_OFFER))
        takeWith(arrivals, naming(withoutPayloads, PER_OFFER))
        assertTrue(waitingEntries().any { (payload, ids) -> payload && ids == 2 * PER_OFFER }, "${waitingEntries()}")
        // A third would pass the bound: the row is that offer alone, its removals and no payload.
        takeWith(arrivals, naming(withoutPayloads, PER_OFFER))
        val waiting = waitingEntries()
        assertTrue(waiting.isNotEmpty())
        assertTrue(waiting.none { (payload, _) -> payload }, "An earlier offer's payload stayed: $waiting")
        assertTrue(waiting.all { (_, ids) -> ids == PER_OFFER }, "Removals kept: $waiting")
    }

    /**
     * What a device refuses for good is told by the hash of its bytes, which is its id: bytes that
     * do not read and a statement of another account that an arrival offers; and a statement that
     * waited in the inbox and is refused when an arrival judges it again (its signature does not
     * check), which the arrival did not offer, so it is not counted as refused. The id of the
     * statement it was forged from, whose bytes hash otherwise, is not told.
     */
    @Test
    fun `statements refused for good are told by the hash of their bytes, one that waited too`() {
        val codec = Statements(b.primitives)
        val other = firstDevice("X")
        val foreign = other.locked { PublicBytes(checkNotNull(other.store().statementBytes(other.device))) }
        val junk = PublicBytes(ByteArray(GARBAGE_BYTES) { 0x5a })
        val taken = takeByHand(b, a, Bundle(statements = listOf(junk, foreign)))
        val refused = listOf(junk, foreign).map { codec.idOf(it.toByteArray()) }.toSet()
        assertEquals(refused, taken.refusedStatements)
        other.driver.close()

        // A statement of A's that B lacks, its signature's last byte changed: it waited in B's inbox.
        val z = addDevice(a)
        val forged = checkNotNull(a.locked { a.store().statementBytes(z) }).also { it[it.lastIndex] = it.last().inc() }
        val forgedId = codec.idOf(forged)
        b.locked { database ->
            val kind = NativeInboxKind.Statement
            val waiting = NativeWaiting(a.device, kind, forgedId, forged, null, null, emptyMap(), asked = false)
            NativeInboxStore(database, b.accountId).put(waiting, setOf(WaitsFor.Statement), b.now)
        }
        val offered = PublicBytes(checkNotNull(b.locked { b.store().statementBytes(a.device) }))
        val again = takeByHand(b, a, Bundle(statements = listOf(offered)))
        assertEquals(0L, b.inboxCount())
        assertEquals(0, again.refused)
        assertEquals(setOf(forgedId), again.refusedStatements)
        assertTrue(z !in again.refusedStatements)
    }

    private companion object {
        /** The removals an object that waits keeps at most, here: as if a bundle could name no more. */
        const val REMOVALS_LIMIT = 20

        /** The removals nobody holds that each offer names. */
        const val PER_OFFER = 8

        const val OFFERS = 6

        const val ID_BYTES = 32

        /** The bytes of a header that does not read. */
        const val GARBAGE_BYTES = 700
    }
}
