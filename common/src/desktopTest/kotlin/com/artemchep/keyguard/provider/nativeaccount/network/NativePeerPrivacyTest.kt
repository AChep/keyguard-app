package com.artemchep.keyguard.provider.nativeaccount.network

import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.provider.nativeaccount.newCipherId
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.share.Wire
import com.artemchep.keyguard.provider.nativeaccount.share.hostCreate
import com.artemchep.keyguard.provider.nativeaccount.share.hostGrant
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.share.shareableHost
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NativePeerPrivacyTest {
    @Test
    fun idleExchange() = checkExchange(pending = false, interrupted = false)

    @Test
    fun successiveSlices() = checkExchange(pending = true, interrupted = false)

    @Test
    fun delayedExchangeAcrossReconnect() = checkExchange(pending = true, interrupted = true)

    private fun checkExchange(
        pending: Boolean,
        interrupted: Boolean,
    ) = comparePrivateChanges(pending) { sender, peer, trace ->
        suspend fun visit(cut: Int?) {
            val wire = Wire(deliveredOnly = true)
            val window = exchange(
                sender,
                peer,
                profile = NetworkProfile.mobile,
                cutAfter = cut,
                uploadStall = Stall(1, 300),
                record = wire,
            )
            assertEquals(cut == null, window.settled)
            assertTrue(wire.unread.isEmpty())
            window.trace.forEach { trace.add("delivery", it) }
            wire.given.forEach { trace.add("message", (it.from === sender) to it.message) }
            trace.add("duration", window.durationMs)
            trace.add("stop", window.stop)
            trace.add("ends", window.ends)
            if (pending && !interrupted) {
                val bundles = wire.toward(listOf(peer)).mapNotNull { it.message as? SessionMessage.BundlePart }
                assertTrue(bundles.count { it.bundle.entries.isNotEmpty() } > 1)
            }
        }
        if (interrupted) {
            visit(4)
            sender.restart()
            peer.restart()
        }
        visit(null)
    }
}

/** Compare the complete values in memory. Test failures must never render messages, slots or IDs. */
internal class PeerTrace {
    private val events = mutableListOf<Pair<String, Any>>()

    fun add(
        field: String,
        value: Any,
    ) {
        events += field to value
    }

    fun difference(other: PeerTrace): String? {
        for (index in 0 until minOf(events.size, other.events.size)) {
            if (events[index] != other.events[index]) return "event $index, ${events[index].first}"
        }
        return if (events.size == other.events.size) null else "event count"
    }
}

internal fun comparePrivateChanges(
    pending: Boolean,
    observe: suspend NetworkTrial.(SyncDevice, SyncDevice, PeerTrace) -> Unit,
) = networkTest {
    for (ownerSends in listOf(true, false)) {
        val host = device(shareableHost())
        val family = host.hostCreate("Family")
        val guest = device(inviteGuest(host, "Editor"))
        host.hostGrant(family, guest.person, GrantLevel.Edit)
        exchange(host, guest)
        assertTrue(exchange(host, guest).settled)
        val sender = if (ownerSends) host else guest
        val peer = if (ownerSends) guest else host
        val notes = List(if (pending) 4 else 0) { noteRow("Shared $it") }
        if (pending) sender.saved(*notes.map { NativeChange.NewItem(it, family.toString()) }.toTypedArray())
        sender.sliceRows = 1
        val checkpoint = NetworkCheckpoint(sender, peer)
        val extra = noteRow("Visible control")
        val folder = BitwardenFolder(
            accountId = "",
            folderId = newCipherId(),
            revisionDate = sender.now,
            service = BitwardenService(),
            name = "Personal",
        )
        suspend fun run(change: NativeChange? = null): PeerTrace {
            checkpoint.restore()
            val time = sender.now
            val before = sender.store().headerCount()
            if (change != null) {
                sender.saved(change)
                assertTrue(sender.store().headerCount() > before)
                sender.now = time
                sender.random = Random(42)
            }
            sender.restart()
            val result = PeerTrace()
            observe(sender, peer, result)
            assertTrue(notes.all { peer.cipher(it.cipherId) != null })
            assertEquals(change is NativeChange.NewItem, peer.cipher(extra.cipherId) != null)
            return result
        }
        val side = if (sender === host) "owner" else "guest"
        val baseline = run()
        assertEquals(null, baseline.difference(run()), "$side repeat, seed 42")
        assertEquals(null, baseline.difference(run(NativeChange.NewFolder(folder))), "$side private, seed 42")
        val shared = run(NativeChange.NewItem(extra, family.toString()))
        assertTrue(baseline.difference(shared) != null, "$side shared control")
    }
}
