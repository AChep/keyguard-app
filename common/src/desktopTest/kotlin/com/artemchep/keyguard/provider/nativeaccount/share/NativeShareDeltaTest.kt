package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.give.PeerHas
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeHanding
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.awaitQuiet
import com.artemchep.keyguard.provider.nativeaccount.sync.handOverByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.link
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun SyncDevice.sentBundles() = givenMessages.map { it.second }
    .filterIsInstance<SessionMessage.BundlePart>().map { it.bundle }

class NativeShareDeltaTest {
    private val host = shareableHost()
    private val family = host.hostCreate("Family")
    private val reader = inviteGuest(host, "Reader")
    private val grant = host.hostGrant(family, reader.person, GrantLevel.View)
    private val notes = List(8) { noteRow("Item $it") }

    @AfterTest
    fun close() {
        reader.driver.close()
        host.driver.close()
    }

    private fun prepare() {
        host.saved(*notes.map { NativeChange.NewItem(it, family.toString()) }.toTypedArray())
        handOver(host, reader)
    }

    private fun purge(index: Int) {
        val answer = assertIs<NativeHostAnswer.Signed>(host.purge(listOf(host.read(notes[index].cipherId))))
        assertEquals(1, answer.statements.size)
    }

    private fun sync(connected: (() -> Unit)? = null) = runBlocking {
        val counter = AtomicLong()
        val running = link(host, reader, counter)
        try {
            awaitQuiet(counter, running)
            running.awaitOpenAndSettled()
            if (connected != null) {
                connected()
                awaitQuiet(counter, running)
                running.awaitOpenAndSettled()
            }
        } finally {
            running.jobs.forEach { it.cancelAndJoin() }
        }
        assertEquals(host.store().statements().statements.keys, reader.store().statements().statements.keys)
        reader.checkAgainstRebuild()
    }

    @Test
    fun `only the purges cross and unrelated revisions survive on both devices`() {
        prepare()
        val untouched = notes.last().cipherId
        val original = host.read(untouched)
        val received = reader.read(untouched)
        repeat(3) { purge(it) }
        sync()
        assertEquals(3, host.sentBundles().sumOf { it.statements.size })
        assertTrue(reader.sentBundles().all { it.statements.isEmpty() })
        assertEquals(original, host.read(untouched))
        assertEquals(received, reader.read(untouched))
        repeat(3) { assertNull(reader.cipher(notes[it].cipherId)) }
    }

    @Test
    fun `a missing purge behind the same tip is repaired`() {
        prepare()
        purge(0)
        purge(1)
        val bundle = handOverByHand(host, reader).bundles.single()
        assertEquals(2, bundle.statements.size)
        takeByHand(reader, host, bundle.copy(statements = bundle.statements.takeLast(1)))
        assertNotNull(reader.cipher(notes[0].cipherId))
        assertNull(reader.cipher(notes[1].cipherId))
        sync()
        assertNull(reader.cipher(notes[0].cipherId))
    }

    @Test
    fun `an edit before opening and one on the live connection avoid returning history`() {
        prepare()
        val item = notes.first().cipherId
        fun edit(value: String) {
            host.saved(NativeChange.Parts(item, listOf(NativePartChange.Set("/notes", text(value)))))
        }
        edit("Before")
        sync {
            assertEquals("Before", reader.cipher(item)?.data_?.notes)
            edit("During")
        }
        assertEquals("During", reader.cipher(item)?.data_?.notes)
        assertTrue(reader.sentBundles().all { it.entries.isEmpty() })
    }

    @Test
    fun `a silent shared writer gets repair and a fresh connection catches up`() {
        prepare()
        val late = noteRow("Unseen")
        host.saved(NativeChange.NewItem(late, family.toString()))
        val pending = CompletableDeferred<Unit>()
        val returned = CompletableDeferred<Unit>()
        reader.onPlanned = { _, plan -> if (plan.plan.deferredPeerChains) pending.complete(Unit) }
        reader.onGiven = {
            if (it is SessionMessage.BundlePart && it.bundle.entries.isNotEmpty()) returned.complete(Unit)
        }
        runBlocking {
            val running = link(host, reader, AtomicLong(), tamper = { message ->
                if (message is SessionMessage.BundlePart) emptyList() else listOf(message)
            })
            try {
                withTimeout(5_000) {
                    pending.await()
                    assertFalse(reader.sessions.isSettled(reader.accountId, host.device))
                    returned.await()
                }
            } finally {
                running.jobs.forEach { it.cancelAndJoin() }
            }
        }
        sync()
        assertNotNull(reader.cipher(late.cipherId))
    }

    @Test
    fun `an unused device cut keeps revisions and excludes an edit arriving later via a reader`() {
        val writer = pairDevice(host, "Other host")
        try {
            prepare()
            handOver(host, writer)
            val item = notes.first().cipherId
            val late = writer.saved(NativeChange.Parts(item, listOf(NativePartChange.Set("/name", text("Offline")))))
            handOver(writer, reader)
            assertEquals("Offline", reader.cipher(item)?.data_?.name)
            val before = host.read(item)
            host.hostRemove(RemovalTarget.DeviceCut(writer.device))
            assertEquals(before, host.read(item))
            assertFalse(host.state().isActive(writer.device))
            val id = late.entries.single()
            val header = PublicBytes(assertNotNull(reader.store().headerBytes(id)))
            val offered = handOverByHand(reader, host).bundles
            assertTrue(offered.any { bundle -> bundle.entries.any { it.header == header } })
            offered.forEach { takeByHand(host, reader, it) }
            // No cut-off covers this edit. It cannot enter the host's held chain.
            assertNull(host.store().header(id))
            assertEquals("Item 0", host.cipher(item)?.data_?.name)
            handOver(host, reader)
            assertEquals("Item 0", reader.cipher(item)?.data_?.name)
            host.checkAgainstRebuild()
            reader.checkAgainstRebuild()
        } finally {
            writer.driver.close()
        }
    }

    @Test
    fun `a guest device removal with no local entries preserves the surviving host rows`() {
        val phone = pairDevice(reader, "Guest phone")
        try {
            prepare()
            handOver(reader, host)
            val before = host.read(notes.first().cipherId)
            assertTrue(host.state().isActive(phone.device))
            assertIs<NativeHostAnswer.Signed>(runBlocking { reader.removeDevice(phone.device, lost = true) })
            handOver(reader, host)
            assertFalse(host.state().isActive(phone.device))
            assertEquals(before, host.read(notes.first().cipherId))
            host.checkAgainstRebuild()
        } finally {
            phone.driver.close()
        }
    }

    @Test
    fun `a cached view is scoped to the reader and invalidated by a save or revocation`() {
        val other = inviteGuest(host, "Other")
        try {
            prepare()
            val giving = NativeHanding(host.primitives)
            fun view() = host.locked { assertNotNull(giving.viewAt(it, host.accountId, reader.device, host.now)) }
            val initial = view()
            fun cached(peer: SyncDevice) = host.locked {
                val store = host.store()
                initial.localEnds(store, peer.device, store.syncState())
            }
            assertEquals(initial.view.ends, cached(reader))
            assertNull(cached(other))
            val late = noteRow("Late")
            val extra = host.saved(NativeChange.NewItem(late, family.toString()))
            assertNull(cached(reader))
            val current = view()
            val delta = host.locked {
                giving.plan(
                    it,
                    host.accountId,
                    reader.device,
                    initial.view.ends,
                    emptySet(),
                    PeerHas(),
                    previous = initial,
                )
            }
            assertEquals(extra.entries.toSet(), assertNotNull(delta).plan.rows.toSet())
            host.hostRemove(RemovalTarget.Revoke(grant))
            val plan = host.locked {
                giving.plan(
                    it,
                    host.accountId,
                    reader.device,
                    initial.view.ends,
                    emptySet(),
                    PeerHas(),
                    previous = current,
                )
            }
            assertTrue(assertNotNull(plan).plan.rows.isEmpty())
            handOver(host, reader)
            assertNull(reader.cipher(notes.first().cipherId))
            assertEquals("Item 0", reader.keptRowOf(family, notes.first().cipherId)?.name)
            assertNull(reader.keptRowOf(family, late.cipherId))
        } finally {
            other.driver.close()
        }
    }
}
