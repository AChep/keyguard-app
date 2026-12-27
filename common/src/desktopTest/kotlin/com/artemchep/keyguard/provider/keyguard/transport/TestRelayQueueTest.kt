package com.artemchep.keyguard.provider.keyguard.transport

import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.feature.p2psync.mailbox.MailboxKind
import com.artemchep.keyguard.provider.keyguard.session.eventually
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.nativeaccount.transport.TestRelayWire
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/** The queue slots of the tests' relay keep the rules of the relay. */
// One function per rule, and the helpers that read the results.
@Suppress("TooManyFunctions")
class TestRelayQueueTest {
    private val endpoint = RelayEndpoint("https://relay.example.com")

    private var now = 1_000_000L

    private val mailbox = TestRelayMailbox(nowSeconds = { now })

    private val relay = TestRelay(mailbox = mailbox)

    private val queue = relay.queues.get(endpoint)

    private fun slot(n: Int): String = n.toString(16).padStart(2, '0').repeat(32)

    private fun ref(
        slot: Int = 1,
        ticket: String = checkNotNull(relay.openTicket()),
    ) = RelayQueueRef(ticket, slot(slot))

    @Test
    fun `an item is named by its body, and the same body is one item`() = runBlocking<Unit> {
        val ref = ref()
        val week = now + MAX_TTL_SECONDS
        assertEquals(
            RelayQueueResult.Done(RelayQueueAdded(entryOf("first"), week)),
            queue.add(ref, bytes("first")),
        )
        val hour = now + 3_600
        assertEquals(hour, added(queue.add(ref, bytes("second"), ttlSeconds = 3_600)).expiresAt)
        queue.add(ref, bytes("third"))
        assertEquals(
            listOf(
                RelayQueueEntry(entryOf("first"), 5, week),
                RelayQueueEntry(entryOf("second"), 6, hour),
                RelayQueueEntry(entryOf("third"), 5, week),
            ),
            listed(ref),
        )
        // A slot nobody used lists as empty.
        assertEquals(emptyList(), listed(ref(slot = 9, ticket = ref.ticket)))

        val fetched = assertIs<RelayQueueResult.Done<RelayQueueItem>>(queue.fetch(ref, entryOf("second"), 100))
        assertContentEquals(bytes("second"), fetched.value.body)
        assertEquals(hour, fetched.value.expiresAt)
        // Deleted, and deleted again.
        repeat(2) { assertEquals(RelayQueueResult.Done(Unit), queue.delete(ref, entryOf("second"))) }
        assertEquals(RelayQueueResult.NotFound, queue.fetch(ref, entryOf("second"), 100))

        // The same body again is the same item: its entry and its first expiry.
        now += 10
        assertEquals(
            RelayQueueResult.Done(RelayQueueAdded(entryOf("first"), week)),
            queue.add(ref, bytes("first")),
        )
        queue.add(ref, bytes("fourth"))
        assertEquals(
            listOf(entryOf("first"), entryOf("third"), entryOf("fourth")),
            listed(ref).map { it.entry },
        )
        // Slots do not see each other.
        assertEquals(RelayQueueResult.NotFound, queue.fetch(ref(slot = 2, ticket = ref.ticket), entryOf("first"), 100))
    }

    @Test
    fun `a slot holds 64 items and 4 MiB, and an item 256 KiB`() = runBlocking<Unit> {
        val ref = ref()
        repeat(64) { n -> added(queue.add(ref, bytes("item $n"))) }
        assertEquals(RelayQueueResult.SlotFull(300), queue.add(ref, bytes("item 64")))
        // From the length alone: even a body the slot holds.
        assertEquals(RelayQueueResult.SlotFull(300), queue.add(ref, bytes("item 0")))
        assertEquals(64, listed(ref).size)
        // Other slots have their own room.
        added(queue.add(ref(slot = 2, ticket = ref.ticket), bytes("item 64")))

        val big = ref(slot = 3, ticket = ref.ticket)
        val largest = { n: Int -> ByteArray(RelayMailboxQueueLimits.MAX_ITEM_BYTES) { n.toByte() } }
        repeat(16) { n -> added(queue.add(big, largest(n))) }
        assertEquals(RelayQueueResult.SlotFull(300), queue.add(big, bytes("y")))
        queue.delete(big, entryOf(largest(0)))
        added(queue.add(big, bytes("y")))

        assertEquals(
            RelayQueueResult.TooLarge(),
            queue.add(ref(slot = 4, ticket = ref.ticket), ByteArray(RelayMailboxQueueLimits.MAX_ITEM_BYTES + 1)),
        )
    }

    @Test
    fun `an expired item is gone and frees its room`() = runBlocking<Unit> {
        val ref = ref()
        // A lifetime is a minute at least.
        assertEquals(now + 60, added(queue.add(ref, bytes("short"), ttlSeconds = 1)).expiresAt)
        repeat(63) { n -> added(queue.add(ref, bytes("item $n"))) }
        assertEquals(RelayQueueResult.SlotFull(300), queue.add(ref, bytes("item 63")))

        now += 60
        assertEquals(RelayQueueResult.NotFound, queue.fetch(ref, entryOf("short"), 100))
        assertEquals(63, listed(ref).size)
        added(queue.add(ref, bytes("item 63")))
        assertEquals(RelayQueueResult.SlotFull(300), queue.add(ref, bytes("item 64")))
    }

    @Test
    fun `the ticket of an open connection is good for the queue, in a room or not`() = runBlocking<Unit> {
        val ticket = checkNotNull(relay.openTicket())
        added(queue.add(ref(ticket = ticket), bytes("from no room")))
        // State and blob still need a room.
        val state = RelayMailboxRef(ticket, MailboxKind.STATE, "ab".repeat(32))
        assertEquals(
            RelayMailboxResult.Failed(RelayMailboxError.TICKET_REQUIRED),
            mailbox.put(state, tag = "0".repeat(32), ttlSeconds = 60, body = ByteArray(1)),
        )
        // A connection that sent nothing for five minutes, until it sends a frame.
        now += 5 * 60 + 1
        assertEquals(RelayQueueResult.TicketRequired, queue.list(ref(ticket = ticket)))
        relay.touchTicket(ticket)
        assertEquals(1, listed(ref(ticket = ticket)).size)
        // A closed connection, or a ticket the relay never drew.
        relay.closeTicket(ticket)
        assertEquals(RelayQueueResult.TicketRequired, queue.list(ref(ticket = ticket)))
        assertEquals(RelayQueueResult.TicketRequired, queue.list(ref(ticket = "f".repeat(32))))

        // The ticket of a joined connection is good too.
        val joined = relay.room().join()
        assertEquals(1, listed(ref(ticket = checkNotNull(joined.ticket))).size)
        // A relay without a mailbox draws no ticket.
        assertEquals(null, TestRelay().openTicket())
    }

    @Test
    fun `queue lifetimes reject negatives and use a cap of at least two days`() = runBlocking<Unit> {
        val mailbox = TestRelayMailbox(limits = RelayMailboxLimits(ttlSeconds = 3_600L), nowSeconds = { now })
        val relay = TestRelay(mailbox = mailbox)
        val ref = ref(ticket = checkNotNull(relay.openTicket()))
        assertEquals(RelayQueueResult.Failed(RelayMailboxError.BAD_REQUEST), mailbox.add(ref, bytes("bad"), -1L))
        assertEquals(emptyList(), mailbox.queueItems(ref.slot))
        val twoDays = 2L * 24L * 60L * 60L
        assertEquals(now + twoDays, added(mailbox.add(ref, bytes("default"))).expiresAt)
        assertEquals(now + twoDays, added(mailbox.add(ref, bytes("long"), twoDays + 1L)).expiresAt)
        assertEquals(now + 60L, added(mailbox.add(ref, bytes("short"), 0L)).expiresAt)
    }

    @Test
    fun `a batch lists slots in request order and reports the indices it could not delete`() = runBlocking<Unit> {
        val first = ref()
        val second = ref(slot = 2, ticket = first.ticket)
        val third = ref(slot = 3, ticket = first.ticket)
        val a = added(queue.add(first, bytes("a"))).entry
        val b = added(queue.add(second, bytes("b"))).entry
        val c = added(queue.add(first, bytes("c"))).entry
        mailbox.queueRequests.clear()

        val listed = assertIs<RelayQueueResult.Done<List<List<RelayQueueEntry>>>>(
            queue.listMany(listOf(second, third, first)),
        ).value
        assertEquals(listOf(listOf(b), emptyList(), listOf(a, c)), listed.map { items -> items.map { it.entry } })
        mailbox.deleteManyFailed = setOf(1)
        assertEquals(RelayQueueResult.Done(setOf(1)), queue.deleteMany(listOf(second to b, first to a, first to c)))
        assertEquals(listOf(a), mailbox.queueItems(first.slot).map { it.entry })
        assertEquals(emptyList(), mailbox.queueItems(second.slot))
        assertEquals(listOf("LIST_MANY", "DELETE_MANY"), mailbox.queueRequests)
    }

    @Test
    fun `a lost batch delete reply can be replayed after a prefix was applied`() = runBlocking<Unit> {
        val ref = ref()
        val entries = listOf("a", "b", "c").map { added(queue.add(ref, bytes(it))).entry }
        val items = entries.map { ref to it }
        mailbox.deleteManyFailureAfter = 2
        assertEquals(RelayQueueResult.Failed(RelayMailboxError.NETWORK), queue.deleteMany(items))
        assertEquals(listOf(entries.last()), mailbox.queueItems(ref.slot).map { it.entry })
        mailbox.deleteManyFailureAfter = null
        assertEquals(RelayQueueResult.Done(emptySet()), queue.deleteMany(items))
        assertEquals(emptyList(), mailbox.queueItems(ref.slot))
    }

    @Test
    fun `the wire advertises its batch limits and uses the same ticket in every room`() = runBlocking<Unit> {
        val limits = RelayMailboxQueueBatchLimits(slots = 3, items = 5)
        val wire = TestRelayWire(relay, batch = limits)
        lateinit var queueRef: RelayQueueRef
        withTimeout(10_000L) {
            wire.dial { socket ->
                val welcome = assertIs<RelayServerFrame.Welcome>(socket.serverFrame())
                assertEquals(limits, welcome.limits.mailboxQueue?.batch)
                val ticket = assertNotNull(welcome.ticket)
                queueRef = ref(ticket = ticket)
                val state = RelayMailboxRef(ticket, MailboxKind.STATE, "ab".repeat(32))
                val blob = RelayMailboxRef(ticket, MailboxKind.BLOB, "ab".repeat(32))
                val required = RelayMailboxResult.Failed(RelayMailboxError.TICKET_REQUIRED)
                assertEquals(required, mailbox.head(state))
                assertEquals(required, mailbox.head(blob))
                assertEquals(emptyList(), listed(queueRef))

                val rooms = listOf("01", "02").map { it.repeat(RelayCodec.ROOM_ID_BYTES) }
                for (room in rooms) {
                    socket.send(Frame.Text(RelayCodec.join(room)))
                    assertEquals(ticket, assertIs<RelayServerFrame.Joined>(socket.serverFrame()).ticket)
                }
                assertEquals(RelayMailboxResult.NotFound, mailbox.head(state))
                assertEquals(RelayMailboxResult.NotFound, mailbox.head(blob))

                now += 5 * 60 + 1
                assertEquals(required, mailbox.head(state))
                assertEquals(RelayQueueResult.TicketRequired, queue.list(queueRef))
                socket.send(Frame.Text(RelayCodec.leave(rooms.first())))
                assertEquals(RelayMailboxResult.NotFound, mailbox.head(state))
                socket.send(Frame.Text(RelayCodec.leave(rooms.last())))
                assertEquals(required, mailbox.head(state))
                assertEquals(required, mailbox.head(blob))
                assertEquals(emptyList(), listed(queueRef))
                null
            }
            assertEquals(RelayQueueResult.TicketRequired, queue.list(queueRef))
            TestRelayWire(relay, batch = null).dial { socket ->
                val welcome = assertIs<RelayServerFrame.Welcome>(socket.serverFrame())
                // Without batch limits, the protocol's fill in.
                assertEquals(
                    RelayMailboxQueueLimits(batch = RelayMailboxQueueBatchLimits()),
                    welcome.limits.mailboxQueue,
                )
                null
            }
        }
    }

    private suspend fun RelayWire.serverFrame(): RelayServerFrame? =
        RelayCodec.decodeText(assertIs<Frame.Text>(incoming.receive()).readText())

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
            val ref = RelayQueueRef(assertNotNull(opened.ticket), slot(1))
            added(queue.add(ref, bytes("held")))
            assertEquals(listOf(entryOf("held")), listed(ref, queue).map { it.entry })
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

    private suspend fun listed(ref: RelayQueueRef, queue: RelayMailboxQueue = this.queue): List<RelayQueueEntry> =
        assertIs<RelayQueueResult.Done<List<RelayQueueEntry>>>(queue.list(ref)).value

    private fun added(result: RelayQueueResult<RelayQueueAdded>): RelayQueueAdded =
        assertIs<RelayQueueResult.Done<RelayQueueAdded>>(result).value

    private fun bytes(text: String): ByteArray = text.encodeToByteArray()

    private fun entryOf(text: String): String = entryOf(bytes(text))

    private fun entryOf(body: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(body).copyOf(16).toHexString()

    private companion object {
        /** The longest lifetime of the tests' relay: the protocol's 7 days. */
        const val MAX_TTL_SECONDS = 7L * 24L * 60L * 60L
    }
}
