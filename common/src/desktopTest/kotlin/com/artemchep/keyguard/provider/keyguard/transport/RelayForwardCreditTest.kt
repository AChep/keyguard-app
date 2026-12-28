package com.artemchep.keyguard.provider.keyguard.transport

import com.artemchep.keyguard.provider.keyguard.transport.RelayForwardTransport.Companion.BUSY_GAP_MS
import com.artemchep.keyguard.provider.keyguard.transport.RelayForwardTransport.Companion.MAX_WINDOW
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RelayForwardCreditTest {
    /** The credit of a connection to the production relay. */
    private val production = RelayForwardCredit.of(TestRelay.PRODUCTION_LIMITS).total

    @Test
    fun `a lone stream reaches the most a stream may hold, and later streams still get credit`() {
        assertEquals(23, production)
        val pool = RelayForwardCredit(production)
        val room = Any()
        val first = pool.open(room)
        assertEquals(MAX_WINDOW, pool.take(first, MAX_WINDOW, NOW))

        // What is left is kept for streams that open later: one each.
        val later = List(production - MAX_WINDOW) { pool.open(room) }
        later.forEach { holding -> assertEquals(1, pool.take(holding, MAX_WINDOW, NOW)) }
        assertEquals(0, pool.free)

        // One more waits for the next credit a stream reads.
        val last = pool.open(room)
        assertEquals(0, pool.take(last, MAX_WINDOW, NOW))
        pool.release(first, 1, NOW)
        assertEquals(0, pool.free)
        assertEquals(1, pool.take(last, MAX_WINDOW, NOW))
        assertHeld(pool, listOf(first) + later + last)
    }

    @Test
    fun `streams that wait get the credit others read in the order they began to wait`() {
        val pool = RelayForwardCredit(2)
        val room = Any()
        val reader = pool.open(room)
        assertEquals(2, pool.take(reader, 2, NOW))
        val second = pool.open(room)
        val third = pool.open(room)
        assertEquals(0, pool.take(second, 2, NOW))
        assertEquals(0, pool.take(third, 2, NOW))

        pool.release(reader, 1, NOW)
        // The first that waits has it, and the next one still waits.
        assertEquals(0, pool.take(third, 2, NOW))
        assertEquals(1, pool.take(second, 2, NOW))
        pool.release(reader, 1, NOW)
        assertEquals(1, pool.take(third, 2, NOW))
        assertEquals(0, pool.free)
    }

    @Test
    fun `a stream that closes gives back all it held, what it was handed included`() {
        val pool = RelayForwardCredit(3)
        val room = Any()
        val reader = pool.open(room)
        assertEquals(3, pool.take(reader, 3, NOW))
        val waiting = pool.open(room)
        assertEquals(0, pool.take(waiting, 3, NOW))
        pool.release(reader, 1, NOW)

        pool.close(waiting)
        assertEquals(1, pool.free)
        pool.close(reader)
        assertEquals(3, pool.free)
        // A closed stream takes and gives back nothing.
        assertEquals(0, pool.take(reader, 3, NOW))
        pool.release(reader, 1, NOW)
        pool.close(reader)
        assertEquals(3, pool.free)
    }

    @Test
    fun `credit is kept for each peer of a room that has no stream yet`() {
        val pool = RelayForwardCredit(production)
        val busy = Any()
        val quiet = Any()
        pool.present(busy, 1)
        pool.present(quiet, 15)
        val first = pool.open(busy)
        assertEquals(production - 15, pool.take(first, MAX_WINDOW, NOW))

        // Each stream asks for credit as it opens, as a stream of the transport does.
        val others = List(15) {
            pool.open(quiet).also { holding -> assertEquals(1, pool.take(holding, MAX_WINDOW, NOW)) }
        }
        assertEquals(0, pool.free)

        // A room whose peers left keeps nothing back.
        pool.close(first)
        others.forEach(pool::close)
        pool.present(quiet, 0)
        val again = pool.open(busy)
        assertEquals(MAX_WINDOW, pool.take(again, MAX_WINDOW, NOW))
    }

    @Test
    fun `a lone stream leaves a quarter for later streams when the queue is small`() {
        val pool = RelayForwardCredit(12)
        val room = Any()
        val first = pool.open(room)
        assertEquals(9, pool.take(first, MAX_WINDOW, NOW))
        List(3) { pool.open(room) }.forEach { holding -> assertEquals(1, pool.take(holding, 1, NOW)) }
        assertEquals(0, pool.free)
    }

    @Test
    fun `busy streams come to share the spare evenly`() {
        val pool = RelayForwardCredit(production)
        val room = Any()
        val first = pool.open(room)
        assertEquals(MAX_WINDOW, pool.take(first, MAX_WINDOW, NOW))
        val second = pool.open(room)
        assertEquals(1, pool.take(second, MAX_WINDOW, NOW))

        // Both read and ask for a whole window again, in turn: the first keeps no more than
        // its share of what it reads, the second takes the rest.
        var now = NOW
        repeat(MAX_WINDOW) {
            now += 1
            listOf(first, second).forEach { holding ->
                pool.release(holding, 1, now)
                pool.take(holding, MAX_WINDOW - holding.held, now)
            }
        }
        assertEquals(listOf(MAX_WINDOW / 2, MAX_WINDOW / 2), listOf(first.held, second.held))
    }

    @Test
    fun `a stream that has not read for a while does not count against the share of a busy one`() {
        val pool = RelayForwardCredit(production)
        val room = Any()
        val idle = pool.open(room)
        assertEquals(3, pool.take(idle, 3, NOW))

        val busy = pool.open(room)
        // All that is spare: 23, less the idle stream's 3, less 7 for later streams.
        assertEquals(production - 3 - 7, pool.take(busy, MAX_WINDOW, NOW + BUSY_GAP_MS))
    }

    @Test
    fun `the streams never hold more than the connection allows`() {
        val random = Random(7)
        repeat(20) {
            val total = random.nextInt(1, 40)
            val pool = RelayForwardCredit(total)
            val rooms = List(4) { Any() }
            val open = mutableListOf<RelayForwardCredit.Holding>()
            val closed = mutableListOf<RelayForwardCredit.Holding>()
            var now = NOW
            repeat(2_000) {
                now += random.nextLong(0, BUSY_GAP_MS / 4)
                when (random.nextInt(6)) {
                    0 -> open += pool.open(rooms.random(random))

                    1 -> if (open.isNotEmpty()) {
                        val holding = open.removeAt(random.nextInt(open.size))
                        pool.close(holding)
                        closed += holding
                    }

                    2 -> pool.present(rooms.random(random), random.nextInt(4))

                    3, 4 -> if (open.isNotEmpty()) pool.take(open.random(random), random.nextInt(1, 17), now)

                    else -> if (open.isNotEmpty()) {
                        val holding = open.random(random)
                        // A stream reads only what it holds and has taken.
                        val readable = holding.held - holding.handed
                        if (readable > 0) pool.release(holding, random.nextInt(1, readable + 1), now)
                    }
                }
                assertHeld(pool, open + closed)
                assertTrue(pool.free >= 0)
            }
            open.forEach(pool::close)
            assertEquals(total, pool.free)
        }
    }

    /** All the credit is either free or held by an open stream. */
    private fun assertHeld(
        pool: RelayForwardCredit,
        holdings: List<RelayForwardCredit.Holding>,
    ) {
        assertEquals(pool.total, pool.free + holdings.filter { it.open }.sumOf { it.held })
    }

    private companion object {
        const val NOW = 1_000_000L
    }
}
