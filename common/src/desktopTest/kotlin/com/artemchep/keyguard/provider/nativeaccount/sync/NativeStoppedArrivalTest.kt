package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A removal in the bundle stops intake before its standalone payload is taken. */
class NativeStoppedArrivalTest {
    @Test
    fun `a payload beside a removal that stops the device stays missing`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val row = noteRow("Before", notes = "Kept")
        a.saved(NativeChange.NewItem(row))
        val offered = handOverByHand(a, b).bundles.single()
        val payload = checkNotNull(offered.entries.single { it.payload != null }.payload)
        takeByHand(b, a, offered.copy(entries = offered.entries.map { it.copy(payload = null) }))
        assertNull(b.cipher(row.cipherId))
        val headers = b.locked { b.store().headersOfPayload(payload.toByteArray()) }
        assertTrue(headers.isNotEmpty())

        val removal = assertIs<NativeHostAnswer.Signed>(runBlocking { a.removeDevice(b.device) }).statements.single()
        val removalBytes = PublicBytes(checkNotNull(a.locked { a.store().statementBytes(removal) }))
        takeByHand(b, a, Bundle(statements = listOf(removalBytes), payloads = listOf(payload)))
        assertTrue(b.locked { b.store().isStopped() })
        b.locked { headers.forEach { assertNull(b.store().payloadBytes(it)) } }
        assertNull(b.cipher(row.cipherId))
    }
}
