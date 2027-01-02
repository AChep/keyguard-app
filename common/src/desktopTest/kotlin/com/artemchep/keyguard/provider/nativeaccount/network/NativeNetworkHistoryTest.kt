package com.artemchep.keyguard.provider.nativeaccount.network

import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeConflictIndex
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.historyEvents
import com.artemchep.keyguard.provider.nativeaccount.testNativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NativeNetworkHistoryTest {
    @Test
    fun `three devices converge through a bridge that keeps going offline`() {
        for (seed in listOf(7, 23, 89)) networkHistory(seed)
    }
}

/**
 * A and C never meet. Each has a conflicting edit and makes more changes as B visits.
 * The seed controls operations and connectivity. Device keys and item ids are always fresh.
 */
internal fun networkHistory(seed: Int) = networkTest {
    val random = Random(seed)
    val timeline = mutableListOf<String>()
    val a = device()
    val b = pair(a)
    val c = pair(b, "C")
    val devices = listOf(a, b, c)
    val conflicts = noteRow("Concurrent", notes = "Before")
    val gone = noteRow("To purge")
    val added = mutableMapOf<String, String>()

    suspend fun visit(
        peer: SyncDevice,
        cut: Int? = null,
    ) {
        val profile = if (random.nextBoolean()) NetworkProfile.mobile else NetworkProfile.poor
        val jitterSeed = random.nextInt()
        timeline += "$peer-B ${profile.name} jitter=$jitterSeed cut=$cut"
        val result = exchange(peer, b, profile, windowMs = 20_000, seed = jitterSeed, cutAfter = cut)
        timeline += "ms=${result.durationMs} bytes=${result.upload}/${result.download} " +
            "headers=${devices.map { it.store().headerCount() }}"
        if (cut != null) b.restart()
        offline(random.nextLong(500, 90_000))
    }

    try {
        a.saved(NativeChange.NewItem(conflicts), NativeChange.NewItem(gone))
        visit(a)
        visit(c)
        visit(a)
        assertComplete(a, b, c)
        a.edit(conflicts.cipherId, "A")
        c.edit(conflicts.cipherId, "C")
        assertIs<NativeHostAnswer.Signed>(a.purge(listOf(a.read(gone.cipherId))))
        repeat(9) { turn ->
            val writer = devices.random(random)
            val note = noteRow("$writer-$turn")
            timeline += "save ${note.name}"
            writer.saved(NativeChange.NewItem(note))
            added[note.cipherId] = checkNotNull(note.name)
            val peer = if (random.nextBoolean()) a else c
            visit(peer, cut = random.nextInt(1, 8))
            if (random.nextBoolean()) peer.restart()
        }
        // Each trip still has a hard deadline, slow rates and jitter. No direct A-C repair.
        repeat(3) {
            visit(a)
            visit(c)
        }
        assertComplete(a, b, c)
        for (device in devices) {
            assertNull(device.cipher(gone.cipherId))
            for ((id, expected) in added) assertEquals(expected, device.cipher(id)?.data_?.name)
            val review = testNativeAccountSave(device.manager).review
            val index = assertIs<NativeConflictIndex.Ready>(review.index(device.accountId).first())
            assertEquals(setOf(conflicts.cipherId), index.items.keys)
            assertEquals(1, index.items.getValue(conflicts.cipherId).count)
            val field = review.conflicts(device.accountId, conflicts.cipherId).single()
            assertEquals(setOf(text("A"), text("C")), field.alternatives.map { it.json }.toSet())
            assertTrue(device.cipher(conflicts.cipherId)?.data_?.notes in setOf("A", "C"))
            val edits = device.historyEvents(conflicts.cipherId).filter { it.fields.changed == setOf("/notes") }
            assertEquals(field.alternatives.map { it.entry }.toSet(), edits.map { it.cursor.id }.toSet())
            assertEquals(setOf(a.device, c.device), edits.map { it.device }.toSet())
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: IllegalStateException) {
        throw AssertionError("seed=$seed\n${timeline.joinToString("\n")}", failure)
    } catch (failure: AssertionError) {
        throw AssertionError("seed=$seed\n${timeline.joinToString("\n")}", failure)
    }
}
