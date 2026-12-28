package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementObject
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.give.StatementsTaken
import com.artemchep.keyguard.feature.nativeaccount.give.takeStatements
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.nativeaccount.history.CountingDriver
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeKeptCopies
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountRows
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeArrivalAnswer
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeArrivals
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.handOverByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * After a write to the statements, a store keeps what a read of them gives without reading them
 * again: the same as a fresh read by a store of its own in the same transaction, after each kind
 * of write. A kept copy fixed in the transaction still finds the bytes of every statement the
 * arrival dropped, also where the store did not read the statements in it.
 */
class NativeStatementsCarriedTest {
    @Test
    fun `an arrival that takes a statement reads the statements once`() {
        val (cast, _) = castWithItems()
        val ann = cast.a1.counted()
        cast.h1.hostGrant(cast.work, cast.ann, GrantLevel.View)
        val bundles = handOverByHand(cast.h1, ann).bundles
        assertTrue(bundles.isNotEmpty())
        val loads = bundles.sumOf { ann.loadsOfArrival(cast.h1, it) }
        ann.checkAgainstRebuild()
        assertEquals(1L * bundles.size, loads, "Loads of ${bundles.size} arrivals.")
    }

    @Test
    fun `after an arrival takes a statement the store holds what a fresh read gives without reading again`() {
        val (cast, _) = castWithItems()
        val ann = cast.a1.counted()
        val grant = cast.h1.hostGrant(cast.work, cast.ann, GrantLevel.View)
        val bytes = cast.h1.statementBytes(grant)
        ann.locked { database ->
            database.transaction {
                val store = ann.store()
                store.statements()
                val before = ann.loads
                val taken = ann.takeAsArrival(store, listOf(bytes), ann.now)
                assertEquals(listOf(grant), taken.taken.map { it.id })
                assertTrue(store.checkUncheckedSignatures().not())
                val carried = store.statements()
                assertEquals(before, ann.loads, "The statements were read again.")
                assertEquals(ann.fresh(database), carried)
                rollback()
            }
        }
    }

    @Test
    fun `after the host signs a grant a purge and a removal the store holds what a fresh read gives`() {
        val (cast, items) = castWithItems()
        val host = cast.h1
        val checks = mutableListOf<String>()
        // The loads of the checks themselves, which a command's count leaves out.
        var extra = 0L

        fun check(
            database: Database,
            what: String,
            store: NativeAccountStore,
        ) {
            val carried = store.statements()
            val mark = host.loads
            val fresh = host.fresh(database)
            extra += host.loads - mark
            assertEquals(fresh, carried, what)
            checks += what
        }

        fun loadsOf(
            what: String,
            sign: com.artemchep.keyguard.provider.nativeaccount.host.NativeHostSigner.(
                Database,
                ByteArray,
                Instant,
                (NativeAccountStore) -> Unit,
            ) -> NativeHostAnswer,
        ): Long {
            extra = 0L
            val before = host.loads
            val answer = runBlocking {
                host.commandNow { database, seed, now, after ->
                    sign(database, seed, now) { store ->
                        after(store)
                        check(database, what, store)
                    }
                }
            }
            assertIs<NativeHostAnswer.Signed>(answer, what)
            val loads = host.loads - before - extra
            host.checkAgainstRebuild()
            return loads
        }

        val grant = loadsOf("grant") { database, seed, now, after ->
            grant(database, host.accountId, cast.work, cast.ben, GrantLevel.View, seed, now, after)
        }
        val purge = loadsOf("purge") { database, seed, now, after ->
            purge(database, host.accountId, listOf(host.read(items.first().cipherId)), seed, now, after = after)
        }
        val target = RemovalTarget.Revoke(host.grantOf(cast.work, cast.ben))
        val mark = host.removalPreview(target).mark
        val revoke = loadsOf("revoke") { database, seed, now, after ->
            remove(database, host.accountId, target, mark, seed, now, after)
        }
        assertEquals(listOf("grant", "purge", "revoke"), checks)
        assertEquals(listOf(1L, 1L, 1L), listOf(grant, purge, revoke), "Loads of the grant, the purge and the revoke.")
    }

    @Test
    fun `an erased payload and a discarded copy leave the store holding what a fresh read gives`() {
        val (cast, _) = castWithItems()
        val ann = cast.a1.counted()
        val entry = ann.rows("SELECT hex(entryId) FROM nativePayload WHERE accountId = ? AND state = 'held'", 1).first()
        ann.locked { database ->
            database.transaction {
                val store = ann.store()
                store.statements()
                val before = ann.loads
                store.erasePayload(Id.parseHex(entry), ann.now)
                val carried = store.statements()
                assertEquals(before, ann.loads, "The statements were read again.")
                assertEquals(ann.fresh(database), carried, "erase")
                rollback()
            }
        }
        cast.h1.hostRemove(RemovalTarget.Revoke(cast.h1.grantOf(cast.family, cast.ann)))
        handOver(cast.h1, ann)
        assertEquals(1, ann.copiesOf(cast.family).size)
        ann.locked { database ->
            database.transaction {
                val store = ann.store()
                store.statements()
                val before = ann.loads
                assertNotNull(NativeKeptCopies(database, store).discard(cast.family, ann.now))
                val carried = store.statements()
                assertEquals(before, ann.loads, "The statements were read again.")
                assertEquals(ann.fresh(database), carried, "forget")
                rollback()
            }
        }
    }

    @Test
    fun `a signature checked later leaves the store holding what a fresh read gives`() {
        val (cast, _) = castWithItems()
        val ann = cast.a1.counted()
        val grant = ann.grantOf(cast.family, cast.ann)
        ann.locked { database ->
            database.transaction {
                ann.driver.execute(
                    null,
                    "UPDATE nativeStatement SET personSigned = NULL " +
                        "WHERE accountId = '${ann.accountId}' AND statementId = x'$grant'",
                    0,
                )
                val store = ann.store()
                assertTrue(store.statements().statements.getValue(grant).personSigned.not())
                val before = ann.loads
                assertTrue(store.checkUncheckedSignatures())
                val carried = store.statements()
                assertEquals(before, ann.loads, "The statements were read again.")
                assertTrue(carried.statements.getValue(grant).personSigned)
                assertEquals(ann.fresh(database), carried)
                rollback()
            }
        }
    }

    /**
     * Ann holds Ben's B2 `deviceAdd`, which the host does not. In one arrival the host revokes
     * Ann's last grant, then removes Ben: the loss holds B2, which the removal makes void. The
     * store takes the arrival with the statements an earlier transaction read at the same number,
     * so it decoded none of their bytes; the copy still holds B2's, read after a restart.
     */
    @Test
    fun `a loss batch taken by a store that read no statement keeps the bytes of what it drops`() {
        val (cast, _) = castWithItems()
        val ann = cast.a1
        val b2 = pairDevice(cast.b1, "B2")
        handOver(cast.b1, ann)
        val state = "SELECT state FROM nativeStatement WHERE accountId = ? AND statementId = x'${b2.device}'"
        assertEquals(listOf("held"), ann.rows(state, 1))
        val revoke = cast.h1.hostRemove(RemovalTarget.Revoke(cast.h1.grantOf(cast.family, cast.ann)))
        val remove = cast.h1.hostRemove(RemovalTarget.PersonRemove(cast.ben))
        val bundles = handOverByHand(cast.h1, ann).bundles
        assertTrue(ann.statementsIn(bundles.first()).containsAll(listOf(revoke, remove)), "One arrival holds both.")
        // The statements as an earlier transaction read them, at the same number.
        val warm = NativeAccountStore.BlobStatements(ann.accountId)
        ann.locked { database ->
            database.transaction { warm.load(NativeAccountStore(database, ann.token, ann.primitives)) }
        }
        ann.locked { database ->
            database.transaction {
                val store = NativeAccountStore(database, ann.token, ann.primitives)
                warm.load(store)
                val taken = ann.takeAsArrival(store, bundles.first().statements.map { it.toByteArray() }, ann.now)
                assertTrue(taken.losses.isNotEmpty(), "A loss.")
                assertTrue(b2.device in taken.dropped, "The removal drops B2.")
                store.checkUncheckedSignatures()
                NativeAccountRows(database, store, ann.primitives).rebuild(ann.now)
            }
        }
        ann.restart()
        val copy = ann.copiesOf(cast.family).single()
        assertTrue(b2.device in copy.statements)
        val ofB2 = "WHERE accountId = ? AND statementId = x'${b2.device}'"
        val stored = ann.rows("SELECT length(bytes) FROM nativeCopyBytes $ofB2", 1)
        assertTrue(stored.single().toInt() > 0, "$stored")
        val live = ann.rows("SELECT length(bytes) FROM nativeStatement $ofB2", 1)
        assertEquals(listOf("NULL"), live)
        ann.checkAgainstRebuild()
        bundles.forEach { takeByHand(ann, cast.h1, it) }
        assertEquals(copy, ann.copiesOf(cast.family).single())
    }
}

/** The cast with two items in Family, every device settled; the host counts its loads. */
private fun castWithItems(): Pair<Cast, List<BitwardenCipher>> {
    val cast = cast(firstDevice("H1", driver = CountingDriver(openDriver()), type = AccountType.Shareable))
    val items = listOf(noteRow("Bank", notes = "pin 1234"), noteRow("Mail", notes = "secret"))
    items.forEach { cast.h1.saved(NativeChange.NewItem(it, cast.family.toString())) }
    settleRecorded(cast.devices)
    return cast to items
}

/** [this] device again, its full reads of the statements counted. */
private fun SyncDevice.counted(): SyncDevice = reopened(CountingDriver(driver))

private val SyncDevice.loads: Long get() = (driver as CountingDriver).statementLoads.get()

private fun SyncDevice.statementBytes(id: Id): ByteArray = locked { checkNotNull(store().statementBytes(id)) }

/** What a read of the statements gives now in [database], by a store of [this] device that read nothing yet. */
private fun SyncDevice.fresh(database: Database) = NativeAccountStore(database, token, primitives).statements()

/** Takes [bytes] into [store] as an arrival takes its statements (`NativeArrivals`, `judgeStatements`). */
internal fun SyncDevice.takeAsArrival(
    store: NativeAccountStore,
    bytes: List<ByteArray>,
    now: Instant,
): StatementsTaken {
    val codec = Statements(primitives)
    val reads = bytes.map { assertIs<Read.Ok<StatementObject>>(codec.read(it)).value }
    val typed = reads.associate { read -> read.id to (read to checkNotNull(store.typedStatement(read, reads))) }
    val taken = takeStatements(store, typed.values.map { (_, made) -> made.first })
    store.recordTaken(taken, typed.mapValues { (_, value) -> value.first to value.second.second }, now)
    return taken
}

/** Takes [bundle] from [from] as a session does, without the check against a rebuild; the loads it made. */
private fun SyncDevice.loadsOfArrival(
    from: SyncDevice,
    bundle: Bundle,
): Long {
    val arrivals = NativeArrivals(primitives, limits = intakeLimits)
    val read = arrivals.read(bundle)
    val before = loads
    val answer = runBlocking {
        sessions.takingRemovals { removals ->
            manager.mutate("test") { arrivals.takeIn(it, accountId, from.device, read, emptySet(), now, removals) }
                .bind()
        }
    }
    assertIs<NativeArrivalAnswer.Taken>(answer)
    return loads - before
}
