package com.artemchep.keyguard.nativecrypto

import com.artemchep.keyguard.nativecrypto.SealedPieces.Companion.PIECE_SIZE
import com.artemchep.keyguard.nativecrypto.SealedPieces.Companion.STORED_PIECE_SIZE
import com.artemchep.keyguard.nativecrypto.SealedPieces.Companion.TAG_SIZE
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SealedPiecesTest {
    private val pieces = SealedPieces()
    private val key = ByteArray(SealedPieces.KEY_SIZE) { it.toByte() }
    private val ad = "kg-test/pieces".encodeToByteArray() + byteArrayOf(0)

    @Test
    fun filesOfEverySizeRoundTrip() {
        listOf(
            PIECE_SIZE * 5 / 2 to 3L,
            PIECE_SIZE * 2 to 2L,
            100 to 1L,
            0 to 1L,
        ).forEach { (size, count) ->
            val file = ByteArray(size) { (it * 31 + 7).toByte() }
            val stored = sealFile(file)
            assertEquals(SealedPieces.storedSize(size.toLong()), stored.size.toLong())
            assertEquals(size.toLong(), SealedPieces.plainSize(stored.size.toLong()))
            assertEquals(count, SealedPieces.pieceCount(stored.size.toLong()))
            assertContentEquals(file, openFile(stored))
        }
    }

    @Test
    fun anEmptyFileIsOneEmptyPiece() {
        val stored = sealFile(ByteArray(0))
        assertEquals(TAG_SIZE, stored.size)
        assertContentEquals(ByteArray(0), pieces.open(key, 0, last = true, ad, stored))
    }

    @Test
    fun aFileOfWholePiecesEndsWithItsLastFullPiece() {
        val stored = sealFile(ByteArray(PIECE_SIZE * 2) { it.toByte() })
        assertEquals(2 * STORED_PIECE_SIZE, stored.size)
        val second = stored.copyOfRange(STORED_PIECE_SIZE, stored.size)
        assertNotNull(pieces.open(key, 1, last = true, ad, second))
        assertNull(pieces.open(key, 1, last = false, ad, second))
    }

    @Test
    fun aPieceOpensOnlyAsItself() {
        val piece = "a piece of a file".encodeToByteArray()
        val sealed = pieces.seal(key, 3, last = true, ad, piece)
        assertEquals(piece.size + TAG_SIZE, sealed.size)
        assertContentEquals(piece, pieces.open(key, 3, last = true, ad, sealed))

        assertNull(pieces.open(key, 3, last = false, ad, sealed))
        assertNull(pieces.open(key, 2, last = true, ad, sealed))
        assertNull(pieces.open(key, 4, last = true, ad, sealed))
        assertNull(pieces.open(key, 3, last = true, "kg-test/other".encodeToByteArray() + byteArrayOf(0), sealed))
        assertNull(pieces.open(key, 3, last = true, byteArrayOf(), sealed))
        assertNull(pieces.open(ByteArray(SealedPieces.KEY_SIZE) { 7 }, 3, last = true, ad, sealed))
        listOf(0, piece.size - 1, piece.size, sealed.size - 1).forEach { at ->
            val flipped = sealed.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }
            assertNull(pieces.open(key, 3, last = true, ad, flipped))
        }
    }

    @Test
    fun swappedOrReorderedPiecesDoNotOpen() {
        val stored = sealFile(ByteArray(PIECE_SIZE * 5 / 2) { it.toByte() })
        val first = stored.copyOfRange(0, STORED_PIECE_SIZE)
        val second = stored.copyOfRange(STORED_PIECE_SIZE, 2 * STORED_PIECE_SIZE)
        val third = stored.copyOfRange(2 * STORED_PIECE_SIZE, stored.size)
        assertNull(openFile(second + first + third))
        assertNull(pieces.open(key, 0, last = false, ad, second))
        assertNull(pieces.open(key, 1, last = false, ad, first))
    }

    @Test
    fun aFileCutOffOrExtendedAtAPieceBoundaryDoesNotOpen() {
        val stored = sealFile(ByteArray(PIECE_SIZE * 5 / 2) { it.toByte() })
        // A valid size, but the new last piece was sealed as one that does not end the file.
        val cut = stored.copyOf(2 * STORED_PIECE_SIZE)
        assertEquals(2L * PIECE_SIZE, SealedPieces.plainSize(cut.size.toLong()))
        assertNull(openFile(cut))
        assertNull(openFile(stored.copyOf(STORED_PIECE_SIZE)))

        val whole = sealFile(ByteArray(PIECE_SIZE * 2) { it.toByte() })
        val extra = pieces.seal(key, 2, last = true, ad, byteArrayOf(1))
        assertNull(openFile(whole + extra))
    }

    @Test
    fun aSealedPieceOfAnotherSizeDoesNotOpen() {
        // Sealed without the size checks of seal: the tag is right, so only the size can refuse the piece.
        fun sealAnySize(index: Long, last: Boolean, size: Int): ByteArray =
            NativeCryptoPrimitives.xChaCha20Poly1305Seal(key, SealedPieces.nonce(index, last), ad, ByteArray(size))

        assertNotNull(pieces.open(key, 0, last = false, ad, sealAnySize(0, last = false, PIECE_SIZE)))
        assertNull(pieces.open(key, 0, last = false, ad, sealAnySize(0, last = false, PIECE_SIZE - 1)))
        assertNull(pieces.open(key, 0, last = true, ad, sealAnySize(0, last = true, PIECE_SIZE + 1)))
        assertNull(pieces.open(key, 1, last = true, ad, sealAnySize(1, last = true, 0)))
        assertNull(pieces.open(key, 0, last = true, ad, sealAnySize(0, last = true, 0).copyOf(TAG_SIZE - 1)))
    }

    @Test
    fun sealRejectsPiecesThatNoFileHas() {
        listOf(
            { pieces.seal(key.copyOf(31), 0, last = true, ad, ByteArray(1)) },
            { pieces.seal(key, 0, last = true, ad, ByteArray(PIECE_SIZE + 1)) },
            { pieces.seal(key, 0, last = false, ad, ByteArray(PIECE_SIZE - 1)) },
            { pieces.seal(key, 1, last = true, ad, ByteArray(0)) },
            { pieces.seal(key, -1, last = true, ad, ByteArray(1)) },
        ).forEach { call -> assertFailsWith<IllegalArgumentException> { call() } }
        assertFailsWith<IllegalArgumentException> {
            pieces.open(key.copyOf(31), 0, last = true, ad, ByteArray(TAG_SIZE))
        }
    }

    @Test
    fun theNonceIsTheNumberAndTheLastFlag() {
        assertEquals("00".repeat(24), SealedPieces.nonce(0, last = false).toHexString())
        assertEquals("00".repeat(23) + "01", SealedPieces.nonce(0, last = true).toHexString())
        assertEquals("00".repeat(15) + "0000000000000001" + "00", SealedPieces.nonce(1, last = false).toHexString())
        assertEquals("00".repeat(15) + "0000000000000001" + "01", SealedPieces.nonce(1, last = true).toHexString())
        assertEquals(
            "00".repeat(15) + "0102030405060708" + "00",
            SealedPieces.nonce(0x0102030405060708, last = false).toHexString(),
        )
        assertEquals(
            "00".repeat(15) + "0102030405060708" + "01",
            SealedPieces.nonce(0x0102030405060708, last = true).toHexString(),
        )
        assertFailsWith<IllegalArgumentException> { SealedPieces.nonce(-1, last = false) }
    }

    @Test
    fun theGivenAeadGetsThePieceNonceAndTheCallerAssociatedData() {
        val calls = mutableListOf<Pair<String, String>>()
        val fake = object : SealedPieces.Aead {
            override fun seal(
                key: ByteArray,
                nonce: ByteArray,
                associatedData: ByteArray,
                plaintext: ByteArray,
            ): ByteArray {
                calls += nonce.toHexString() to associatedData.toHexString()
                return plaintext + ByteArray(TAG_SIZE)
            }

            override fun open(
                key: ByteArray,
                nonce: ByteArray,
                associatedData: ByteArray,
                ciphertext: ByteArray,
            ): ByteArray? {
                calls += nonce.toHexString() to associatedData.toHexString()
                return null
            }
        }
        val faked = SealedPieces(fake)
        assertEquals(PIECE_SIZE + TAG_SIZE, faked.seal(key, 5, last = false, ad, ByteArray(PIECE_SIZE)).size)
        assertNull(faked.open(key, 6, last = true, ad, ByteArray(TAG_SIZE + 1)))
        assertNull(faked.open(key, 6, last = true, ad, ByteArray(TAG_SIZE)))
        assertEquals(
            listOf(
                SealedPieces.nonce(5, last = false).toHexString() to ad.toHexString(),
                SealedPieces.nonce(6, last = true).toHexString() to ad.toHexString(),
            ),
            calls,
        )
    }

    @Test
    fun storedAndPlainSizesMatch() {
        listOf(
            0L to 16L,
            1L to 17L,
            PIECE_SIZE - 1L to 65_551L,
            PIECE_SIZE.toLong() to 65_552L,
            PIECE_SIZE + 1L to 65_569L,
            3L * PIECE_SIZE to 196_656L,
        ).forEach { (plain, stored) ->
            assertEquals(stored, SealedPieces.storedSize(plain))
            assertEquals(plain, SealedPieces.plainSize(stored))
        }
        assertFailsWith<IllegalArgumentException> { SealedPieces.storedSize(-1) }
    }

    @Test
    fun noFileHasAnInvalidStoredSize() {
        listOf(
            Long.MIN_VALUE,
            -1L,
            0L,
            TAG_SIZE - 1L,
            // A last piece shorter than its tag.
            STORED_PIECE_SIZE + 1L,
            STORED_PIECE_SIZE + TAG_SIZE - 1L,
            // An empty last piece after a full one.
            STORED_PIECE_SIZE + TAG_SIZE.toLong(),
            3L * STORED_PIECE_SIZE + TAG_SIZE,
        ).forEach { stored ->
            assertNull(SealedPieces.plainSize(stored), "stored size $stored")
            assertFailsWith<IllegalArgumentException> { SealedPieces.pieceCount(stored) }
        }
    }

    @Test
    fun hugeSizesDoNotOverflow() {
        assertFailsWith<IllegalArgumentException> { SealedPieces.storedSize(Long.MAX_VALUE) }
        assertFailsWith<IllegalArgumentException> { SealedPieces.pieceOffset(Long.MAX_VALUE) }
        (0L until STORED_PIECE_SIZE).forEach { back ->
            val stored = Long.MAX_VALUE - back
            val plain = SealedPieces.plainSize(stored) ?: return@forEach
            assertEquals(stored, SealedPieces.storedSize(plain))
            val count = SealedPieces.pieceCount(stored)
            val last = SealedPieces.storedPieceSize(stored, count - 1)
            assertEquals(stored, SealedPieces.pieceOffset(count - 1) + last)
        }
    }

    @Test
    fun piecesAreLaidOutOneAfterTheOther() {
        val stored = SealedPieces.storedSize(PIECE_SIZE * 5L / 2)
        assertEquals(3L, SealedPieces.pieceCount(stored))
        assertEquals(listOf(0L, 65_552L, 131_104L), (0L..2L).map { SealedPieces.pieceOffset(it) })
        assertEquals(
            listOf(STORED_PIECE_SIZE, STORED_PIECE_SIZE, PIECE_SIZE / 2 + TAG_SIZE),
            (0L..2L).map { SealedPieces.storedPieceSize(stored, it) },
        )
        assertEquals(TAG_SIZE, SealedPieces.storedPieceSize(TAG_SIZE.toLong(), 0))
        assertFailsWith<IllegalArgumentException> { SealedPieces.storedPieceSize(stored, 3) }
        assertFailsWith<IllegalArgumentException> { SealedPieces.storedPieceSize(stored, -1) }
        assertFailsWith<IllegalArgumentException> { SealedPieces.pieceOffset(-1) }
    }

    /**
     * Piece 0, the last, sealed with the associated data of a native account's blob: the native
     * module's `Blobs.sealPiece` must give the same bytes. Confirmed with libsodium's
     * `crypto_aead_xchacha20poly1305_ietf_encrypt`.
     */
    @Test
    fun aPieceWithTheNativeBlobLabelMatchesTheFixedVector() {
        val nativeAd = "kg-native/v1/blob".encodeToByteArray() + byteArrayOf(0)
        val fileKey = ByteArray(SealedPieces.KEY_SIZE) { it.toByte() }
        val piece = "a piece of a file".encodeToByteArray()
        val sealed = "2454add885d453d21151e73214182cc32c1a3674cb4feb66769fc7f85a810bc2fd"
        assertEquals(sealed, pieces.seal(fileKey, 0, last = true, nativeAd, piece).toHexString())
        assertContentEquals(piece, pieces.open(fileKey, 0, last = true, nativeAd, sealed.hexToByteArray()))
    }

    /** Seals [file] piece by piece, as a writer of the format does, and joins the pieces. */
    private fun sealFile(file: ByteArray): ByteArray {
        val count = maxOf(1, (file.size + PIECE_SIZE - 1) / PIECE_SIZE)
        return (0 until count)
            .map { index ->
                val piece = file.copyOfRange(index * PIECE_SIZE, minOf(file.size, (index + 1) * PIECE_SIZE))
                pieces.seal(key, index.toLong(), last = index == count - 1, ad, piece)
            }
            .fold(ByteArray(0)) { acc, sealed -> acc + sealed }
    }

    /** Opens [stored] piece by piece, as a reader of the format does: null if any piece does not open. */
    private fun openFile(stored: ByteArray): ByteArray? {
        val size = stored.size.toLong()
        val count = SealedPieces.plainSize(size)?.let { SealedPieces.pieceCount(size) } ?: return null
        val opened = (0 until count).map { index ->
            val offset = SealedPieces.pieceOffset(index).toInt()
            val sealed = stored.copyOfRange(offset, offset + SealedPieces.storedPieceSize(size, index))
            pieces.open(key, index, last = index == count - 1, ad, sealed)
        }
        return if (null in opened) null else opened.filterNotNull().fold(ByteArray(0)) { acc, piece -> acc + piece }
    }
}
