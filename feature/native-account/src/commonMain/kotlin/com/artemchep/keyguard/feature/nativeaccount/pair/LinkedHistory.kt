package com.artemchep.keyguard.feature.nativeaccount.pair

import com.artemchep.keyguard.feature.nativeaccount.codec.Blobs
import com.artemchep.keyguard.feature.nativeaccount.codec.OBJECT_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.codec.PIECE_SIZE
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.TAG_SIZE

/**
 * A private snapshot for one grant. A fresh random file key is mandatory for each snapshot.
 * u32 count, then u32 length and original bytes per statement, then zeros to a full piece.
 * As for attachments, the last piece authenticates the end. No group object key is involved.
 */
class LinkedHistory(primitives: Primitives) {
    private val blobs = Blobs(primitives)

    fun seal(
        statements: PairingSnapshot,
        key: ByteArray,
    ): ByteArray {
        val lengths = statements.indices.map(statements::length)
        require(lengths.isNotEmpty() && fitsPairingSizes(lengths))
        val size = (lengths.size + 1) * Int.SIZE_BYTES + lengths.sum()
        val output = ByteArray(pieces(size) * SEALED_SIZE)
        val piece = ByteArray(PIECE_SIZE)
        var offset = 0
        var index = 0

        fun flush() {
            val last = index + 1 == output.size / SEALED_SIZE
            blobs.sealPiece(key, index.toLong(), last, piece).copyInto(output, index * SEALED_SIZE)
            index++
            offset = 0
            piece.fill(0)
        }

        fun append(bytes: ByteArray) {
            var start = 0
            while (start < bytes.size) {
                val amount = minOf(bytes.size - start, PIECE_SIZE - offset)
                bytes.copyInto(piece, offset, start, start + amount)
                offset += amount
                start += amount
                if (offset == PIECE_SIZE) flush()
            }
        }

        append(lengths.size.asBytes())
        statements.forEachIndexed { i, bytes ->
            require(bytes.size == lengths[i])
            append(bytes.size.asBytes())
            append(bytes)
        }
        if (offset > 0) flush()
        return output
    }

    /** Staging keeps only one decrypted piece and one statement in memory at a time. */
    fun open(
        blob: ByteArray,
        key: ByteArray,
        output: PairingStorage,
    ): PairingSnapshot {
        require(blob.size in SEALED_SIZE..MAX_BYTES && blob.size % SEALED_SIZE == 0)
        var index = 0
        var piece = byteArrayOf()
        var offset = 0

        fun read(size: Int): ByteArray {
            val result = ByteArray(size)
            var copied = 0
            while (copied < size) {
                if (offset == piece.size) {
                    val start = index * SEALED_SIZE
                    val end = start + SEALED_SIZE
                    require(end <= blob.size)
                    piece = requireNotNull(
                        blobs.openPiece(key, index.toLong(), end == blob.size, blob.copyOfRange(start, end)),
                    )
                    index++
                    offset = 0
                }
                val amount = minOf(size - copied, piece.size - offset)
                piece.copyInto(result, copied, offset, offset + amount)
                offset += amount
                copied += amount
            }
            return result
        }

        fun length() = read(Int.SIZE_BYTES).fold(0) { n, b -> (n shl Byte.SIZE_BITS) or b.toUByte().toInt() }
        val count = length()
        require(count in 1..PAIRING_STATEMENTS_COUNT_LIMIT)
        var remaining = PAIRING_STATEMENTS_LIMIT
        repeat(count) {
            val size = length()
            require(size in 1..minOf(remaining, OBJECT_LIMIT))
            remaining -= size
            output.append(PublicBytes.owning(read(size)))
        }
        require(index * SEALED_SIZE == blob.size && (offset until piece.size).all { piece[it] == 0.toByte() })
        return output.seal()
    }

    private fun Int.asBytes() = ByteArray(Int.SIZE_BYTES) { i ->
        (this ushr ((Int.SIZE_BYTES - i - 1) * Byte.SIZE_BITS)).toByte()
    }

    companion object {
        private const val SEALED_SIZE = PIECE_SIZE + TAG_SIZE

        private fun pieces(size: Int) = (size + PIECE_SIZE - 1) / PIECE_SIZE

        val MAX_BYTES = pieces(
            PAIRING_STATEMENTS_LIMIT + (PAIRING_STATEMENTS_COUNT_LIMIT + 1) * Int.SIZE_BYTES,
        ) * SEALED_SIZE
    }
}
