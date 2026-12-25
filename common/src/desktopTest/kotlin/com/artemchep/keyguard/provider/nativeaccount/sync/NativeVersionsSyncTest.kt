package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.nativeaccount.account.AccountFormats
import com.artemchep.keyguard.feature.nativeaccount.codec.Entries
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pair.SessionProfiles
import com.artemchep.keyguard.feature.nativeaccount.pass.PayloadState
import com.artemchep.keyguard.feature.nativeaccount.session.CloseWhy
import com.artemchep.keyguard.provider.nativeaccount.TEST_NOW
import com.artemchep.keyguard.provider.nativeaccount.link.wentWell
import com.artemchep.keyguard.provider.nativeaccount.nativeAccountToken
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.requireNativeReader
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import kotlinx.coroutines.runBlocking
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Sessions and the mailbox between builds: two builds with one transport version in common sync;
 * with none, the session ends, and that is no fault of the peer; a mailbox item of another
 * format stays where it is.
 */
class NativeVersionsSyncTest {
    // Synthetic version prefixes only. These exercise policy after validation, never a new wire codec.
    private fun prefix(version: Byte) = byteArrayOf(0x81.toByte(), 0x43, 0xa1.toByte(), 1, version)

    @Test
    fun `the local reader level commits with retained bytes and preserves the latest token`() {
        val device = firstDevice("A")
        val staged = AccountFormats(setOf(1uL, 2uL), setOf(1uL))
        device.locked { db ->
            val id = device.accountId
            val original = checkNotNull(db.nativeAccountToken(id))
            db.transaction {
                db.requireNativeReader(id, prefix(2), staged)
                assertNull(db.nativeAccountToken(id))
                rollback()
            }
            assertTrue(db.nativeAccountToken(id) == original)
            val newer = original.copy(relayStorage = !original.relayStorage)
            db.transaction {
                db.accountQueries.insert(accountId = id, data = newer)
                db.requireNativeReader(id, prefix(2), staged)
                db.requireNativeReader(id, prefix(1), staged)
            }
            assertNull(db.nativeAccountToken(id))
            val stored = db.accountQueries.getByAccountId(id).executeAsOne().data_ as NativeAccountToken
            assertTrue(stored == newer.copy(format = 2uL))
        }
    }

    @Test
    fun `mixed boxes are reclassified at the earliest eligible minimum`() {
        val staged = AccountFormats(setOf(1uL, 2uL, 3uL), setOf(1uL))
        val boxes = listOf(3, 1, 2).map { PublicBytes(prefix(it.toByte())) }
        val mixed = NativeReadBundle(emptyMap(), emptyList(), emptyList(), emptyList(), 0, boxes = boxes)
        val first = mixed.admit(1uL, staged)
        assertEquals(2uL, first.wait.minimum)
        assertEquals(listOf(boxes[1]), first.bundle.boxes)
        val next = mixed.admit(2uL, staged)
        assertEquals(3uL, next.wait.minimum)
        assertEquals(boxes.drop(1), next.bundle.boxes)
        assertEquals(boxes, mixed.admit(3uL, staged).bundle.boxes)
    }

    @Test
    fun `a committed minimum wakes just the eligible slots and statement asks`() {
        val first = Id.of(ByteArray(32) { 1 })
        val second = Id.of(ByteArray(32) { 2 })
        val waits = NativeMailboxWaits()
        waits.remember("a", "one", first, 2uL)
        waits.remember("b", "one", second, 3uL)
        waits.remember("unknown", "one", first, null)
        waits.remember("elsewhere", "two", first, 2uL)
        assertEquals(setOf(first), waits.release("one", 2uL))
        assertTrue("a" !in waits && "b" in waits && "unknown" in waits && "elsewhere" in waits)
        assertTrue(waits.release("one", 3uL, room = 0).isEmpty())
        assertTrue("b" in waits)
        assertEquals(setOf(second), waits.release("one", 3uL))
        waits.remember("late", "one", first, 2uL)
        assertTrue(waits.release("one", 3uL, scheduled = setOf(first), room = 0).isEmpty())
        assertTrue("late" !in waits)
        val asks = NativeStatementAsks()
        val pending = NativeFormatWait(2uL, mapOf(first to 2uL, second to 3uL))
        asks.defer("one", pending)
        asks.advance("one", 2uL)
        asks.defer("one", pending)
        assertEquals(setOf(second), asks.notAsked("one"))
        asks.unreadable("one", setOf(first))
        asks.advance("one", 3uL)
        assertEquals(setOf(first), asks.notAsked("one"))
    }

    @Test
    fun `a peer observation survives reopen and only a proven successor raises the floor`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val profiles = SessionProfiles(listOf(126, 2), history = listOf(2, 126))
        a.locked { db ->
            db.transaction {
                val peers = NativePeers(db, a.accountId)
                assertEquals(listOf(1uL), peers.capabilities(a.device, b.device).formats)
                peers.recordHello(a.device, b.device, listOf(1uL, 2uL), listOf(2, 126), TEST_NOW)
                assertNull(peers.capabilities(a.device, b.device).floor)
                peers.proved(a.device, b.device, 126, profiles)
                peers.recordHello(a.device, b.device, listOf(1uL), null, TEST_NOW)
            }
        }
        a.restart()
        a.locked { db ->
            val peers = NativePeers(db, a.accountId)
            val observed = peers.capabilities(a.device, b.device)
            assertEquals(126, observed.floor)
            assertNull(observed.profiles)
            assertNull(peers.capabilities(b.device, b.device).floor)
            assertFalse(profiles.accepts(2, observed.floor))
        }
    }

    @Test
    fun `two builds with one transport version in common sync, and with none the session ends blaming nobody`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val one = noteRow("Over the version both speak")
        a.saved(NativeChange.NewItem(one))
        // A later build of B also speaks a later transport version.
        b.transports = listOf(1uL, 2uL)
        b.restart()
        val run = sessionOf(a, b)
        assertEquals(emptyMap(), run.ends)
        assertEquals(setOf(a.name, b.name), run.settled)
        assertNotNull(b.cipher(one.cipherId))

        // A build of B that speaks none of A's.
        b.transports = listOf(2uL)
        b.restart()
        val two = noteRow("Not over a session")
        a.saved(NativeChange.NewItem(two))
        val stateA = a.stateNumber()
        val ends = sessionOf(a, b).ends
        assertEquals(NativeSessionEnd.Closed(CloseWhy.NoTransport), ends[a.name])
        assertEquals(NativeSessionEnd.Closed(CloseWhy.NoTransport), ends[b.name])
        assertNull(b.cipher(two.cipherId))
        assertEquals(stateA, a.stateNumber())
        // Nobody is counted, nor marked as spent; the next try waits as for a peer not there.
        assertFalse(a.sessions.isSpent(a.accountId, b.device))
        assertFalse(b.sessions.isSpent(b.accountId, a.device))
        assertFalse(NativeSessionEnd.Closed(CloseWhy.NoTransport).wentWell)
    }

    @Test
    fun `a peer that lists no format this build writes is handed nothing`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val item = noteRow("Of format 1")
        a.saved(NativeChange.NewItem(item))
        // A later build of B that reads format 2 alone.
        b.formats = listOf(2uL)
        b.restart()
        sessionOf(a, b)
        assertNull(b.cipher(item.cipherId))
        // One that reads format 1 too is handed it.
        b.formats = listOf(1uL, 2uL)
        b.restart()
        assertEquals(emptyMap(), sessionOf(a, b).ends)
        assertNotNull(b.cipher(item.cipherId))
    }

    @Test
    fun `a payload that waits under a header the device holds is not held, however it reaches the store`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val row = noteRow("Before", notes = "Before")
        a.saved(NativeChange.NewItem(row))
        settle(listOf(a, b))
        val collection = Id.parseHex(checkNotNull(a.cipher(row.cipherId)).data_.collectionIds.single())
        val (header, payload) = a.entryWithWaitingPayload(collection, row.cipherId)
        val entry = Entries(a.primitives).idOf(header.toByteArray())
        // With its header.
        a.locked { database ->
            database.transaction {
                val store = a.store()
                assertNotNull(store.storeEntry(header.toByteArray(), payload.toByteArray(), a.now))
                assertTrue(store.payloadWaited(entry))
            }
        }
        assertEquals(PayloadState.Absent, a.locked { a.store().payload(entry) })
        // Alone, for a header held before.
        b.locked { database ->
            database.transaction {
                val store = b.store()
                assertNotNull(store.storeEntry(header.toByteArray(), null, b.now))
                store.storePayload(entry, payload.toByteArray(), b.now)
                assertTrue(store.payloadWaited(entry))
            }
        }
        assertEquals(PayloadState.Absent, b.locked { b.store().payload(entry) })
    }

    @Test
    fun `a mailbox item of another format stays in its slot, is not counted, and is not fetched again`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val mail = TestMail()
        // Format 2 starts an item with its version, as every format does.
        mail.put(a, b, listOf(byteArrayOf(2) + Random(7).nextBytes(OTHER_ITEM_BYTES)))
        val fetch = NativeMailboxFetch(b.manager, b.primitives, b.sessions, b.clock)
        val round = { runBlocking { fetch.round(b.accountId, mail.mailbox, mail.ticket, mail.limits) } }

        assertEquals(NativeFetchRound(left = 1), round())
        assertEquals(1, mail.slot(a, b).size)
        assertEquals(1, mail.requests("GET"))
        // Put off: the next rounds list it, and do not fetch it.
        assertEquals(NativeFetchRound(), round())
        assertEquals(NativeFetchRound(), round())
        assertEquals(1, mail.requests("GET"))
        assertEquals(0, mail.requests("DELETE"))
        assertEquals(1, mail.slot(a, b).size)
        b.checkAgainstRebuild()
    }

    private companion object {
        const val OTHER_ITEM_BYTES = 300
    }
}
