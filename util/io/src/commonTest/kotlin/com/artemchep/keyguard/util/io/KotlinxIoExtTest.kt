package com.artemchep.keyguard.util.io

import kotlinx.io.Buffer
import kotlinx.io.RawSource
import kotlinx.io.buffered
import kotlinx.io.readByteArray
import kotlinx.io.writeString
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

class KotlinxIoExtTest {
    @Test
    fun writeTextWritesUtf8BytesIntoSink() {
        val sink = Buffer()
        val data = "payload Privit"

        sink.writeText(data)

        assertContentEquals(data.encodeToByteArray(), sink.readByteArray())
    }

    @Test
    fun useLinesReturnsNoLinesForEmptySource() {
        val lines = Buffer().useLines { it.toList() }

        assertEquals(emptyList(), lines)
    }

    @Test
    fun useLinesReadsLfTerminatedLines() {
        val lines = Buffer()
            .apply {
                writeString("alpha\nbeta\n")
            }
            .useLines { it.toList() }

        assertEquals(listOf("alpha", "beta"), lines)
    }

    @Test
    fun useLinesReadsFinalLineWithoutTrailingNewline() {
        val lines = Buffer()
            .apply {
                writeString("alpha\nbeta")
            }
            .useLines { it.toList() }

        assertEquals(listOf("alpha", "beta"), lines)
    }

    @Test
    fun useLinesNormalizesCrlfLines() {
        val lines = Buffer()
            .apply {
                writeString("alpha\r\nbeta\r\n")
            }
            .useLines { it.toList() }

        assertEquals(listOf("alpha", "beta"), lines)
    }

    @Test
    fun useLinesClosesSourceAfterBlock() {
        val upstream = object : RawSource {
            private val buffer = Buffer().apply {
                writeString("alpha")
            }
            var closed = false

            override fun readAtMostTo(
                sink: Buffer,
                byteCount: Long,
            ): Long = buffer.readAtMostTo(sink, byteCount)

            override fun close() {
                closed = true
            }
        }

        upstream.buffered().useLines { lines ->
            assertEquals(listOf("alpha"), lines.toList())
        }

        assertTrue(upstream.closed)
    }

    @Test
    fun readByteArrayAndCloseReturnsAllBytes() {
        val bytes = byteArrayOf(1, 2, 3, 4, 5)

        assertContentEquals(bytes, bytes.toSource().readByteArrayAndClose())
    }

    @Test
    fun writeByteArrayWritesBytes() {
        val sink = Buffer()

        sink.writeByteArray(byteArrayOf(10, 20, 30))

        assertContentEquals(byteArrayOf(10, 20, 30), sink.readByteArray())
    }

    @Test
    fun writeTextEncodesMultiByteUtf8() {
        val sink = Buffer()
        val text = "café — ü"

        sink.writeText(text)

        assertContentEquals(text.encodeToByteArray(), sink.readByteArray())
    }
}

class KotlinxIoErasedBufferTest {
    @Test
    fun useLinesPreservesEmptyLines() {
        val lines = Buffer()
            .apply {
                writeString(listOf("alpha", "", "beta").joinToString("\n", postfix = "\n"))
            }
            .useLines { it.toList() }

        assertEquals(listOf("alpha", "", "beta"), lines)
    }

    @Test
    fun stringToSourceRoundTrip() {
        assertContentEquals(
            "hi there".encodeToByteArray(),
            "hi there".toSource().readByteArrayAndClose(),
        )
    }

    @Test
    fun consumeWithErasedBufferReusesAndClearsItsTransferBuffer() {
        val chunks = mutableListOf<ByteArray>()
        var transferBuffer: ByteArray? = null

        byteArrayOf(1, 2, 3, 4, 5).toSource().consumeWithErasedBuffer(
            bufferSize = 2,
        ) { buffer, length ->
            transferBuffer?.let { assertSame(it, buffer) }
            transferBuffer = buffer
            chunks += buffer.copyOf(length)
        }

        assertEquals(3, chunks.size)
        assertContentEquals(byteArrayOf(1, 2), chunks[0])
        assertContentEquals(byteArrayOf(3, 4), chunks[1])
        assertContentEquals(byteArrayOf(5), chunks[2])
        assertContentEquals(ByteArray(2), transferBuffer)
    }

    @Test
    fun consumeWithErasedBufferClearsItsTransferBufferAfterFailure() {
        val failure = IllegalStateException("consume failed")
        var transferBuffer: ByteArray? = null

        val actual = assertFailsWith<IllegalStateException> {
            byteArrayOf(1, 2, 3).toSource().consumeWithErasedBuffer(
                bufferSize = 4,
            ) { buffer, _ ->
                transferBuffer = buffer
                throw failure
            }
        }

        assertSame(failure, actual)
        assertContentEquals(ByteArray(4), transferBuffer)
    }
}
