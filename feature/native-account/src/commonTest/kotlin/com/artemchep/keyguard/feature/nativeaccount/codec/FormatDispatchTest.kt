package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.give.Basis
import com.artemchep.keyguard.feature.nativeaccount.give.BundledIds
import com.artemchep.keyguard.feature.nativeaccount.give.EntryRow
import com.artemchep.keyguard.feature.nativeaccount.give.HandOver
import com.artemchep.keyguard.feature.nativeaccount.give.ObjectBytes
import com.artemchep.keyguard.feature.nativeaccount.give.answers
import com.artemchep.keyguard.feature.nativeaccount.give.forFormats
import com.artemchep.keyguard.feature.nativeaccount.give.toBundles
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** Synthetic layouts only. Real v1 bytes and signatures are exercised by the frozen vectors. */
class FormatDispatchTest {
    private fun signed(version: ULong): PublicBytes {
        val body = encodeCbor(cborMap(1 to CborUInt(version)))
        return PublicBytes(encodeCbor(CborList(listOf(CborBytes(body)))))
    }

    @Test
    fun `a staged reader dispatches once without falling back or changing history`() {
        val visited = mutableListOf<Int>()
        val readers = SignedReaders(
            "fixture",
            {
                visited += 1
                Read.Ok(1)
            },
            mapOf(
                2uL to { _: ByteArray ->
                    visited += 2
                    Read.Malformed("fixture")
                },
            ),
        )
        assertEquals(1, assertIs<Read.Ok<Int>>(readers.read(signed(1uL).toByteArray())).value)
        assertIs<Read.Malformed>(readers.read(signed(2uL).toByteArray()))
        assertIs<Read.Waits>(readers.read(signed(3uL).toByteArray()))
        assertIs<Read.Malformed>(readers.read(ByteArray(OBJECT_LIMIT + 1)))
        assertEquals(listOf(1, 2), visited)
    }

    @Test
    fun `only whole supported rows and their owning formats are charged`() {
        val older = Id.of(ByteArray(32) { 1 })
        val newer = Id.of(ByteArray(32) { 2 })
        val other = Id.of(ByteArray(32) { 3 })
        val bytes = object : ObjectBytes {
            override fun header(id: Id) = signed(if (id == newer) 2uL else 1uL)
            override fun statement(id: Id) = header(id)
            override fun payload(id: Id) = PublicBytes(id.toByteArray())
            override fun nameRecord(person: Id) = payload(person)
            override fun vaultIcon() = payload(other)
        }
        val both = listOf(older, newer)
        val hand = HandOver(
            basis = Basis(emptySet(), emptySet()),
            host = older,
            statements = both,
            entries = listOf(EntryRow(other, false, newer, emptyList())),
            payloads = both,
            asks = emptyList(),
            writers = emptyMap(),
            removals = emptyMap(),
            names = both,
            giveIcon = true,
            answered = both.flatMap { listOf(Ask(AskKind.Statement, it), Ask(AskKind.Payload, it)) }.toSet() +
                Ask(AskKind.Header, other),
        )
        for ((index, expected) in both.withIndex()) {
            val formats = listOf((index + 1).toULong())
            val owners = mutableMapOf<PublicBytes, ULong>()
            val allowed = hand.forFormats(formats, bytes, { if (it == older) 1uL else 2uL }, owners)
            val ids = BundledIds()
            val bundle = allowed.toBundles(bytes, ids).single().inFormats(formats, owners)
            assertEquals(
                setOf(Ask(AskKind.Statement, expected), Ask(AskKind.Payload, expected)),
                ids.answers(hand.answered),
            )
            assertEquals(listOf(expected), ids.statements)
            assertEquals(listOf(expected), ids.payloads)
            assertEquals(emptyList(), ids.entries)
            assertEquals(listOf(bytes.nameRecord(expected)), bundle.names)
            assertEquals(listOf(bytes.vaultIcon()).filter { 1uL in formats }, bundle.icons)
            assertEquals(listOf(bytes.payload(expected)), bundle.payloads)
        }
    }
}
