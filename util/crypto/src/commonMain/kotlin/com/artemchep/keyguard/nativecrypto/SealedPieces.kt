package com.artemchep.keyguard.nativecrypto

/**
 * Seals a file in pieces with XChaCha20-Poly1305: the blob format of native accounts, which
 * offline copies of attachments share.
 *
 * - The file is cut into pieces of [PIECE_SIZE] bytes, and the last piece holds the rest. An
 *   empty file is one empty piece. A file whose size is a multiple of [PIECE_SIZE] has no extra
 *   piece: its last full piece is the last.
 * - Each piece is sealed by itself: `Aead(key, nonce(i, last), associatedData, piece)`, the
 *   ciphertext followed by a [TAG_SIZE]-byte tag. The sealed pieces are stored one after the
 *   other, so a file takes [storedSize] bytes.
 * - The [nonce] of piece `i` is 15 zero bytes, `i` as a big-endian u64, then 0x01 for the last
 *   piece and 0x00 for any other. A piece opens only in its place and only as the last or not,
 *   so a file with pieces swapped, cut off or added does not open.
 * - The associated data is the caller's: it names what the pieces are for, so that pieces
 *   sealed for one use do not open for another. Native accounts pass `kg-native/v1/blob` ‖ 0x00.
 *
 * The nonces are the same for every file, so a key must seal exactly one file: draw a new random
 * [KEY_SIZE]-byte key for each file, a new copy of the same file included.
 *
 * @param aead the XChaCha20-Poly1305 to seal with; the native library's by default.
 */
public class SealedPieces(
    private val aead: Aead = NativeXChaCha20Poly1305,
) {
    /** XChaCha20-Poly1305 with a [KEY_SIZE]-byte key and a [NONCE_SIZE]-byte nonce. */
    public interface Aead {
        /** The ciphertext of [plaintext] followed by its [TAG_SIZE]-byte tag. */
        public fun seal(
            key: ByteArray,
            nonce: ByteArray,
            associatedData: ByteArray,
            plaintext: ByteArray,
        ): ByteArray

        /** The plaintext of what [seal] sealed, or null if the tag does not check. */
        public fun open(
            key: ByteArray,
            nonce: ByteArray,
            associatedData: ByteArray,
            ciphertext: ByteArray,
        ): ByteArray?
    }

    /**
     * Seals [piece], number [index] of a file, the one that ends the file if [last]. Every piece
     * but the last is [PIECE_SIZE] bytes, and only the piece of an empty file is empty.
     */
    public fun seal(
        key: ByteArray,
        index: Long,
        last: Boolean,
        associatedData: ByteArray,
        piece: ByteArray,
    ): ByteArray {
        require(key.size == KEY_SIZE) { "A key is $KEY_SIZE bytes." }
        require(piece.size <= PIECE_SIZE) { "A piece is at most $PIECE_SIZE bytes." }
        require(last || piece.size == PIECE_SIZE) { "Only the last piece is shorter than $PIECE_SIZE bytes." }
        require(index == 0L || piece.isNotEmpty()) { "Only the piece of an empty file is empty." }
        return aead.seal(key, nonce(index, last), associatedData, piece)
    }

    /**
     * Opens [sealed], piece number [index] of a file, the one that ends the file if [last]. Null
     * if it does not open as that piece: its tag does not check, or it is not of a size [seal]
     * makes for it.
     */
    public fun open(
        key: ByteArray,
        index: Long,
        last: Boolean,
        associatedData: ByteArray,
        sealed: ByteArray,
    ): ByteArray? {
        require(key.size == KEY_SIZE) { "A key is $KEY_SIZE bytes." }
        val nonce = nonce(index, last)
        val sized = when {
            !last -> sealed.size == STORED_PIECE_SIZE
            index == 0L -> sealed.size in TAG_SIZE..STORED_PIECE_SIZE
            else -> sealed.size in TAG_SIZE + 1..STORED_PIECE_SIZE
        }
        return if (sized) aead.open(key, nonce, associatedData, sealed) else null
    }

    public companion object {
        /** The bytes of each piece of a file but the last. */
        public const val PIECE_SIZE: Int = 65_536

        /** The bytes sealing adds to each piece. */
        public const val TAG_SIZE: Int = 16

        /** The bytes of a key. */
        public const val KEY_SIZE: Int = 32

        /** The bytes of a nonce. */
        public const val NONCE_SIZE: Int = 24

        /** The bytes of a full piece as stored: the piece and its tag. */
        public const val STORED_PIECE_SIZE: Int = PIECE_SIZE + TAG_SIZE

        private const val NONCE_INDEX_OFFSET = NONCE_SIZE - Long.SIZE_BYTES - 1
        private const val LAST_FLAG: Byte = 0x01

        /** The nonce of piece number [index], the one that ends the file if [last]. */
        public fun nonce(
            index: Long,
            last: Boolean,
        ): ByteArray {
            require(index >= 0) { "A piece's number is not negative." }
            val nonce = ByteArray(NONCE_SIZE)
            for (byte in 0 until Long.SIZE_BYTES) {
                val shift = Byte.SIZE_BITS * (Long.SIZE_BYTES - 1 - byte)
                nonce[NONCE_INDEX_OFFSET + byte] = (index ushr shift).toByte()
            }
            if (last) nonce[NONCE_SIZE - 1] = LAST_FLAG
            return nonce
        }

        /** The stored size of a file of [plainSize] bytes: the file and a tag for each piece. */
        public fun storedSize(plainSize: Long): Long {
            require(plainSize >= 0) { "A file's size is not negative." }
            val pieces = maxOf(1L, ceilDiv(plainSize, PIECE_SIZE))
            val tags = pieces * TAG_SIZE
            require(plainSize <= Long.MAX_VALUE - tags) { "A file of $plainSize bytes is too large." }
            return plainSize + tags
        }

        /**
         * The size of the file stored in [storedSize] bytes, or null where no file is stored in
         * that many: fewer than [TAG_SIZE], a last piece shorter than its tag, or an empty last
         * piece after full ones.
         */
        public fun plainSize(storedSize: Long): Long? {
            val full = storedSize / STORED_PIECE_SIZE
            val rest = storedSize % STORED_PIECE_SIZE
            return when {
                storedSize < TAG_SIZE -> null
                rest == 0L -> full * PIECE_SIZE
                rest > TAG_SIZE -> full * PIECE_SIZE + rest - TAG_SIZE
                // Only an empty file ends with an empty piece.
                full == 0L -> 0L
                else -> null
            }
        }

        /** The number of pieces in [storedSize] bytes, a size that [plainSize] accepts. */
        public fun pieceCount(storedSize: Long): Long {
            require(plainSize(storedSize) != null) { "No file is stored in $storedSize bytes." }
            return ceilDiv(storedSize, STORED_PIECE_SIZE)
        }

        /** Where piece number [index] starts in the stored file. */
        public fun pieceOffset(index: Long): Long {
            require(index >= 0) { "A piece's number is not negative." }
            require(index <= Long.MAX_VALUE / STORED_PIECE_SIZE) { "No file has piece number $index." }
            return index * STORED_PIECE_SIZE
        }

        /** The stored size of piece number [index] in [storedSize] bytes, a size that [plainSize] accepts. */
        public fun storedPieceSize(
            storedSize: Long,
            index: Long,
        ): Int {
            val count = pieceCount(storedSize)
            require(index in 0 until count) { "A file of $count pieces has no piece number $index." }
            return if (index < count - 1) STORED_PIECE_SIZE else (storedSize - pieceOffset(index)).toInt()
        }

        /** [value] / [divisor] rounded up, for a [value] that is not negative, without overflow. */
        private fun ceilDiv(
            value: Long,
            divisor: Int,
        ): Long = value / divisor + if (value % divisor == 0L) 0 else 1
    }
}

/** XChaCha20-Poly1305 of the native library. */
private object NativeXChaCha20Poly1305 : SealedPieces.Aead {
    override fun seal(
        key: ByteArray,
        nonce: ByteArray,
        associatedData: ByteArray,
        plaintext: ByteArray,
    ): ByteArray = NativeCryptoPrimitives.xChaCha20Poly1305Seal(key, nonce, associatedData, plaintext)

    override fun open(
        key: ByteArray,
        nonce: ByteArray,
        associatedData: ByteArray,
        ciphertext: ByteArray,
    ): ByteArray? = try {
        NativeCryptoPrimitives.xChaCha20Poly1305Open(key, nonce, associatedData, ciphertext)
    } catch (e: NativeCryptoException) {
        if (e.code != NativeCryptoErrorCode.AUTHENTICATION_FAILED) throw e
        null
    }
}
