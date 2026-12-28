package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.session.SessionView
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.keyguard.session.eventually
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobIdOf
import com.artemchep.keyguard.provider.nativeaccount.sync.BLOB_RANGE_BYTES
import com.artemchep.keyguard.provider.nativeaccount.sync.MemoryLink
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeArrivals
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeHanding
import com.artemchep.keyguard.provider.nativeaccount.sync.RunningLink
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.addDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.awaitQuiet
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.settle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What a session gives its writer is of the state as it is when it is given: a Blob ask, the
 * first, the next range or a retry, goes only where the peer may be handed the blob then; an
 * Ends answer is made in the hold in which it is given; and no frame goes because the view
 * made from a newer state looks the same.
 */
class NativeShareGivingTest {
    @Test
    fun `a fetch from Ann's device asks her for no more of a Family file once her grant is revoked`() = realTime {
        val cast = cast()
        settleRecorded(cast.devices)
        val item = cast.a1.addItemWithFiles("Ann's scan", cast.family, "scan.pdf" to Random(5).nextBytes(FETCHED_BYTES))
        val blob = blobOf(item)
        // The host's first device holds the item and not its file: it fetches the file from Ann's.
        handOver(cast.a1, cast.h1)
        assertTrue(blob.hex !in cast.h1.heldBlobs())
        val counter = AtomicLong()
        val link = MemoryLink(counter = counter)
        val wire = Wire()
        // H1 reads nothing from the piece that ends the first range on, until it is let go.
        val reads = HoldingReads(link.a) { it.endsRange(1) }
        val running = started(cast.h1, cast.a1, link, RecordingStream(reads, cast.h1, cast.a1, wire))
        try {
            withTimeout(WAIT_MILLIS) { reads.waiting.first { it } }
            eventually { cast.h1.sessions.isIdle(cast.h1.accountId, cast.a1.device) }
            assertEquals(RANGES_UNDER_WAY, wire.asksOf(blob, cast.a1).size, "The first ranges were asked for.")
            // The revoke is taken, and H1's session, which stays open, is told of it.
            cast.h1.hostRemoveNow(RemovalTarget.Revoke(cast.h1.grantOf(cast.family, cast.ann)))
            eventually { cast.h1.sessions.isIdle(cast.h1.accountId, cast.a1.device) }
            assertTrue(cast.h1.sessions.isOpen(cast.h1.accountId, cast.a1.device))
            val atRevoke = wire.given.size
            // The first range ends: the next range is not asked of Ann's device.
            reads.release()
            awaitQuiet(counter, running)
            val after = wire.given.drop(atRevoke).filter { it.from == cast.h1 }.map { it.message }
            assertEquals(
                emptyList(),
                after.filterIsInstance<SessionMessage.BlobAsk>().filter { it.blob == blob },
                "H1 asked Ann's device for a file of Family after it took her revoke.",
            )
            assertTrue(blob.hex !in cast.h1.heldBlobs())
        } finally {
            reads.release()
            running.jobs.forEach { it.cancelAndJoin() }
        }
    }

    @Test
    fun `an Ends answer made before a statement that leaves the view as it was does not reach the stream`() = realTime {
        val three = threeHostDevices()
        val (h1, h2) = three
        val counter = AtomicLong()
        val link = MemoryLink(counter = counter)
        // H1 opens and gives its Hello; H2's Hello, which needs an Ends answer, waits in the stream.
        val reads = HoldingReads(link.a) { it is SessionMessage.Hello }
        val running = started(h1, h2, link, reads)
        try {
            withTimeout(WAIT_MILLIS) { reads.waiting.first { it } }
            eventually { h1.sessions.isIdle(h1.accountId, h2.device) }
            val views = three.takeVoidWhileHeld(
                // H1 reads the Hello: the session answers it, and waits for the lock.
                trigger = { reads.release() },
            )
            assertEquals(views.first, views.second, "The statement taken changed the view toward H2.")
            awaitQuiet(counter, running)
            assertTrue(
                h1.givenMessages.any { (peer, message) -> peer == h2.device && message is SessionMessage.EndsPart },
            )
            assertEquals(emptyList(), h1.givenStale.toList(), "H1 gave its writer a frame of a state that moved on.")
        } finally {
            reads.release()
            running.jobs.forEach { it.cancelAndJoin() }
        }
    }

    @Test
    fun `a Blob ask made before a statement that leaves the view as it was does not reach the stream`() = realTime {
        val three = threeHostDevices()
        val (h1, h2) = three
        val item = h2.addItemWithFiles("A file", three.files, "file.bin" to Random(6).nextBytes(FETCHED_BYTES))
        val blob = blobOf(item)
        handOver(h2, h1)
        assertTrue(blob.hex !in h1.heldBlobs())
        val counter = AtomicLong()
        val link = MemoryLink(counter = counter)
        val reads = HoldingReads(link.a) { it.endsRange(1) }
        val running = started(h1, h2, link, reads)
        try {
            withTimeout(WAIT_MILLIS) { reads.waiting.first { it } }
            eventually { h1.sessions.isIdle(h1.accountId, h2.device) }
            val asked = h1.givenMessages.count { it.second is SessionMessage.BlobAsk }
            val views = three.takeVoidWhileHeld(
                // The first range ends: the session asks for the third, and waits for the lock.
                trigger = { reads.release() },
            )
            assertEquals(views.first, views.second, "The statement taken changed the view toward H2.")
            awaitQuiet(counter, running)
            val asks = h1.givenMessages.map { it.second }.filterIsInstance<SessionMessage.BlobAsk>()
            assertTrue(asks.size > asked, "H1 asked for no more of the file.")
            assertEquals(emptyList(), h1.givenStale.toList(), "H1 gave its writer a frame of a state that moved on.")
        } finally {
            reads.release()
            running.jobs.forEach { it.cancelAndJoin() }
        }
    }

    // ------------------------------------------------------------------------ support

    /**
     * Three devices of a host, [files] a collection H1 and H2 hold and H3 does not, and a
     * statement H1 finds void: it moves H1's state and leaves its ends as they were.
     */
    private class Three(
        val h1: SyncDevice,
        val h2: SyncDevice,
        val h3: SyncDevice,
        val files: Id,
        /** A `deviceAdd` a guest signed after the host removed it, not knowing it, as a bundle of it alone. */
        val void: Bundle,
        val voidId: Id,
    ) {
        operator fun component1() = h1

        operator fun component2() = h2

        /**
         * Holds H1's lock, has [trigger] run, waits until a session of H1 waits for the lock,
         * and takes [void] there: a statement H1 records as void. H1's sessions are told
         * after. The view of H1 toward H2 before and after it.
         */
        suspend fun takeVoidWhileHeld(trigger: () -> Unit): Pair<SessionView?, SessionView?> = coroutineScope {
            val held = CompletableDeferred<Unit>()
            val go = CompletableDeferred<Unit>()
            val arrivals = NativeArrivals(h1.primitives, limits = h1.intakeLimits)
            val read = arrivals.read(void)
            val taking = async(Dispatchers.Default) {
                h1.sessions.takingRemovals { removals ->
                    h1.manager.mutate("test") { database ->
                        held.complete(Unit)
                        go.await()
                        val handing = NativeHanding(h1.primitives)
                        val before = handing.view(database, h1.accountId, h2.device, h1.now)
                        arrivals.takeIn(database, h1.accountId, h3.device, read, emptySet(), h1.now, removals)
                        before to handing.view(database, h1.accountId, h2.device, h1.now)
                    }.bind()
                }.also { h1.sessions.changed(h1.accountId) }
            }
            withTimeout(WAIT_MILLIS) { held.await() }
            trigger()
            eventually { h1.lockWaiters.get() > 0 }
            go.complete(Unit)
            withTimeout(WAIT_MILLIS) { taking.await() }.also {
                // Recorded as void, it raised the state's number.
                assertTrue(voidId in h1.locked { h1.store().statements().foundVoid }, "H1 did not find it void.")
            }
        }
    }

    private fun threeHostDevices(): Three {
        val h1 = shareableHost("H1")
        val h2 = pairDevice(h1, "H2")
        val h3 = pairDevice(h1, "H3")
        // Made after H3 was added, and kept from it: it names H3's `deviceAdd` in `prev`.
        val files = h1.hostCreate("Files")
        val guest = inviteGuest(h1, "G")
        h1.hostRemove(RemovalTarget.PersonRemove(guest.person))
        settle(listOf(h1, h2))
        // The guest has not heard of its removal: the device it adds is void on H1.
        val late = addDevice(guest)
        val bytes = guest.locked { PublicBytes(checkNotNull(guest.store().statementBytes(late))) }
        guest.driver.close()
        return Three(h1, h2, h3, files, Bundle(statements = listOf(bytes)), late)
    }

    private fun CoroutineScope.started(
        a: SyncDevice,
        b: SyncDevice,
        link: MemoryLink,
        aEnd: com.artemchep.keyguard.feature.p2psync.transport.ByteStream,
    ): RunningLink {
        val running = RunningLink(a, b, link)
        running.jobs += launch { running.ends[a.name] = a.sessions.run(a.accountId, b.device, aEnd) }
        running.jobs += launch { running.ends[b.name] = b.sessions.run(b.accountId, a.device, link.b) }
        return running
    }

    /** The piece that ends the [range]th range of a blob asked for from its start. */
    private fun SessionMessage.endsRange(range: Int): Boolean =
        this is SessionMessage.BlobData && from.toLong() + bytes.size == range * BLOB_RANGE_BYTES

    private fun Wire.asksOf(
        blob: Id,
        to: SyncDevice,
    ): List<SessionMessage.BlobAsk> = given.filter { it.to == to }
        .map { it.message }
        .filterIsInstance<SessionMessage.BlobAsk>()
        .filter { it.blob == blob }

    private fun blobOf(item: BitwardenCipher): Id =
        checkNotNull(nativeBlobIdOf((item.attachments.single() as BitwardenCipher.Attachment.Remote).url))

    private val Id.hex: String get() = toString().uppercase()

    private companion object {
        const val WAIT_MILLIS = 30_000L

        /** Three ranges of a fetch, fetched by the rule. */
        const val FETCHED_BYTES = (2 * BLOB_RANGE_BYTES + BLOB_RANGE_BYTES / 2).toInt()

        /** The ranges of one fetch asked for at once (`BLOB_RANGES_UNDER_WAY`). */
        const val RANGES_UNDER_WAY = 2
    }
}
