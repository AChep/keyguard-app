package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.give.WaitsFor
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.nativeaccount.history.CountingDriver
import com.artemchep.keyguard.provider.nativeaccount.share.hostCreate
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.person
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Each path that takes a `deviceAdd` must record the device's person in `nativePeer.person`. Other
 * statements must avoid reading device rows regardless of account size.
 */
class NativePersonRecordTest {
    @Test
    fun `a statement taken that adds no device reads no device's row`() {
        val host = firstDevice("H", driver = CountingDriver(openDriver()), type = AccountType.Shareable)
        val b = pairDevice(host, "B", driver = CountingDriver(openDriver()))
        val c = pairDevice(host, "C")
        val guest = inviteGuest(host, "Guest")
        settle(listOf(host, b, c, guest))

        // A command of the host's.
        var reads = host.personReads
        val collection = host.hostCreate("Work")
        assertEquals(0L, host.personReads - reads, "The host's command read a device's row.")

        // An arrival.
        reads = b.personReads
        takeByHand(b, host, Bundle(statements = listOf(host.statementBytes(collection))))
        assertTrue(collection in b.heldStatements())
        assertEquals(0L, b.personReads - reads, "The arrival read a device's row.")
    }

    @Test
    fun `a deviceAdd taken records its device's person, on each path`() {
        val host = firstDevice("H", type = AccountType.Shareable)
        val b = pairDevice(host, "B", driver = CountingDriver(openDriver()))

        // The device that showed the code takes the new one's deviceAdd; the new device installs
        // the history, the deviceAdd of each device before it.
        assertEquals(host.person, host.personOf(b))
        assertEquals(host.person, b.personOf(host))
        val guest = inviteGuest(host, "Guest")
        assertEquals(guest.person, host.personOf(guest))
        assertEquals(host.person, guest.personOf(host))
        assertEquals(host.person, guest.personOf(b))

        // An arrival: one read, of the new device's row.
        val c = pairDevice(host, "C")
        assertNull(b.personOf(c))
        val reads = b.personReads
        takeByHand(b, host, Bundle(statements = listOf(host.statementBytes(c.device))))
        assertEquals(1L, b.personReads - reads)
        assertEquals(host.person, b.personOf(c))

        // What woke in the inbox: D's deviceAdd waits there, as a statement whose signer was not
        // held yet waits; the next arrival of a statement takes it.
        val d = pairDevice(host, "D")
        b.locked { database ->
            val bytes = host.statementBytes(d.device).toByteArray()
            val kind = NativeInboxKind.Statement
            val waiting = NativeWaiting(host.device, kind, d.device, bytes, null, null, emptyMap(), asked = false)
            NativeInboxStore(database, b.accountId).put(waiting, setOf(WaitsFor.Statement), b.now)
        }
        assertNull(b.personOf(d))
        takeByHand(b, host, Bundle(statements = listOf(host.statementBytes(host.device))))
        assertTrue(d.device in b.heldStatements(), "D's deviceAdd did not wake.")
        assertEquals(host.person, b.personOf(d))

        // A mailbox item: the host leaves F's deviceAdd to B, which takes it in a round. B was
        // met, so that it is the one of the host's own devices the host leaves items for.
        host.met(b)
        val f = pairDevice(host, "F")
        val mail = TestMail()
        NativeLeaveRunner(host, mail).use { assertTrue(it.leaveDue()) }
        assertNull(b.personOf(f))
        NativeLeaveRunner(b, mail).use { it.fetchRound() }
        assertTrue(f.device in b.heldStatements(), "B took no item of F's deviceAdd.")
        assertEquals(host.person, b.personOf(f))

        // A pairing's install: every device of the history, in one read of their rows.
        val g = pairDevice(host, "G", driver = CountingDriver(openDriver()))
        val installReads = g.personReads
        listOf(host, b, c, d, f).forEach { assertEquals(host.person, g.personOf(it), "$it") }
        assertEquals(guest.person, g.personOf(guest))
        assertEquals(1L, installReads, "The reads of the install.")
    }

    // ------------------------------------------------------------------------ support

    private fun SyncDevice.heldStatements(): Set<Id> = locked { store().statements().statements.keys }

    private fun SyncDevice.statementBytes(id: Id): PublicBytes =
        PublicBytes(checkNotNull(locked { store().statementBytes(id) }))

    /** The person [this] device recorded of [device]. */
    private fun SyncDevice.personOf(device: SyncDevice): Id? =
        locked { NativePeers(it, accountId).person(device.device) }

    /** The reads of devices' persons [this] device's driver made so far: of one row, or of many at once. */
    private val SyncDevice.personReads: Long
        get() = (driver as CountingDriver).let { it.peerReads.get() + it.personChunkReads.get() }

    /** [this] device met [device] just now. */
    private fun SyncDevice.met(device: SyncDevice) = locked { NativePeers(it, accountId).recordMet(device.device, now) }
}
