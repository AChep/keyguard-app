package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.Id

// A blob is the file cut into pieces of 65,536 bytes, each sealed by itself
// and joined.
//
//     piece i = Aead(file key, nonce, "blob" ‖ 0x00, the piece's bytes)
//     nonce   = 15 zero bytes ‖ u64(i) ‖ (0x01 for the last piece, 0x00 otherwise)

/** The bytes of a piece of a file, but for the last. */
const val PIECE_SIZE: Int = 65_536

private const val NONCE_ZEROS = 15
private const val LAST: Byte = 0x01
private const val BITS_PER_BYTE = 8

/**
 * A SHA-256 that is handed its input in parts, such as a digest session of the native library:
 * a blob is up to 100 MiB, and its id is worked out without holding it.
 */
interface Sha256Stream {
    fun update(
        data: ByteArray,
        offset: Int,
        length: Int,
    )

    /** The digest of everything [update] was handed, 32 bytes. */
    fun finish(): ByteArray
}

/** A blob's id worked out as its bytes go by: [Blobs.id] of everything [update] was handed. */
class BlobIdStream internal constructor(private val sha256: Sha256Stream) {
    fun update(
        data: ByteArray,
        offset: Int = 0,
        length: Int = data.size - offset,
    ) = sha256.update(data, offset, length)

    fun finish(): Id = Id.of(sha256.finish())
}

/** Seals and opens the pieces of a blob, and names a blob. */
class Blobs(private val primitives: Primitives) {
    /**
     * A blob's id as [id] works it out, over [sha256], a SHA-256 the caller opened for it: the
     * label goes in first, and the blob's bytes follow in any parts.
     */
    fun idStream(sha256: Sha256Stream): BlobIdStream {
        val label = (primitives.labelPrefix + Labels.ID_BLOB).encodeToByteArray() + byteArrayOf(0)
        sha256.update(label, 0, label.size)
        return BlobIdStream(sha256)
    }

    /** Seals [piece], number [index] of a file, the one that ends it if [last], under [fileKey]. */
    fun sealPiece(
        fileKey: ByteArray,
        index: Long,
        last: Boolean,
        piece: ByteArray,
    ): ByteArray {
        require(piece.size <= PIECE_SIZE) { "A piece is at most $PIECE_SIZE bytes." }
        return primitives.aead(fileKey, nonce(index, last), Labels.BLOB, byteArrayOf(), piece)
    }

    /** Opens piece number [index], the last if [last], or null if its tag does not check. */
    fun openPiece(
        fileKey: ByteArray,
        index: Long,
        last: Boolean,
        sealed: ByteArray,
    ): ByteArray? = primitives.openAead(fileKey, nonce(index, last), Labels.BLOB, byteArrayOf(), sealed)

    /** The nonce of piece [index]. */
    internal fun nonce(
        index: Long,
        last: Boolean,
    ): ByteArray {
        require(index >= 0) { "A piece's number is not negative." }
        val nonce = ByteArray(NONCE_SIZE)
        for (byte in 0 until Long.SIZE_BYTES) {
            nonce[NONCE_ZEROS + byte] = (index shr (BITS_PER_BYTE * (Long.SIZE_BYTES - 1 - byte))).toByte()
        }
        if (last) nonce[NONCE_SIZE - 1] = LAST
        return nonce
    }
}
