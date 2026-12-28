package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.nativeaccount.link.LinkedVault
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.sync.NativePeers
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.TestMail
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.laterBuildSettings
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.sessionOf
import com.artemchep.keyguard.provider.nativeaccount.sync.settle
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

/**
 * What is still to be left to a device in the mailbox is dropped only for what truly went: not
 * what a session left out because the peer reads none of its formats, and, below the account's
 * minimum version, not by age or by count either, while its ends still go alone.
 */
class NativeBelowMinimumBookkeepingTest {
    @Test
    fun `what a peer reading no format of this build's was not handed stays to be left to it`() {
        val h1 = shareableHost("H1")
        val family = h1.createCollection("Family")
        val h2 = pairDevice(h1, "H2")
        settle(listOf(h1, h2))
        h1.saved(NativeChange.NewItem(noteRow("Fresh"), family.toString()))
        val owed = h1.outbox(h2.device)
        assertTrue(owed.isNotEmpty(), "H1 has nothing to leave H2.")
        // A later build of H2 that reads format 2 alone: H1's session with it hands it nothing.
        h2.formats = listOf(2uL)
        h2.restart()
        sessionOf(h1, h2)
        assertEquals(owed, h1.outbox(h2.device), "What did not go was taken as handed.")
    }

    @Test
    fun `below the minimum a leaving turn drops no owed row of a device the mailbox leaves nothing to now`() =
        realTime {
            val a = firstDevice("A")
            val b = pairDevice(a, "B")
            val c = pairDevice(a, "C")
            val d = pairDevice(a, "D")
            settle(listOf(a, b, c, d))
            // The mailbox leaves the two devices of a person met most recently: B and D.
            val met = { device: SyncDevice, minutes: Int ->
                a.locked { NativePeers(it, a.accountId).recordMet(device.device, a.now + minutes.minutes) }
            }
            met(b, 3)
            met(c, 1)
            met(d, 2)
            a.saved(NativeChange.NewItem(noteRow("Owed")))
            val owed = a.outbox(d.device)
            assertTrue(owed.isNotEmpty(), "A has nothing to leave D.")
            // C is met after D: D, still active, is left nothing now. And the minimum rises.
            met(c, 4)
            takeByHand(a, a, Bundle(statements = listOf(a.laterBuildSettings(2uL))))

            val mail = TestMail()
            LinkedVault(a, mail.relay).use { vault -> vault.links.exchange(a.accountId) }
            assertEquals(owed, a.outbox(d.device), "A row owed to D was dropped below the minimum.")
        }

    @Test
    fun `below the minimum a leaving turn drops no owed row older than thirty days, and leaves the ends alone`() =
        realTime {
            val h1 = shareableHost("H1")
            val family = h1.createCollection("Family")
            val h2 = pairDevice(h1, "H2")
            val h3 = pairDevice(h1, "H3")
            settle(listOf(h1, h2, h3))
            h1.saved(NativeChange.NewItem(noteRow("Owed"), family.toString()))
            settle(listOf(h1, h2))
            takeByHand(h2, h1, Bundle(statements = listOf(h1.laterBuildSettings(2uL))))
            val owed = h2.outbox(h3.device)
            assertTrue(owed.isNotEmpty(), "H2 has nothing to leave H3.")

            // Older than thirty days. H3 is in use still: met lately, so it is left items.
            h2.now = h2.now + 31.days
            h2.locked { NativePeers(it, h2.accountId).recordMet(h3.device, h2.now) }
            val mail = TestMail()
            LinkedVault(h2, mail.relay).use { vault -> vault.links.exchange(h2.accountId) }
            assertEquals(owed, h2.outbox(h3.device), "A row was dropped by age below the minimum.")
            val left = mail.opened(h2, h3)
            assertTrue(left.isNotEmpty(), "No item with the ends was left.")
            assertTrue(left.all { it.statements.isEmpty() && it.entries.isEmpty() && it.payloads.isEmpty() })
            assertTrue(left.any { !it.ends.isEmpty }, "The ends did not go.")
        }
}
