package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeKind
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeLimits
import com.artemchep.keyguard.feature.nativeaccount.give.PeerView
import com.artemchep.keyguard.feature.nativeaccount.give.lackingStatementIds
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeMailboxFetch
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.TestMail
import com.artemchep.keyguard.provider.nativeaccount.sync.handOverByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.mailboxStatements
import com.artemchep.keyguard.provider.nativeaccount.sync.makeItem
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days

class NativeGuestStatementWaitTest {
    private val host = shareableHost("Host")
    private val receiver = pairDevice(host, "Receiver")
    private val control = pairDevice(host, "Control")
    private val family = host.hostCreate("Family")
    private val guest = inviteGuest(host, "Guest")
    private val lost = pairDevice(guest, "Lost")
    private val grant = host.hostGrant(family, guest.person, GrantLevel.Edit)
    private val removal = assertIs<NativeHostAnswer.Signed>(
        runBlocking { guest.removeDevice(lost.device, lost = true) },
    ).statements.single()

    private val devices = listOf(guest.bytes(removal), guest.bytes(lost.device), guest.bytes(guest.device))
    private val proof = listOf(host.bytes(guest.person), host.bytes(family), host.bytes(grant))

    private fun session(
        to: SyncDevice,
        bundle: Bundle,
    ) {
        assertEquals(0, takeByHand(to, host, bundle).refused)
    }

    private fun mail(
        to: SyncDevice,
        bundle: Bundle,
    ) {
        val mail = TestMail()
        mail.put(host, to, listOf(makeItem(host, to, bundle)))
        runBlocking {
            NativeMailboxFetch(to.manager, to.primitives, to.sessions, to.clock)
                .round(to.accountId, mail.mailbox, mail.ticket, mail.limits)
        }
        assertTrue(mail.slot(host, to).isEmpty())
    }

    @Test
    fun `session waits for the guest across restart`() = waitForGuest(::session)

    @Test
    fun `mail can be deleted after the wait is durable`() = waitForGuest(::mail)

    private fun waitForGuest(deliver: (SyncDevice, Bundle) -> Unit) {
        deliver(receiver, Bundle(statements = devices))
        receiver.restart()
        assertEquals(3L, receiver.inboxCount())
        val codec = Statements(receiver.primitives)
        val before = receiver.locked { db ->
            val waiting = mailboxStatements(db, receiver.accountId, codec, null)
            assertEquals(3, waiting.size)
            assertSame(waiting, mailboxStatements(db, receiver.accountId, codec, waiting))
            val missing = lackingStatementIds(receiver.store().giverState(), waiting.values)
            assertTrue(guest.person in missing[host.person].orEmpty())
            waiting
        }
        deliver(receiver, Bundle(statements = proof))
        compareWithSignerFirst(deliver)
        deliver(receiver, Bundle(statements = devices))
        assertEquals(0L, receiver.inboxCount())
        receiver.locked { db ->
            assertTrue(mailboxStatements(db, receiver.accountId, codec, before).isEmpty())
        }
    }

    @Test
    fun `deferring another giver's statement copy leaves the first wait intact`() {
        val offered = Bundle(statements = listOf(devices.last()))
        val size = devices.last().size.toLong()
        session(control, offered)
        assertEquals(1L, control.inboxCount())
        control.now += 1.days
        control.intakeLimits = IntakeLimits(hostStatements = size)
        control.useUp(host.person, IntakeKind.Statements, 1)
        assertTrue(takeByHand(control, receiver, offered).putOff)
        assertEquals(1L, control.inboxCount())
        assertEquals(1L, control.intakeOf(host.person, IntakeKind.Statements))
        control.now += 1.days
        assertFalse(takeByHand(control, receiver, offered).putOff)
        assertEquals(2L, control.inboxCount())
        assertEquals(size, control.intakeOf(host.person, IntakeKind.Statements))
        assertFalse(takeByHand(control, receiver, offered).putOff)
        assertEquals(size, control.intakeOf(host.person, IntakeKind.Statements))
        control.intakeLimits = IntakeLimits()
        session(control, Bundle(statements = proof))
        assertEquals(0L, control.inboxCount())
    }

    @Test
    fun `guest statements and their signer can arrive together in reverse order`() {
        session(receiver, Bundle(statements = devices + proof))
        compareWithSignerFirst(::session)
    }

    @Test
    fun `one mail item can contain the guest statements before the signer`() {
        mail(receiver, Bundle(statements = devices + proof))
        compareWithSignerFirst(::mail)
    }

    private fun compareWithSignerFirst(deliver: (SyncDevice, Bundle) -> Unit) {
        deliver(control, Bundle(statements = proof))
        deliver(control, Bundle(statements = devices))
        // Give both hosts the same real guest chain without resending any device statement.
        handOverByHand(host, guest).bundles.forEach { takeByHand(guest, host, it) }
        guest.saved(NativeChange.NewItem(noteRow("Shared"), family.toString()))
        val entries = handOverByHand(guest, host).bundles.flatMap { it.entries }
        assertTrue(entries.isNotEmpty())
        listOf(control, receiver).forEach { takeByHand(it, host, Bundle(entries = entries)) }
        val expected = checkAndRemove(control)
        assertTrue(ChainId(guest.device, grant) in expected.cuts)
        val actual = checkAndRemove(receiver)
        assertEquals(expected.last, actual.last)
        assertEquals(expected.cuts, actual.cuts)
    }

    private fun checkAndRemove(device: SyncDevice): PersonRemove {
        assertEquals(0L, device.inboxCount())
        device.locked {
            val state = device.store().giverState()
            assertTrue(removal in state.statements.statements)
            val chain = ChainId(host.device, family)
            assertTrue(PeerView(state, guest.device).mayHand(chain))
            assertFalse(PeerView(state, lost.device).mayHand(chain))
        }
        val cut = device.hostRemove(RemovalTarget.PersonRemove(guest.person))
        return device.locked { assertIs<PersonRemove>(device.store().statements().statements[cut]) }
    }

    @Test
    fun `a pending statement whose signature fails is refused when the signer arrives`() {
        val bad = devices.map { bytes ->
            PublicBytes(bytes.toByteArray().also { it[it.lastIndex] = it.last().inc() })
        }
        takeByHand(receiver, host, Bundle(statements = bad))
        assertEquals(3L, receiver.inboxCount())
        val taken = takeByHand(receiver, host, Bundle(statements = proof))
        val codec = Statements(receiver.primitives)
        assertEquals(bad.map { codec.idOf(it.toByteArray()) }.toSet(), taken.refusedStatements)
        assertEquals(0L, receiver.inboxCount())
    }
}

private fun SyncDevice.bytes(id: Id) = locked { PublicBytes(checkNotNull(store().statementBytes(id))) }
