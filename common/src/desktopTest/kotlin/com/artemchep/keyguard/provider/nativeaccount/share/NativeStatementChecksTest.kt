package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.BundleEntry
import com.artemchep.keyguard.feature.nativeaccount.codec.Entries
import com.artemchep.keyguard.feature.nativeaccount.codec.HeaderFields
import com.artemchep.keyguard.feature.nativeaccount.codec.HeaderObject
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementObject
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementSignatures
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeKind
import com.artemchep.keyguard.feature.nativeaccount.give.STATEMENTS_PER_DAY
import com.artemchep.keyguard.feature.nativeaccount.give.WaitsFor
import com.artemchep.keyguard.feature.nativeaccount.give.takeStatements
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeArrivalAnswer
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeArrivals
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeInboxKind
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeInboxStore
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeWaiting
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.handOverByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours

/**
 * Each statement's signatures are checked once: a bundle's one `deviceAdd`
 * beside each of its rows, a statement the device keeps with its checks recorded, and an entry's
 * signature between its offer and its store. A typing made for one offer or one group of what
 * woke is not used after it; a header of another account is refused before any check.
 */
class NativeStatementChecksTest {
    /** The test's crypto, counting the signatures it checks. */
    private class CountingCrypto(private val inner: NativeAccountCrypto) : NativeAccountCrypto by inner {
        /** Ed25519 checks: one in each `PSign`, and each entry's signature. */
        var ed25519 = 0

        /** ML-DSA checks: one in each `PSign`, a statement's. */
        var mlDsa = 0

        /** The checks of entries' signatures: Ed25519 checks that are not half of a `PSign`. */
        val entries: Int get() = ed25519 - mlDsa

        fun reset() {
            ed25519 = 0
            mlDsa = 0
        }

        override fun ed25519Verify(
            publicKey: ByteArray,
            message: ByteArray,
            signature: ByteArray,
        ): Boolean {
            ed25519++
            return inner.ed25519Verify(publicKey, message, signature)
        }

        override fun mlDsaVerify(
            publicKey: ByteArray,
            message: ByteArray,
            signature: ByteArray,
        ): Boolean {
            mlDsa++
            return inner.mlDsaVerify(publicKey, message, signature)
        }
    }

    private val crypto = CountingCrypto(testNativeCrypto)

    /** [to] takes [bundle] from [from] under its lock, its store checking through [crypto]. */
    private fun take(
        to: SyncDevice,
        from: SyncDevice,
        bundle: Bundle,
    ): NativeArrivalAnswer.Taken {
        val arrivals = NativeArrivals(Primitives(crypto), limits = to.intakeLimits)
        val read = arrivals.read(bundle)
        val answer = runBlocking {
            to.sessions.takingRemovals { removals ->
                to.manager.mutate("test") {
                    arrivals.takeIn(it, to.accountId, from.device, read, emptySet(), to.now, removals)
                }.bind()
            }
        }
        to.checkAgainstRebuild()
        return assertIs<NativeArrivalAnswer.Taken>(answer)
    }

    /** The statement [id] that [device] keeps, as the codec reads it. */
    private fun statementOf(
        device: SyncDevice,
        id: Id,
    ): StatementObject {
        val bytes = checkNotNull(device.locked { device.store().statementBytes(id) })
        return assertIs<Read.Ok<StatementObject>>(Statements(device.primitives).read(bytes)).value
    }

    @Test
    fun `one bundle of 128 rows checks its new deviceAdd twice, and each entry once`() {
        val cast = cast()
        // Ann's second device, paired on her first: the host's first device does not hold its `deviceAdd`.
        val rows = List(ROWS) { noteRow("Row $it", notes = "Ann's row $it") }
        rows.chunked(SAVED_AT_ONCE).forEach { chunk ->
            cast.a2.saved(*chunk.map { NativeChange.NewItem(it, cast.family.toString()) }.toTypedArray())
        }
        val bundles = handOverByHand(cast.a2, cast.h1).bundles
        println("Bundles: ${bundles.map { "${it.statements.size} statements, ${it.entries.size} rows" }}")
        val bundle = bundles.single()
        assertEquals(ROWS, bundle.entries.size)
        // Each row carries the one `deviceAdd` of its writer beside it.
        val beside = bundle.entries.map { assertNotNull(it.deviceAdd) }.toSet()
        assertEquals(1, beside.size)
        take(cast.h1, cast.a2, bundle)
        rows.forEach { assertNotNull(cast.h1.cipher(it.cipherId)) }
        println("Checked: ${crypto.mlDsa} statement signatures and ${crypto.entries} entry signatures for $ROWS rows")
        // The `deviceAdd`, before it is held: as the intake counts it and as it is taken, its two
        // signatures each time. Then held, with its checks recorded: never again.
        assertEquals(2 * 2, crypto.mlDsa)
        assertEquals(ROWS, crypto.entries)
        // Handed again: what is held checks no statement.
        crypto.reset()
        take(cast.h1, cast.a2, bundle)
        assertEquals(0, crypto.mlDsa)
    }

    @Test
    fun `a deviceAdd put off beside 128 rows is checked once where its rows are offered`() {
        val cast = cast()
        val rows = List(ROWS) { noteRow("Row $it", notes = "Ann's row $it") }
        rows.chunked(SAVED_AT_ONCE).forEach { chunk ->
            cast.a2.saved(*chunk.map { NativeChange.NewItem(it, cast.family.toString()) }.toTypedArray())
        }
        val bundle = handOverByHand(cast.a2, cast.h1).bundles.single()
        // Ann's statements of the day are used up: her new device's `deviceAdd` is put off, not held.
        cast.h1.useUp(cast.ann, IntakeKind.Statements, STATEMENTS_PER_DAY)
        val taken = take(cast.h1, cast.a2, bundle)
        assertTrue(taken.putOff)
        rows.forEach { assertNull(cast.h1.cipher(it.cipherId)) }
        println("Checked: ${crypto.mlDsa} statement signatures and ${crypto.entries} entry signatures for $ROWS rows")
        // As the intake counts it, as it is judged, and once more where its rows are offered.
        assertEquals(3 * 2, crypto.mlDsa)
    }

    @Test
    fun `a statement kept with a check not recorded, or recorded as failed, is checked again`() {
        val cast = cast()
        val h1 = cast.h1
        val added = statementOf(h1, cast.h2.device)
        val passed = StatementSignatures(person = true, device = true)
        fun typed(): Pair<StatementSignatures?, Int> = h1.locked { database ->
            crypto.reset()
            val store = NativeAccountStore(database, h1.token, Primitives(crypto))
            val made = checkNotNull(store.typedStatement(added, listOf(added)))
            made.second to crypto.mlDsa
        }

        fun recorded(
            person: String,
            device: String,
        ) = h1.locked {
            h1.driver.execute(
                null,
                "UPDATE nativeStatement SET personSigned = $person, deviceSigned = $device " +
                    "WHERE accountId = '${h1.accountId}' AND statementId = x'${cast.h2.device}'",
                0,
            )
        }
        // Recorded as passed: not checked again.
        assertEquals(passed to 0, typed())
        // Not recorded, or recorded as failed, either of the two: checked again, both signatures.
        listOf("NULL" to "1", "0" to "1", "1" to "NULL", "1" to "0", "NULL" to "NULL").forEach { (person, device) ->
            recorded(person, device)
            assertEquals(passed to 2, typed(), "personSigned $person, deviceSigned $device")
        }
        recorded("1", "1")
    }

    @Test
    fun `a typing made before its signer's personAdd is taken is not the one after it`() {
        val cast = cast()
        // The host's second device was paired before Ann was invited: it holds neither her
        // `personAdd` nor her first device's `deviceAdd`.
        val h2 = cast.h2
        val annsDevice = statementOf(cast.a1, cast.a1.device)
        val ann = statementOf(cast.a1, cast.ann)
        h2.locked { database ->
            database.transaction {
                val store = NativeAccountStore(database, h2.token, Primitives(crypto))
                val before = checkNotNull(store.typedStatement(annsDevice, listOf(annsDevice)))
                assertNull(before.second, "Not checked: the device does not hold Ann's keys.")
                // The `personAdd` taken, as `judgeStatements` takes it, in the same store.
                val made = checkNotNull(store.typedStatement(ann, listOf(ann)))
                val taken = takeStatements(store, listOf(made.first))
                val came = h2.now - 1.hours
                store.recordTaken(taken, mapOf(ann.id to (ann to made.second)), h2.now, came = mapOf(ann.id to came))
                val row = database.nativeStatementQueries
                    .getByStatementId(h2.accountId, ann.id.toByteArray())
                    .executeAsOne()
                assertEquals("held", row.state)
                assertEquals("personAdd", row.kind)
                assertEquals(came.toEpochMilliseconds(), row.receivedAt)
                assertEquals(1L, row.personSigned)
                assertNull(row.deviceSigned)
                assertContentEquals(ann.toByteArray(), row.bytes)
                val after = checkNotNull(store.typedStatement(annsDevice, listOf(annsDevice)))
                assertEquals(StatementSignatures(person = true, device = true), after.second)
            }
        }
    }

    @Test
    fun `rows that wake together check the deviceAdd beside them once`() {
        val waking = waking()
        val cast = waking.cast
        crypto.reset()
        // Ben's new device's `deviceAdd`, taken: what waits for a statement wakes.
        take(cast.h1, cast.b1, Bundle(statements = listOf(waking.benTwo)))
        assertEquals(WOKEN.toLong(), cast.h1.inboxCount())
        // Ben's as the intake counts it and as it is taken; A2's once for the rows that woke.
        assertEquals((2 + 1) * 2, crypto.mlDsa)
    }

    @Test
    fun `an offer's typing is not used by the wake after the statements are judged again`() {
        val waking = waking()
        val cast = waking.cast
        crypto.reset()
        val taken = take(cast.h1, cast.a2, Bundle(statements = listOf(waking.benTwo), entries = waking.offered))
        assertTrue(taken.putOff)
        assertEquals(WOKEN.toLong(), cast.h1.inboxCount())
        // Ben's twice. A2's as the intake counts it, as it is judged and put off, where its rows are
        // offered, and once more for the rows that woke after the statements were judged again.
        assertEquals((2 + 4) * 2, crypto.mlDsa)
    }

    @Test
    fun `a header of another account is refused before its signature is checked`() {
        val cast = cast()
        cast.a1.saved(NativeChange.NewItem(noteRow("Ann's"), cast.family.toString()))
        val row = handOverByHand(cast.a1, cast.h1).bundles.single().entries.first()
        val entries = Entries(cast.h1.primitives)
        val header = assertIs<Read.Ok<HeaderObject>>(entries.read(row.header.toByteArray())).value
        // Of Ann's first device, whose key H1 holds; its `deviceAdd` beside it.
        assertEquals(cast.a1.device, header.fields.place.dev)
        val beside = assertNotNull(row.deviceAdd).toByteArray()
        assertEquals(cast.a1.device, Statements(cast.h1.primitives).idOf(beside))
        val fields = HeaderFields(
            header.fields.place.copy(acct = cast.ann),
            header.fields.what,
            header.fields.payloadHash,
        )
        val misrouted = PublicBytes(entries.write(fields) { ByteArray(SIGNATURE_BYTES) })
        crypto.reset()
        val taken = take(cast.h1, cast.a1, Bundle(entries = listOf(row.copy(header = misrouted, payload = null))))
        assertEquals(1, taken.refused)
        assertEquals(0, crypto.ed25519, "A signature was checked.")
    }

    /**
     * H1 with [WOKEN] rows of Ann's new device A2 that wait in its inbox for a statement, its
     * `deviceAdd` beside each, as an earlier arrival leaves rows; Ann's statements of the day used
     * up there, so that `deviceAdd` is put off; [offered], more of A2's rows; and [benTwo], the
     * `deviceAdd` of Ben's new device, which H1 does not hold.
     */
    private class Waking(
        val cast: Cast,
        val offered: List<BundleEntry>,
        val benTwo: PublicBytes,
    )

    private fun waking(): Waking {
        val cast = cast()
        val notes = List(2 * WOKEN) { noteRow("Row $it", notes = "Ann's row $it") }
        cast.a2.saved(*notes.map { NativeChange.NewItem(it, cast.family.toString()) }.toTypedArray())
        val rows = handOverByHand(cast.a2, cast.h1).bundles.single().entries
        val entries = Entries(cast.h1.primitives)
        cast.h1.locked { database ->
            database.transaction {
                val inbox = NativeInboxStore(database, cast.h1.accountId)
                rows.drop(WOKEN).forEach { row ->
                    val bytes = row.header.toByteArray()
                    val waiting = NativeWaiting(
                        giver = cast.a2.device,
                        kind = NativeInboxKind.Entry,
                        id = entries.idOf(bytes),
                        bytes = bytes,
                        payload = row.payload?.toByteArray(),
                        deviceAdd = assertNotNull(row.deviceAdd).toByteArray(),
                        removals = emptyMap(),
                        asked = false,
                    )
                    inbox.put(waiting, setOf(WaitsFor.Statement), cast.h1.now)
                }
            }
        }
        cast.h1.useUp(cast.ann, IntakeKind.Statements, STATEMENTS_PER_DAY)
        val benTwo = pairDevice(cast.b1, "B2").device
        val bytes = checkNotNull(cast.b1.locked { cast.b1.store().statementBytes(benTwo) })
        return Waking(cast, rows.take(WOKEN), PublicBytes(bytes))
    }

    private companion object {
        /** A bundle's rows at most: the giver's. */
        const val ROWS = 128
        const val SAVED_AT_ONCE = 64

        /** The rows that wake together. */
        const val WOKEN = 4

        /** An Ed25519 signature's length. */
        const val SIGNATURE_BYTES = 64
    }
}
