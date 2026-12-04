package com.artemchep.keyguard.crypto

import com.artemchep.keyguard.nativecrypto.SealedPieces
import com.artemchep.keyguard.nativecrypto.SealedPieces.Companion.PIECE_SIZE
import com.artemchep.keyguard.nativecrypto.SealedPieces.Companion.STORED_PIECE_SIZE
import kotlinx.io.Buffer
import kotlinx.io.IOException
import kotlinx.io.RawSink
import kotlinx.io.buffered
import kotlinx.io.readByteArray
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SealingSinkTest {
    @Test
    fun `files of every size round trip in odd chunks`() {
        ROUND_TRIP_SIZES.forEach { size ->
            CHUNK_SIZES.forEach { chunk ->
                val file = Random.nextBytes(size)

                val sealed = seal(file, chunk)

                assertEquals(SealedPieces.storedSize(size.toLong()), sealed.size.toLong(), "size $size")
                assertContentEquals(file, open(sealed), "size $size, chunks of $chunk")
            }
        }
    }

    @Test
    fun `sealing returns the plain size`() {
        val file = Random.nextBytes(3 * PIECE_SIZE + 17)
        val output = Buffer()

        val plainSize = sealTo(output, KEY, AD) { plaintext -> plaintext.write(file) }

        assertEquals(file.size.toLong(), plainSize)
        assertEquals(SealedPieces.storedSize(plainSize), output.size)
        assertContentEquals(file, open(output.readByteArray()))
    }

    @Test
    fun `a failed seal leaves no last piece and drops the buffered plaintext`() {
        val file = Random.nextBytes(2 * PIECE_SIZE + 5)
        val output = Buffer()

        assertFailsWith<IllegalStateException> {
            sealTo(output, KEY, AD) { plaintext ->
                plaintext.write(file)
                error("The source broke")
            }
        }

        // Only full pieces that more of the file followed, none the last.
        val sealed = output.readByteArray()
        assertEquals(0, sealed.size % STORED_PIECE_SIZE)
        assertTrue(sealed.size < 2 * STORED_PIECE_SIZE)
        assertFailsWith<SealedPieceException> { open(sealed) }
    }

    @Test
    fun `a full piece waits for more of the file`() {
        val output = Buffer()
        val sink = SealingSink(output, KEY, AD)

        sink.write(Buffer().apply { write(ByteArray(PIECE_SIZE)) }, PIECE_SIZE.toLong())
        assertEquals(0L, output.size)

        sink.write(Buffer().apply { writeByte(1) }, 1L)
        assertEquals(STORED_PIECE_SIZE.toLong(), output.size)
        val first = output.readByteArray()
        assertNotNull(PIECES.open(KEY, 0, last = false, AD, first))
        assertNull(PIECES.open(KEY, 0, last = true, AD, first))
        sink.close()
    }

    @Test
    fun `closing without finishing leaves no last piece`() {
        val file = Random.nextBytes(2 * PIECE_SIZE + 5)
        val output = Buffer()
        val sink = SealingSink(output, KEY, AD)
        val plaintext = sink.buffered()

        plaintext.write(file)
        plaintext.flush()
        sink.close()
        plaintext.close()

        // The full pieces that more of the file followed, and nothing else.
        val sealed = output.readByteArray()
        assertEquals(2 * STORED_PIECE_SIZE, sealed.size)
        assertFailsWith<SealedPieceException> { open(sealed) }
        assertFailsWith<IllegalStateException> { sink.finish() }
    }

    @Test
    fun `an empty file is one empty piece`() {
        val sealed = seal(ByteArray(0), chunk = 1)

        assertEquals(SealedPieces.TAG_SIZE, sealed.size)
        assertContentEquals(ByteArray(0), PIECES.open(KEY, 0, last = true, AD, sealed))
    }

    @Test
    fun `nothing is sealed after the file is finished`() {
        val output = Buffer()
        val sink = SealingSink(output, KEY, AD)
        sink.finish()
        val sealed = output.size

        sink.write(Buffer().apply { writeByte(1) }, 1L)
        sink.flush()

        assertEquals(sealed, output.size)
        assertFailsWith<IllegalStateException> { sink.finish() }
    }

    @Test
    fun `a failed sink does not finish`() {
        val sink = SealingSink(FailingSink().buffered(), KEY, AD)

        assertFailsWith<IOException> {
            sink.write(Buffer().apply { write(ByteArray(PIECE_SIZE + 1)) }, PIECE_SIZE + 1L)
            sink.flush()
        }
        assertFailsWith<IllegalStateException> { sink.finish() }
    }

    @Test
    fun `the caller's key is copied`() {
        val key = KEY.copyOf()
        val output = Buffer()
        val sink = SealingSink(output, key, AD)
        key.fill(0)

        sink.write(Buffer().apply { write(PLAINTEXT) }, PLAINTEXT.size.toLong())
        sink.finish()

        assertContentEquals(PLAINTEXT, PIECES.open(KEY, 0, last = true, AD, output.readByteArray()))
    }
}

private val PIECES = SealedPieces()

/** Fails every write, as a full disk would. */
private class FailingSink : RawSink {
    override fun write(
        source: Buffer,
        byteCount: Long,
    ): Unit = throw IOException("The disk is full")

    override fun flush() = Unit

    override fun close() = Unit
}

private val KEY = ByteArray(SealedPieces.KEY_SIZE) { (it * 3 + 1).toByte() }

private val AD = "kg-test/sealing".encodeToByteArray() + byteArrayOf(0)

private val PLAINTEXT = "a file that is sealed".encodeToByteArray()

private val ROUND_TRIP_SIZES = listOf(
    0,
    1,
    PIECE_SIZE - 1,
    PIECE_SIZE,
    PIECE_SIZE + 1,
    3 * PIECE_SIZE + 17,
)

/** Odd sizes, so the writes cut the pieces anywhere. */
private val CHUNK_SIZES = listOf(1_021, 8_191, 65_537)

private fun seal(
    file: ByteArray,
    chunk: Int,
): ByteArray {
    val output = Buffer()
    val sink = SealingSink(output, KEY, AD)
    var offset = 0
    do {
        val end = minOf(offset + chunk, file.size)
        val source = Buffer().apply { write(file, offset, end) }
        sink.write(source, source.size)
        offset = end
    } while (offset < file.size)
    sink.finish()
    sink.close()
    return output.readByteArray()
}

private fun open(
    sealed: ByteArray,
): ByteArray = OpeningSource(
    input = Buffer().apply { write(sealed) },
    storedSize = sealed.size.toLong(),
    key = KEY,
    associatedData = AD,
).buffered().use { it.readByteArray() }
