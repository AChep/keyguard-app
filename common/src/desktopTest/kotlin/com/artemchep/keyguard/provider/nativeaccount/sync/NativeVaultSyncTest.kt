package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.share.eachVaultRole
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals

class NativeVaultSyncTest {
    @Test
    fun `one edit before opening and one on the open session send no old chain back`() = eachVaultRole {
        val notes = List(NATIVE_SLICE_ROWS + 1) { noteRow("Note $it") }
        primary.saved(*notes.map { NativeChange.NewItem(it, collection.toString()) }.toTypedArray())
        settle(listOf(primary, peer))
        peer.givenMessages.clear()
        val item = notes.first().cipherId
        fun edit(value: String) {
            primary.saved(NativeChange.Parts(item, listOf(NativePartChange.Set("/notes", text(value)))))
        }
        edit("Before")
        runBlocking {
            val counter = AtomicLong()
            val ab = link(primary, peer, counter)
            try {
                for (value in listOf("Before", "During")) {
                    if (value == "During") edit(value)
                    awaitQuiet(counter, ab)
                    ab.awaitOpenAndSettled()
                    assertEquals(value, peer.cipher(item)?.data_?.notes)
                    assertEquals(0, peer.returnedRows(), role.name)
                    assertSynced(primary, peer)
                }
            } finally {
                ab.jobs.forEach { it.cancelAndJoin() }
            }
        }
    }
}

internal fun SyncDevice.returnedRows() = givenMessages.map { it.second }
    .filterIsInstance<SessionMessage.BundlePart>().sumOf { it.bundle.entries.size }
