package com.artemchep.keyguard.provider.nativeaccount.history

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.provider.nativeaccount.queryRows
import com.artemchep.keyguard.provider.nativeaccount.share.assertHoldsWhatKeyStateSays
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The generator of the history benchmark (`nativeHistoryBenchmark`) on a small account of about
 * 2 MiB, every statement checked against the module's taking rule as it is signed: it signs
 * each kind of the mix, both devices take the history and read it back as signed, the state and
 * the keys compute, and a rebuild gives the rows they hold.
 */
class NativeHistoryGeneratorTest {
    @Test
    fun `a small history has every kind of the mix and reads back on both devices`() {
        val dir = createTempDirectory("native-history-test").toFile()
        try {
            val manifest = NativeHistoryFixtures.build(dir, TARGET, MIX, verify = true, log = {})
            val fixture = NativeHistoryFixture(dir, manifest)
            val kinds = fixture.section("kind.").mapValues { (_, tally) -> tally.substringBefore(' ').toInt() }
            assertEquals(KINDS, kinds.keys.intersect(KINDS), "The kinds signed: $kinds.")
            assertTrue(fixture.heldBytes >= TARGET, "The devices hold ${fixture.heldBytes} bytes.")
            assertTrue(fixture.heldBytes < TARGET * 2, "The devices hold ${fixture.heldBytes} bytes.")

            val work = createTempDirectory("native-history-test-work").toFile()
            val host = fixture.openHost(work)
            val guest = fixture.openGuest(work)
            val peer = fixture.openPeer(work, 0)
            listOf(host, guest, peer).forEach { device -> assertHolds(device, fixture) }
            val statements = host.synced().getValue("statements")
            listOf(guest, peer).forEach { assertEquals(statements, it.synced().getValue("statements"), "$it") }
            assertTrue(fixture.guestDevices >= 1, "The guest has ${fixture.guestDevices} devices more.")

            val shape = fixture.section("shape.").mapValues { it.value.toInt() }
            val state = host.locked { AccountState.of(host.store().statementHoldings()) }
            assertEquals(shape["people"], state.people.count { it.value })
            assertEquals(shape["collections"], state.collections.size)
            assertEquals(shape["activeDevices"], state.devices.count { it.value.active })
            assertEquals(shape["removedPeople"], state.people.count { !it.value })
            assertEquals(shape["liveGrants"], state.access.keys.count { it.person != host.person })
            guest.assertHoldsWhatKeyStateSays()
            host.assertHoldsWhatKeyStateSays()
            listOf(host, guest, peer).forEach { it.checkAgainstRebuild() }
            work.deleteRecursively()
        } finally {
            dir.deleteRecursively()
        }
    }

    /** [device] holds what the generator signed: as many statements and bytes, the void ones void. */
    private fun assertHolds(
        device: SyncDevice,
        fixture: NativeHistoryFixture,
    ) {
        val held = device.locked { device.store().statements() }
        assertEquals(fixture.heldCount, held.statements.size, "$device: the statements held.")
        assertEquals(fixture.manifest.getProperty("voidCount").toInt(), held.foundVoid.size, "$device: void.")
        val bytes = queryRows(
            device.driver,
            device.accountId,
            "SELECT COALESCE(SUM(length(bytes)), 0) FROM nativeStatement WHERE accountId = ?",
            1,
        ).single().toLong()
        assertEquals(fixture.heldBytes, bytes, "$device: the bytes held.")
    }

    private companion object {
        const val TARGET = 2L * 1_048_576

        /**
         * Few people and collections, so that every kind comes within 2 MiB; removals of at most
         * 14,000 bytes leave the readers' keyboxes to `rekey` statements.
         */
        val MIX = NativeHistoryMix(
            people = 8,
            devicesPerPerson = 4,
            collections = 10,
            grantsPerPerson = 2..6,
            guestDevices = 3,
            guestGrants = 4,
            keptPeople = 4,
            removalLimit = 14_000,
        )

        val KINDS = setOf(
            "personAdd",
            "personRemove",
            "deviceAdd",
            "deviceRemove",
            "create",
            "grant",
            "revoke",
            "rekey",
            "purge",
        )
    }
}
