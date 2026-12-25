package com.artemchep.keyguard.provider.nativeaccount.network

import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.session.CloseWhy
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.share.Wire
import com.artemchep.keyguard.provider.nativeaccount.share.assertHoldsWhatKeyStateSays
import com.artemchep.keyguard.provider.nativeaccount.share.assertNothingOf
import com.artemchep.keyguard.provider.nativeaccount.share.copyCount
import com.artemchep.keyguard.provider.nativeaccount.share.factsOf
import com.artemchep.keyguard.provider.nativeaccount.share.handOver
import com.artemchep.keyguard.provider.nativeaccount.share.hostCreate
import com.artemchep.keyguard.provider.nativeaccount.share.hostGrant
import com.artemchep.keyguard.provider.nativeaccount.share.hostRekey
import com.artemchep.keyguard.provider.nativeaccount.share.hostRemove
import com.artemchep.keyguard.provider.nativeaccount.share.hostRemoveNow
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.keptRowOf
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.share.readRows
import com.artemchep.keyguard.provider.nativeaccount.share.shareableHost
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessionEnd
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NativeSharedNetworkTest {
    @Test
    fun `a revoke during catch-up stops new rows and still delivers the removal`() = networkTest {
        val host = device(shareableHost())
        val family = host.hostCreate("Family")
        val work = host.hostCreate("Work")
        val reader = device(inviteGuest(host, "Reader"))
        val grant = host.hostGrant(family, reader.person, GrantLevel.View)
        host.hostGrant(work, reader.person, GrantLevel.View)
        handOver(host, reader)
        val notes = List(320) { noteRow("Entry $it", notes = "Small") }
        host.saved(*notes.map { NativeChange.NewItem(it, family.toString()) }.toTypedArray())
        val hidden = noteRow("After revoke")
        val allowed = noteRow("Still allowed")
        var revoked = false
        val w = coroutineScope {
            reader.onArrival = {
                if (!revoked && reader.cipher(notes.first().cipherId) != null) {
                    assertNull(reader.cipher(notes.last().cipherId))
                    revoked = true
                    // The removal waits for the cancelled writer on this same scheduler.
                    launch { host.hostRemoveNow(RemovalTarget.Revoke(grant)) }
                }
            }
            exchange(host, reader, NetworkProfile.mobile.copy(bufferFrames = 1))
        }
        assertTrue(revoked, w.toString())
        reader.onArrival = {}
        host.hostRekey()
        host.saved(NativeChange.NewItem(hidden, family.toString()), NativeChange.NewItem(allowed, work.toString()))
        reader.restart()
        val wire = Wire()
        val retry = exchange(host, reader, NetworkProfile.poor, record = wire)
        wire.assertNothingOf(host.factsOf(family), listOf(reader))
        assertNull(reader.cipher(hidden.cipherId))
        assertTrue(reader.readRows(family).isEmpty(), retry.toString())
        assertNotNull(reader.cipher(allowed.cipherId))
        reader.assertHoldsWhatKeyStateSays()
        reader.checkAgainstRebuild()
    }

    @Test
    fun `offline revocation and rekey survive every cut before the next shared edit`() = networkTest {
        val host = device(shareableHost())
        val family = host.hostCreate("Family")
        val work = host.hostCreate("Work")
        val editor = device(inviteGuest(host, "Editor"))
        val reader = device(inviteGuest(host, "Reader"))
        val grant = host.hostGrant(family, editor.person, GrantLevel.Edit)
        host.hostGrant(family, reader.person, GrantLevel.View)
        host.hostGrant(work, editor.person, GrantLevel.View)
        val old = noteRow("Before")
        host.saved(NativeChange.NewItem(old, family.toString()))
        handOver(host, editor)
        handOver(host, reader)
        editor.edit(old.cipherId, "Unseen by host")
        val removal = host.hostRemove(RemovalTarget.Revoke(grant))
        host.hostRekey()
        val after = noteRow("After", notes = "x".repeat(50_000))
        val other = noteRow("Still visible")
        host.saved(NativeChange.NewItem(after, family.toString()), NativeChange.NewItem(other, work.toString()))
        val checkpoint = NetworkCheckpoint(host, reader)
        val baseline = exchange(host, reader, NetworkProfile.mobile)
        assertNotNull(reader.cipher(after.cipherId))
        for (cut in 0..baseline.trace.size) {
            checkpoint.restore()
            val result = exchange(host, reader, NetworkProfile.mobile, cutAfter = cut)
            assertEquals(cut, result.trace.size, result.toString())
            reader.restart()
            reader.checkAgainstRebuild()
            if (reader.cipher(after.cipherId) != null) assertNotNull(reader.store().statementBytes(removal))
            repeat(2) { exchange(host, reader, NetworkProfile.poor) }
            assertNotNull(reader.store().statementBytes(removal))
            assertNotNull(reader.cipher(after.cipherId))
            assertNull(reader.cipher(other.cipherId))
            reader.assertHoldsWhatKeyStateSays()
        }
        val wire = Wire()
        for (cut in listOf(2, 4, null, null)) {
            exchange(host, editor, NetworkProfile.poor, cutAfter = cut, record = wire)
            editor.restart()
            editor.checkAgainstRebuild()
        }
        wire.assertNothingOf(host.factsOf(family), listOf(editor))
        assertNotNull(editor.store().statementBytes(removal))
        assertEquals(1, editor.copyCount())
        assertEquals("Before", editor.keptRowOf(family, old.cipherId)?.name)
        assertTrue(editor.readRows(family).isEmpty())
        assertNull(editor.cipher(after.cipherId))
        assertNotNull(editor.cipher(other.cipherId))
        assertIs<NativeSaveAnswer.Refused>(editor.save(NativeChange.NewItem(noteRow("Later"), family.toString())))
        editor.assertHoldsWhatKeyStateSays()
    }

    @Test
    fun `a device removed during an outage gets no new rows on reconnect`() = networkTest {
        val host = device(shareableHost())
        val collection = host.hostCreate("Work")
        val reader = device(inviteGuest(host, "Reader"))
        host.hostGrant(collection, reader.person, GrantLevel.View)
        handOver(host, reader)
        host.saved(NativeChange.NewItem(noteRow("Interrupted", notes = "x".repeat(60_000)), collection.toString()))
        exchange(host, reader, NetworkProfile.poor, windowMs = 4_000)
        host.hostRemove(RemovalTarget.DeviceCut(reader.device))
        val after = noteRow("After removal")
        host.saved(NativeChange.NewItem(after, collection.toString()))
        val wire = Wire()
        repeat(3) {
            host.restart()
            reader.restart()
            val result = exchange(host, reader, NetworkProfile.mobile, record = wire)
            assertTrue(NativeSessionEnd.Closed(CloseWhy.Removed) in result.ends, result.toString())
        }
        wire.assertNothingOf(host.factsOf(collection), listOf(reader))
        assertNull(reader.cipher(after.cipherId))
        reader.checkAgainstRebuild()
    }
}
