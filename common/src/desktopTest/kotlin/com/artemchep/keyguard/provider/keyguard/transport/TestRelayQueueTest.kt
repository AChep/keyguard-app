package com.artemchep.keyguard.provider.keyguard.transport

import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.provider.keyguard.session.eventually
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.nativeaccount.transport.TestRelayWire
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/** A connection that the real connector holds on the tests' relay is good for its queue slots. */
class TestRelayQueueTest {
    private val endpoint = RelayEndpoint("https://relay.example.com")

    @Test
    fun `a connection held with no room gets a ticket, and a closed connector ends what it runs`() = realTime {
        // The real clock: the connector runs its WebSockets on a dispatcher of its own.
        val relay = TestRelay(mailbox = TestRelayMailbox())
        val queue = relay.queues.get(endpoint)
        val wire = TestRelayWire(relay)
        val connector = ClosableKeyguardRelayConnector(dialerOf = { wire })
        val invite = RelayRoom.forInvite(ByteArray(32) { 1 }, NativeCryptoGenerator())
        val hold = connector.hold(endpoint)
        val room = connector.open(endpoint, invite)
        try {
            val holding = launch { assertFailsWith<TransportException> { hold.run() } }
            eventually { hold.state.value is RelayHoldState.Open }
            val opened = assertIs<RelayHoldState.Open>(hold.state.value)
            assertEquals(RelayMailboxQueueLimits(batch = RelayMailboxQueueBatchLimits()), opened.limits.mailboxQueue)
            val ref = RelayQueueRef(assertNotNull(opened.ticket), "01".repeat(32))
            val added = assertIs<RelayQueueResult.Done<RelayQueueAdded>>(queue.add(ref, "held".encodeToByteArray()))
            val listed = assertIs<RelayQueueResult.Done<List<RelayQueueEntry>>>(queue.list(ref))
            assertEquals(listOf(added.value.entry), listed.value.map { it.entry })
            val joined = launch { assertFailsWith<TransportException> { room.run() } }
            eventually { room.client.state.value is RelayState.Joined }

            // Closed: its WebSockets are gone, and their ticket is refused.
            connector.close()
            withTimeout(10_000L) {
                holding.join()
                joined.join()
            }
            eventually { wire.open.get() == 0 }
            assertEquals(RelayQueueResult.TicketRequired, queue.list(ref))

            // Nothing runs on it any more.
            val dials = wire.dials.get()
            assertFailsWith<TransportException> { hold.run() }
            assertFailsWith<TransportException> { connector.open(endpoint, invite).run() }
            assertEquals(dials, wire.dials.get())
        } finally {
            connector.close()
        }
    }
}
