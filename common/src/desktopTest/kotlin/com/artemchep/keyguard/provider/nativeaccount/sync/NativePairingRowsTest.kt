package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.share.hostCreate
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.share.shareableHost
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutbox
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutboxIds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Pairing queues only the new device's own `deviceAdd`. The
 * device that showed the code delivers the installed history. If a peer later reports a gap,
 * `NativeMailboxLeave.shown` queues the missing statement on the new device.
 */
class NativePairingRowsTest {
    @Test
    fun `a device a pairing adds writes rows of its own deviceAdd alone, none of the history`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        val d = pairDevice(a, "D")
        assertTrue(d.token.relayStorage, "The new device keeps relay storage on, as the app does by default.")
        // The history: the genesis, and the deviceAdd of each device before it.
        assertTrue(listOf(a, b, c).all { it.device in d.heldStatements() })
        val rows = d.outboxObjects()
        assertTrue(rows.isNotEmpty(), "The new device's own deviceAdd is left to the others.")
        assertEquals(setOf(d.device), rows, "Rows of the history the pairing installed.")
    }

    @Test
    fun `a device an invitation adds writes rows of its own deviceAdd alone, none of the history`() {
        val host = shareableHost("H")
        host.hostCreate("Family")
        val guest = inviteGuest(host, "Guest")
        assertTrue(guest.token.relayStorage)
        // The history, with the `personAdd` the host signed for the guest.
        assertTrue(guest.person in guest.heldStatements())
        val rows = guest.outboxObjects()
        assertTrue(rows.isNotEmpty(), "The guest's own deviceAdd is left to the host.")
        assertEquals(setOf(guest.device), rows, "Rows of the history the invitation installed.")
    }

    /**
     * H3 lacks X, a statement of the guest's person that H1 holds and that H1 and G1 no longer
     * have rows of for H3 (gone by age, say). H2, a new device of the host that H1 shows the code
     * to, installs X with the history and writes no row of it. H3 leaves H2 an item of its ends,
     * as for a device it was never told them; H2 takes it, writes X's row for H3 then, and leaves
     * it; H3 takes it.
     */
    @Test
    fun `a device that lacks a statement of the history is left it once it shows so`() {
        val h1 = shareableHost("H1")
        val h3 = pairDevice(h1, "H3")
        val g1 = inviteGuest(h1, "Guest")
        settle(listOf(h1, h3, g1))
        // X: the guest's second device, which H1 takes from G1. H3 does not.
        val g2 = pairDevice(g1, "G2")
        val x = g2.device
        g2.driver.close()
        takeByHand(h1, g1, Bundle(statements = listOf(g1.statementBytes(x))))
        assertTrue(x in h1.heldStatements() && x !in h3.heldStatements())
        listOf(h1, g1).forEach { it.dropRows(h3.device, x) }

        val h2 = pairDevice(h1, "H2")
        assertTrue(x in h2.heldStatements())
        assertFalse(x in h2.outboxObjects(), "The install wrote a row of the history.")
        // H3 takes H2's deviceAdd, which H1 left it; it is H3's receiver of the host's person.
        takeByHand(h3, h1, Bundle(statements = listOf(h1.statementBytes(h2.device))))
        h3.met(h2)

        val mail = TestMail()
        NativeLeaveRunner(h3, mail).use { assertTrue(it.leaveDue()) }
        assertTrue(mail.opened(h3, h2).any { !it.ends.isEmpty }, "H3 left H2 no item of its ends.")
        NativeLeaveRunner(h2, mail).use { runner ->
            runner.fetchRound()
            assertTrue(x in h2.outboxIds(h3.device).statements, "H2 wrote no row of what H3 showed it lacks.")
            assertTrue(runner.leaveDue())
        }
        assertTrue(mail.opened(h2, h3).any { x in it.statements.map(::idOf) }, "H2 left H3 no item of X.")
        NativeLeaveRunner(h3, mail).use { it.fetchRound() }
        assertTrue(x in h3.heldStatements(), "H3 did not take X from H2's item.")
    }

    // ------------------------------------------------------------------------ support

    private fun SyncDevice.heldStatements(): Set<Id> = locked { store().statements().statements.keys }

    private fun SyncDevice.statementBytes(id: Id): PublicBytes =
        PublicBytes(checkNotNull(locked { store().statementBytes(id) }))

    /** The objects of every row of [this] device's outbox, toward any device. */
    private fun SyncDevice.outboxObjects(): Set<Id> =
        rows("SELECT hex(objectId) FROM nativeOutbox WHERE accountId = ?", 1).mapTo(HashSet()) { Id.parseHex(it) }

    private fun SyncDevice.outboxIds(receiver: Id): NativeOutboxIds =
        locked { NativeOutbox(it, accountId).rows(receiver) }

    /** The row of [statement] toward [receiver] goes, as one does by age. */
    private fun SyncDevice.dropRows(
        receiver: Id,
        statement: Id,
    ) = locked { database ->
        database.transaction { NativeOutbox(database, accountId).remove(receiver, NativeOutboxIds(listOf(statement))) }
    }

    /** [this] device met [device] just now. */
    private fun SyncDevice.met(device: SyncDevice) = locked { NativePeers(it, accountId).recordMet(device.device, now) }

    private fun idOf(bytes: PublicBytes): Id =
        checkNotNull((Statements(testEnrolment.primitives).read(bytes.toByteArray()) as? Read.Ok)?.value?.id)
}
