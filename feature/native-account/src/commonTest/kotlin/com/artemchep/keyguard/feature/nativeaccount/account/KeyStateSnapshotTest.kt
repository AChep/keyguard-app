package com.artemchep.keyguard.feature.nativeaccount.account

import com.artemchep.keyguard.feature.nativeaccount.give.GiverState
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionKey
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Revoke
import com.artemchep.keyguard.feature.nativeaccount.write.HostFixture
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.feature.nativeaccount.write.Signed
import com.artemchep.keyguard.feature.nativeaccount.write.StatementWriter
import com.artemchep.keyguard.feature.nativeaccount.write.settings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The keys a statement snapshot makes once (`StatementsHeld.keys`, and `GiverState.keys` that
 * reuses them) are the keys made again from its statements, after each kind of statement the
 * host signs; and the keys it closes are those the removals of each collection, read one key at a
 * time, close.
 */
class KeyStateSnapshotTest {
    @Test
    fun cachedKeysEqualFreshKeysAfterEachKindOfStatement() {
        val fixture = HostFixture()
        fixture.check("genesis and deviceAdd")
        val family = fixture.create()
        val work = fixture.create()
        fixture.check("create")
        val ann = fixture.guest("Ann")
        val bob = fixture.guest("Bob")
        fixture.check("personAdd")
        val device = fixture.device(ann)
        fixture.check("deviceAdd")
        fixture.grant(family, ann)
        val bobsWork = fixture.grant(work, bob).statement.statement.id
        fixture.grant(work, ann, GrantLevel.View)
        fixture.check("grant")
        // The host's device has lost the secret of Family's open key: the rekey makes a new one.
        fixture.secrets.remove(CollectionKey(family, fixture.openKey(family)))
        val rekeyed = fixture.rekeyed()
        fixture.hostTakes(assertNotNull(rekeyed.statement, "The rekey signed nothing."))
        fixture.keep(rekeyed.newKeys)
        fixture.check("rekey")
        fixture.remove(RemovalTarget.Revoke(bobsWork))
        fixture.check("revoke")
        fixture.remove(RemovalTarget.DeviceCut(device.id))
        fixture.check("deviceCut")
        val signer = fixture.host.signer
        fixture.hostTakes(done(fixture.hosts.rename(fixture.held, ann.id, "Anna", signer, fixture.genesis)).statement)
        fixture.check("rename")
        val item = Id.of(ByteArray(ITEM_ID_SIZE) { 1 })
        fixture.hostTakes(done(fixture.writer.purge(fixture.held, family, listOf(item), signer, fixture.genesis)))
        fixture.check("purge")
        fixture.remove(RemovalTarget.PersonRemove(bob.id))
        fixture.check("personRemove")
        fixture.hostTakes(done(fixture.writer.collectionDelete(fixture.held, work, signer, fixture.genesis)))
        fixture.check("collectionDelete")
        val hostDevice = checkNotNull(fixture.secondHostDevice().device)
        fixture.check("the host's deviceAdd")
        fixture.hostTakes(done(fixture.writer.deviceRemove(fixture.held, hostDevice, false, signer)))
        assertFalse(fixture.state().isActive(hostDevice), "The host's second device is still active.")
        fixture.check("deviceRemove")
        val later = StatementWriter(fixture.primitives, implemented = 2uL)
        fixture.hostTakes(done(later.settings(fixture.held, 2uL, signer, fixture.genesis)))
        fixture.check("settings")
        assertTrue(fresh(fixture.held.asHoldings).closed.isNotEmpty(), "No key was closed: the removals were not read.")
    }

    private fun <T> done(signed: Signed<T>): T = assertIs<Signed.Done<T>>(signed).value

    /** The snapshot's keys, cached and through its giver, are made again of its statements. */
    private fun HostFixture.check(after: String) {
        val held = held
        val fresh = fresh(held.asHoldings)
        assertSameKeys(fresh, held.keys, "$after: StatementsHeld.keys")
        val giver = GiverState.of(held, primitives)
        assertSame(held.keys, giver.keys, "$after: GiverState.keys is the snapshot's")
        assertSame(held.state, giver.state, "$after: GiverState.state is the snapshot's")
        assertSame(held.keys, held.keys, "$after: made once")
        assertEquals(closedKeyByKey(held.asHoldings, fresh), fresh.closed, "$after: closed")
    }

    private fun fresh(holdings: Holdings): KeyState = KeyState.of(holdings, AccountState.of(holdings))

    private fun assertSameKeys(
        expected: KeyState,
        actual: KeyState,
        message: String,
    ) {
        assertEquals(expected.declaredBy, actual.declaredBy, "$message: declaredBy")
        assertEquals(expected.after, actual.after, "$message: after")
        assertEquals(expected.sealedTo, actual.sealedTo, "$message: sealedTo")
        assertEquals(expected.closed, actual.closed, "$message: closed")
        assertEquals(expected.held, actual.held, "$message: held")
        assertEquals(expected.privatePart, actual.privatePart, "$message: privatePart")
    }

    /** The closed keys as `KeyState` read them before the removals were grouped by collection. */
    private fun closedKeyByKey(
        holdings: Holdings,
        keys: KeyState,
    ): Set<CollectionKey> {
        val personRemoves = holdings.statements.values.filter { it is PersonRemove && it.by == holdings.host }
        val revokes = holdings.statements.values.filterIsInstance<Revoke>().filter { it.by == holdings.host }
        return keys.declaredBy.keys.filterTo(mutableSetOf()) { key ->
            val removals = personRemoves.map { it.id } + revokes
                .filter { revoke -> revoke.keys.declarations.any { it.collection == key.collection } }
                .map { it.id }
            removals.any { it !in keys.after.getValue(key) && it !in keys.declaredBy.getValue(key) }
        }
    }

    private companion object {
        const val ITEM_ID_SIZE = 16
    }
}
