package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Name records and recovery boxes between devices: handed in a session, kept as the module
 * says, and shown in the rows. Nothing records what a peer was handed: each session hands them
 * once.
 */
class NativeNamesTest {
    private fun SyncDevice.profileName(): String? = locked { database ->
        database.profileQueries.getByAccountId(accountId).executeAsOneOrNull()?.data_?.name
    }

    private fun SyncDevice.box(): ByteArray? = locked { store().let { it.recoveryBoxBytes(it.person) } }

    @Test
    fun `a device added through the pairing has the account's name and the person's box after its first session`() {
        val a = firstDevice("A")
        val name = assertNotNull(a.profileName())
        assertTrue(name.isNotEmpty())
        val b = pairDevice(a, "B")
        assertEquals("", b.profileName().orEmpty())
        assertNull(b.box())

        settle(listOf(a, b))
        assertEquals(name, b.profileName())
        assertContentEquals(assertNotNull(a.box()), assertNotNull(b.box()))
        assertSynced(a, b)

        // Each hand-over has them: a session sends each once, and taking one again changes nothing.
        val again = handOverByHand(a, b).bundles
        assertEquals(1, again.sumOf { it.names.size })
        assertEquals(1, again.sumOf { it.boxes.size })
        val synced = b.synced()
        again.forEach { bundle ->
            val taken = takeByHand(b, a, bundle)
            assertEquals(0, taken.refused)
            assertTrue(!taken.changed)
        }
        assertEquals(synced, b.synced())
        val record = a.locked { a.store().let { checkNotNull(it.nameRecordBytes(it.person)) } }
        val box = checkNotNull(a.box())
        println("A session hands each person's name record (${record.size} B) and recovery box (${box.size} B).")
    }

    @Test
    fun `a session cut after it queued the name and the box, before it wrote them, does not keep them from the next`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        runBlocking {
            val counter = AtomicLong()
            val link = MemoryLink(counter = counter)
            val cutting = CuttingStream(link.a, link::cut) { message ->
                message is SessionMessage.BundlePart &&
                    (message.bundle.names.isNotEmpty() || message.bundle.boxes.isNotEmpty())
            }
            val jobs = listOf(
                launch { a.sessions.run(a.accountId, b.device, cutting) },
                launch { b.sessions.run(b.accountId, a.device, link.b) },
            )
            awaitQuiet(counter)
            assertTrue(cutting.wasCut)
            jobs.forEach { it.cancelAndJoin() }
        }
        assertNull(b.box())
        a.restart()
        b.restart()

        // The next session brings them.
        settle(listOf(a, b))
        assertContentEquals(assertNotNull(a.box()), assertNotNull(b.box()))
        assertEquals(a.profileName(), b.profileName())
        assertSynced(a, b)
    }

    @Test
    fun `a recovery box that arrives alone is something new, and the account's sessions are told`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        assertNull(b.box())
        val box = PublicBytes(assertNotNull(a.box()))
        val taken = takeByHand(b, a, Bundle(boxes = listOf(box)))
        assertContentEquals(box.toByteArray(), assertNotNull(b.box()))
        assertTrue(taken.changed, "A kept recovery box woke nobody.")
    }
}
