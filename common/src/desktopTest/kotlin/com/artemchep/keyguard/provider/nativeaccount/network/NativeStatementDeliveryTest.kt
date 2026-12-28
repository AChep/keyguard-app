package com.artemchep.keyguard.provider.nativeaccount.network

import com.artemchep.keyguard.feature.nativeaccount.account.AccessLevel
import com.artemchep.keyguard.feature.nativeaccount.codec.Ask
import com.artemchep.keyguard.feature.nativeaccount.codec.AskKind
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.give.HOST_STATEMENTS_PER_DAY
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeKind
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.session.ASKS_LIMIT
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.keyguard.transport.TestRelayMailbox
import com.artemchep.keyguard.provider.nativeaccount.history.encryptedHistoryDriver
import com.artemchep.keyguard.provider.nativeaccount.share.handOver
import com.artemchep.keyguard.provider.nativeaccount.share.hostCreate
import com.artemchep.keyguard.provider.nativeaccount.share.hostGrant
import com.artemchep.keyguard.provider.nativeaccount.share.intakeOf
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.share.shareableHost
import com.artemchep.keyguard.provider.nativeaccount.share.state
import com.artemchep.keyguard.provider.nativeaccount.share.useUp
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeLeaveRunner
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessionEnd
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.TestMail
import com.artemchep.keyguard.provider.nativeaccount.sync.lackHeaders
import com.artemchep.keyguard.provider.nativeaccount.sync.statementIds
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class NativeStatementDeliveryTest {
    @Test
    fun `an owed grant survives quota exhaustion expiry rotation and encrypted reopen`() = networkTest {
        val host = device(shareableHost())
        val file = host.blobRoot.resolve("guest.sqlite").toFile()
        var guest = device(inviteGuest(host, "Guest", encryptedHistoryDriver(file)))
        val work = host.hostCreate("Work")
        host.hostGrant(work, guest.person, GrantLevel.View)
        handOver(host, guest)
        val grant = host.hostGrant(work, guest.person, GrantLevel.Edit)
        val signed = assertNotNull(host.store().statementBytes(grant))
        // A successor makes a hole behind an equal tip. Neither device writes again.
        val next = host.hostCreate("Next")
        val bytes = PublicBytes(assertNotNull(host.store().statementBytes(next)))
        takeByHand(guest, host, Bundle(statements = listOf(bytes)))
        assertNull(guest.store().statementBytes(grant))
        assertEquals(AccessLevel.View, guest.state().accessOf(guest.person, work))
        val queuedAt = guest.now.epochSeconds
        var relayTime = queuedAt
        val mail = TestMail(TestRelay(mailbox = TestRelayMailbox(nowSeconds = { relayTime })))
        deferMail(host, guest, mail, grant)
        guest = reopen(guest, file)
        assertEquals(HOST_STATEMENTS_PER_DAY, guest.intakeOf(host.person, IntakeKind.Statements))
        assertNull(guest.store().statementBytes(grant))
        relayTime = mail.slot(host, guest).maxOf { it.expiresAt }
        offline((relayTime - queuedAt).seconds.inWholeMilliseconds)
        assertTrue(mail.slot(host, guest).isEmpty())
        assertEquals(0L, guest.intakeOf(host.person, IntakeKind.Statements))
        host.restart()
        // Enough synthetic header requests to require two pages. The signed backlog
        // stays fixed, and each connection sees the same delay, even after a reboot.
        val item = ByteArray(32) { 9 }
        guest.lackHeaders(ASKS_LIMIT + 1, item)
        guest.checkArrivals = false
        val first = rotateBeforeReply(guest, host, grant)
        assertTrue(Ask(AskKind.Statement, grant) in first)
        guest = reopen(guest, file)
        assertNull(guest.store().statementBytes(grant))
        guest.checkArrivals = false
        // The direct request may be deferred for a day. The host still owes
        // the grant from the differing statement rows, even without a new ask.
        repeat(2) { rotateBeforeReply(guest, host, grant) }
        val response = exchange(guest, host, downloadStall = slowReply)
        assertContentEquals(signed, guest.store().statementBytes(grant), response.toString())
        assertEquals(AccessLevel.Edit, guest.state().accessOf(guest.person, work))
        assertEquals(signed.size.toLong(), guest.intakeOf(host.person, IntakeKind.Statements))
        // Remove only the synthetic pressure before comparing with an independent rebuild.
        guest.database.nativeAskQueries.deleteByItem(guest.accountId, work.toByteArray(), item)
        guest = reopen(guest, file)
        guest.checkAgainstRebuild()
        assertTrue(exchange(guest, host).settled)
        assertContentEquals(signed, guest.store().statementBytes(grant))
        assertEquals(signed.size.toLong(), guest.intakeOf(host.person, IntakeKind.Statements))
    }

    private fun deferMail(
        host: SyncDevice,
        guest: SyncDevice,
        mail: TestMail,
        grant: Id,
    ) {
        val used = guest.intakeOf(host.person, IntakeKind.Statements)
        guest.useUp(host.person, IntakeKind.Statements, HOST_STATEMENTS_PER_DAY - used)
        NativeLeaveRunner(host, mail).use { assertTrue(it.leaveDue()) }
        assertTrue(mail.opened(host, guest).any { grant in it.statementIds(guest) })
        NativeLeaveRunner(guest, mail).use { it.fetchRound() }
        assertTrue(mail.requests("GET") > 0)
        assertTrue(mail.opened(host, guest).any { grant in it.statementIds(guest) })
        assertNull(guest.store().statementBytes(grant))
    }

    // Let Hello and Ends through, then hold the answer past the normal ask grace.
    private val slowReply = Stall(afterFrames = 2, durationMs = 10_000)

    private suspend fun NetworkTrial.rotateBeforeReply(
        guest: SyncDevice,
        host: SyncDevice,
        grant: Id,
    ): List<Ask> {
        var rotated = false
        guest.beforeRotation = { rotated = true }
        val slow = exchange(guest, host, downloadStall = slowReply)
        val asks = guest.givenMessages.mapNotNull { (_, part) -> (part as? SessionMessage.BundlePart)?.bundle }
            .flatMap { it.asks }
        assertEquals(ASKS_LIMIT, asks.size)
        assertTrue(rotated && NativeSessionEnd.Spent in slow.ends, slow.toString())
        assertFalse(slow.settled)
        assertTrue(guest.sessions.hasSweep(guest.accountId, host.device))
        assertTrue(
            host.givenMessages.any { (_, part) ->
                part is SessionMessage.BundlePart && grant in part.bundle.statementIds(guest)
            },
            slow.toString(),
        )
        assertNull(guest.store().statementBytes(grant), slow.toString())
        return asks
    }
}
