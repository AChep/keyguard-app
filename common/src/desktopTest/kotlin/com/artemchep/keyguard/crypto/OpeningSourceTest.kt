package com.artemchep.keyguard.crypto

import com.artemchep.keyguard.common.service.attachment.offline.impl.OFFLINE_COPY_ASSOCIATED_DATA
import com.artemchep.keyguard.nativecrypto.SealedPieces
import com.artemchep.keyguard.nativecrypto.SealedPieces.Companion.PIECE_SIZE
import com.artemchep.keyguard.nativecrypto.SealedPieces.Companion.STORED_PIECE_SIZE
import kotlinx.io.Buffer
import kotlinx.io.RawSource
import kotlinx.io.buffered
import kotlinx.io.readByteArray
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@Suppress("TooManyFunctions")
class OpeningSourceTest {
    @Test
    fun `a file opens in odd reads`() {
        val sealed = seal(FILE)
        val source = opening(sealed)
        val output = Buffer()

        while (true) {
            val read = source.readAtMostTo(output, 7_777L)
            if (read < 0) break
        }
        source.close()

        assertContentEquals(FILE, output.readByteArray())
    }

    @Test
    fun `a file opens to the plain size of its stored size`() {
        val sealed = seal(FILE)

        val opened = opening(sealed).readAll()

        assertEquals(SealedPieces.plainSize(sealed.size.toLong()), opened.size.toLong())
    }

    @Test
    fun `a file cut at a piece boundary does not open`() {
        val sealed = seal(FILE)

        val cut = sealed.copyOf(2 * STORED_PIECE_SIZE)

        assertOpensOnly(cut, pieces = 1)
    }

    @Test
    fun `a file cut inside a piece does not open`() {
        val sealed = seal(FILE)

        val cut = sealed.copyOf(2 * STORED_PIECE_SIZE + 100)

        assertOpensOnly(cut, pieces = 2)
    }

    @Test
    fun `a file shorter than its size does not open`() {
        val sealed = seal(FILE)
        val input = Buffer().apply { write(sealed, 0, sealed.size - 1) }

        val source = OpeningSource(input, sealed.size.toLong(), KEY, AD)

        assertOpensOnly(source, pieces = 3)
    }

    @Test
    fun `a file longer than its size does not open`() {
        val sealed = seal(FILE)
        val input = Buffer().apply {
            write(sealed)
            writeByte(0)
        }

        val source = OpeningSource(input, sealed.size.toLong(), KEY, AD)

        assertOpensOnly(source, pieces = 3)
    }

    @Test
    fun `a size of no sealed file is refused up front`() {
        val input = ClosingRawSource()

        assertFailsWith<SealedPieceException> {
            OpeningSource(input.buffered(), storedSize = STORED_PIECE_SIZE + 3L, KEY, AD)
        }
        assertTrue(input.closed)
    }

    @Test
    fun `a flipped byte does not open`() {
        val sealed = seal(FILE)
        val index = 2 * STORED_PIECE_SIZE + 1_000
        sealed[index] = (sealed[index].toInt() xor 0x10).toByte()

        assertOpensOnly(sealed, pieces = 2)
    }

    @Test
    fun `swapped pieces do not open`() {
        val sealed = seal(FILE)
        val swapped = sealed.copyOf()
        sealed.copyInto(swapped, 0, STORED_PIECE_SIZE, 2 * STORED_PIECE_SIZE)
        sealed.copyInto(swapped, STORED_PIECE_SIZE, 0, STORED_PIECE_SIZE)

        assertOpensOnly(swapped, pieces = 0)
    }

    @Test
    fun `a file does not open with another key`() {
        val sealed = seal(FILE)
        val key = KEY.copyOf().apply { this[0] = (this[0] + 1).toByte() }

        assertOpensOnly(opening(sealed, key = key), pieces = 0)
    }

    @Test
    fun `a native blob does not open as an offline copy`() {
        val sealed = seal(FILE, ad = NATIVE_BLOB_AD)

        assertOpensOnly(opening(sealed, ad = OFFLINE_COPY_ASSOCIATED_DATA), pieces = 0)
    }

    @Test
    fun `an offline copy does not open as a native blob`() {
        val sealed = seal(FILE, ad = OFFLINE_COPY_ASSOCIATED_DATA)

        assertContentEquals(FILE, opening(sealed, ad = OFFLINE_COPY_ASSOCIATED_DATA).readAll())
        assertOpensOnly(opening(sealed, ad = NATIVE_BLOB_AD), pieces = 0)
    }

    @Test
    fun `a failed read fails the reads that follow`() {
        val sealed = seal(FILE)
        sealed[10] = (sealed[10].toInt() xor 1).toByte()
        val source = opening(sealed)

        assertFailsWith<SealedPieceException> { source.readAtMostTo(Buffer(), 1L) }
        assertFailsWith<SealedPieceException> { source.readAtMostTo(Buffer(), 1L) }
        source.close()
    }

    @Test
    fun `the caller's key is copied`() {
        val sealed = seal(FILE)
        val key = KEY.copyOf()
        val source = opening(sealed, key = key)
        key.fill(0)

        assertContentEquals(FILE, source.readAll())
    }

    /**
     * Reads the [sealed] file and checks that only the first [pieces]
     * pieces are handed on before the read fails: nothing of a piece that
     * does not open.
     */
    private fun assertOpensOnly(
        sealed: ByteArray,
        pieces: Int,
    ) = assertOpensOnly(opening(sealed), pieces)

    private fun assertOpensOnly(
        source: OpeningSource,
        pieces: Int,
    ) {
        val output = Buffer()
        assertFailsWith<SealedPieceException> {
            while (true) {
                if (source.readAtMostTo(output, Long.MAX_VALUE) < 0) break
            }
        }
        source.close()
        val opened = output.readByteArray()
        assertEquals(pieces * PIECE_SIZE, opened.size)
        assertContentEquals(FILE.copyOf(pieces * PIECE_SIZE), opened)
    }
}

private val PIECES = SealedPieces()

private val KEY = ByteArray(SealedPieces.KEY_SIZE) { (it * 5 + 2).toByte() }

private val AD = "kg-test/opening".encodeToByteArray() + byteArrayOf(0)

/** The associated data of the blobs of native accounts. */
private val NATIVE_BLOB_AD = "kg-native/v1/blob".encodeToByteArray() + byteArrayOf(0)

/** Three full pieces and a short one. */
private val FILE = ByteArray(3 * PIECE_SIZE + 17) { (it * 13 + 5).toByte() }

private fun seal(
    file: ByteArray,
    ad: ByteArray = AD,
): ByteArray {
    val output = Buffer()
    val sink = SealingSink(output, KEY, ad)
    sink.write(Buffer().apply { write(file) }, file.size.toLong())
    sink.finish()
    sink.close()
    return output.readByteArray()
}

private fun opening(
    sealed: ByteArray,
    key: ByteArray = KEY,
    ad: ByteArray = AD,
) = OpeningSource(
    input = Buffer().apply { write(sealed) },
    storedSize = sealed.size.toLong(),
    key = key,
    associatedData = ad,
    pieces = PIECES,
)

private fun OpeningSource.readAll(): ByteArray = buffered().use { it.readByteArray() }

/** Tells whether it was closed. */
private class ClosingRawSource : RawSource {
    var closed = false

    override fun readAtMostTo(
        sink: Buffer,
        byteCount: Long,
    ): Long = -1L

    override fun close() {
        closed = true
    }
}
