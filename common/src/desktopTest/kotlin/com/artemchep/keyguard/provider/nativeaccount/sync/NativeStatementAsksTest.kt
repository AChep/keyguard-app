package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementRow
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

/**
 * The session and mailbox share a 24-hour wait per peer and statement id. A page
 * can reuse an expired slot, but it must leave every unexpired wait in place.
 */
class NativeStatementAsksTest {
    private val account = "account"
    private val peer = id(200)
    private val host = id(1)
    private val guest = id(2)

    private fun id(n: Int): Id = Id.of(ByteArray(32) { if (it == 31) n.toByte() else (n shr 8).toByte() })

    private fun row(n: Int): StatementRow = StatementRow(listOf(id(n)), 1uL, PublicBytes(ByteArray(32) { n.toByte() }))

    private val asks = NativeStatementAsks()

    private fun due(
        ids: List<Id>,
        signers: Map<Id, Id>,
        now: Long,
        limit: Int = 256,
    ): List<Id> = asks.due(account, peer, ids, signers, host, now, limit)

    @Test
    fun `every request waits exactly 24 hours from the last send, including later retries`() {
        val ids = listOf(id(10))
        val signers = ids.associateWith { guest }
        val day = 1.days.inWholeMilliseconds
        var now = 23.hours.inWholeMilliseconds
        repeat(8) {
            assertEquals(ids, due(ids, signers, now))
            asks.asked(account, peer, ids, signers, now)
            assertEquals(emptyList(), due(ids, signers, now + day - 1))
            assertEquals(ids, due(ids, signers, now + day))
            now += day + 1.hours.inWholeMilliseconds
        }
    }

    @Test
    fun `a change to either signer's row leaves the same daily wait in force`() {
        val ids = listOf(id(10), id(11))
        val signers = mapOf(ids.first() to host, ids.last() to guest)
        val day = 1.days.inWholeMilliseconds
        val mine = mapOf(host to row(9), guest to row(9))
        asks.shown(account, peer, mapOf(host to row(1), guest to row(1)), mine)
        asks.asked(account, peer, ids, signers, 0L)
        asks.asked(account, peer, ids, signers, day)
        asks.shown(account, peer, mapOf(host to row(2), guest to row(1)), mine)
        assertEquals(emptyList(), due(ids, signers, 2 * day - 1))
        assertEquals(ids, due(ids, signers, 2 * day))
    }

    @Test
    fun `ids go a page at a time from after the last asked, and a full peer asks no new id while its waits last`() {
        val ids = (1..300).map { id(1_000 + it) }
        val signers = ids.associateWith { guest }
        val first = due(ids, signers, 0L)
        assertEquals(ids.take(256), first)
        asks.asked(account, peer, first, signers, 0L)
        assertEquals(ids.drop(256), due(ids, signers, 0L))
        // Its waits are full: a new id waits, and no wait under way is let go of, also of one that came.
        val many = (1..NATIVE_ASK_WAITS).map { id(10_000 + it) }
        val full = NativeStatementAsks()
        full.asked(account, peer, many, many.associateWith { guest }, 0L)
        val fresh = id(99_999)
        val all = many + fresh
        assertEquals(emptyList(), full.due(account, peer, all, all.associateWith { guest }, host, 0L, 256))
        val left = many.drop(1) + fresh
        assertEquals(emptyList(), full.due(account, peer, left, left.associateWith { guest }, host, 0L, 256))
        // A day later every wait is over: the new id comes first, from after the last asked.
        val day = 1.days.inWholeMilliseconds
        assertEquals(fresh, full.due(account, peer, left, left.associateWith { guest }, host, day, 256).first())
    }

    /**
     * More ids lack than a peer's waits hold, none ever comes: each is asked within a week and a
     * half, a page an hour, and no id twice within a day.
     */
    @Test
    fun `past a full peer's waits every id is asked, a page at a time`() {
        val ids = (1..NATIVE_ASK_WAITS + EXTRA).map { id(30_000 + it) }
        val signers = ids.associateWith { guest }
        val hour = 1.hours.inWholeMilliseconds
        val asked = HashMap<Id, Long>()
        var now = 0L
        while (now < WEEK_AND_HALF_HOURS * hour) {
            val page = due(ids, signers, now)
            page.forEach { id ->
                val last = asked[id]
                assertTrue(last == null || now - last >= 1.days.inWholeMilliseconds, "Asked twice within a day.")
                asked[id] = now
            }
            asks.asked(account, peer, page, signers, now)
            now += hour
        }
        assertEquals(emptyList(), ids.filter { it !in asked }.take(3), "Never asked.")
    }

    /**
     * An id asked of each of more peers than E1 kept (64): looking at what is due of every one of
     * them, again and again, lets no wait go; nor does a signer whose row turns equal, then
     * differs again within the hour. A peer that is no longer active goes, with its waits.
     */
    @Test
    fun `waits last their time for every active peer, whatever the list, and go with a peer no longer active`() {
        val x = id(10)
        val signers = mapOf(x to guest)
        val peers = (1..PEERS).map { id(5_000 + it) }
        peers.forEach { p -> asks.asked(account, p, listOf(x), signers, 0L) }
        repeat(2) {
            peers.forEach { p -> assertEquals(emptyList(), asks.due(account, p, listOf(x), signers, host, 1L, 1)) }
        }
        // X under the guest and Z under the host: the guest's row turns equal, then differs again.
        val z = id(11)
        val both = mapOf(x to guest, z to host)
        val hour = 1.hours.inWholeMilliseconds
        assertEquals(listOf(z, x), due(listOf(z, x), both, 0L))
        asks.asked(account, peer, listOf(z, x), both, 0L)
        assertEquals(emptyList(), due(listOf(z), both, hour / 2))
        assertEquals(emptyList(), due(listOf(z, x), both, hour))
        // The peers but the first are no longer active: their waits go, the first one's stay.
        asks.keepActive(account, setOf(peers.first(), peer))
        assertEquals(emptyList(), asks.due(account, peers.first(), listOf(x), signers, host, 1L, 1))
        assertEquals(listOf(x), asks.due(account, peers.last(), listOf(x), signers, host, 1L, 1))
    }

    @Test
    fun `ids refused for good and of statements not read are kept, the oldest going`() {
        asks.refused(account, (1..NATIVE_ASK_NOT_ASKED + 1).map { id(20_000 + it) })
        asks.unreadable(account, listOf(id(5)))
        val kept = asks.notAsked(account)
        assertFalse(id(20_001) in kept)
        assertTrue(id(20_002) in kept && id(5) in kept)
        assertEquals(NATIVE_ASK_NOT_ASKED + 1, kept.size)
    }

    private companion object {
        /** The ids past a full peer's waits. */
        const val EXTRA = 904

        /** How long the clock runs past a full peer's waits: a week and a half, in hours. */
        const val WEEK_AND_HALF_HOURS = 252L

        /** More peers than E1 kept of an account. */
        const val PEERS = 65
    }
}
