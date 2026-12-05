package com.artemchep.keyguard.crypto

import com.artemchep.keyguard.nativecrypto.SealedPieces
import kotlinx.io.Buffer
import kotlinx.io.IOException
import kotlinx.io.RawSource
import kotlinx.io.Source

/**
 * A file sealed in the piece format of [SealedPieces] that does not open: its size is not one
 * of a sealed file, it ends early, or one of its pieces does not open under the key.
 */
internal class SealedPieceException(
    message: String,
) : IOException(message)

/**
 * Opens [input], a file sealed in the piece format of [SealedPieces] that is [storedSize]
 * bytes long, under [key] and with the [associatedData].
 *
 * The pieces open one by one, in their place and as the last piece or not as the [storedSize]
 * says. A piece is passed on only once its tag checks: where one does not open, nothing of it
 * is read and the read fails with a [SealedPieceException], as do all later reads.
 *
 * Owns [input], which closing the source closes, also if the constructor fails. Copies [key]
 * and [associatedData]; the caller wipes its own key. The key is wiped on close.
 *
 * @throws SealedPieceException if no sealed file is [storedSize] bytes long.
 */
internal class OpeningSource(
    private val input: Source,
    private val storedSize: Long,
    key: ByteArray,
    associatedData: ByteArray,
    private val pieces: SealedPieces = SealedPieces(),
) : RawSource {
    init {
        if (SealedPieces.plainSize(storedSize) == null) {
            input.close()
            throw SealedPieceException("No sealed file is $storedSize bytes long.")
        }
    }

    private val pieceCount = SealedPieces.pieceCount(storedSize)

    private val key = key.copyOf()

    private val associatedData = associatedData.copyOf()

    /** A full sealed piece as it is read, reused for every full piece. */
    private val fullPiece = ByteArray(SealedPieces.STORED_PIECE_SIZE)

    /** The opened piece, passed on as it is read. */
    private val opened = Buffer()

    private var index = 0L

    private var failed = false

    private var closed = false

    override fun readAtMostTo(
        sink: Buffer,
        byteCount: Long,
    ): Long {
        check(!closed) { "Opening source is closed" }
        require(byteCount >= 0L) { "Invalid opening read size" }
        if (failed) throw SealedPieceException("An earlier piece of the file did not open.")
        while (opened.exhausted()) {
            if (index == pieceCount) return -1L
            openNext()
        }
        return opened.readAtMostTo(sink, byteCount)
    }

    private fun openNext() {
        val last = index == pieceCount - 1
        val size = SealedPieces.storedPieceSize(storedSize, index)
        // Only the last piece may be shorter.
        val sealed = if (size == fullPiece.size) fullPiece else ByteArray(size)
        failOnError {
            input.readFully(sealed)
            if (last && !input.exhausted()) {
                throw SealedPieceException("The file goes on past its last piece.")
            }
            val piece = pieces.open(
                key = key,
                index = index,
                last = last,
                associatedData = associatedData,
                sealed = sealed,
            ) ?: throw SealedPieceException("Piece $index of the file does not open.")
            try {
                opened.write(piece)
            } finally {
                piece.fill(0)
            }
        }
        index += 1
    }

    private fun Source.readFully(
        bytes: ByteArray,
    ) {
        var read = 0
        while (read < bytes.size) {
            val count = readAtMostTo(bytes, read, bytes.size)
            if (count < 0) {
                throw SealedPieceException("The file ends inside piece $index.")
            }
            read += count
        }
    }

    // Once a piece did not open, the position in the input is lost.
    @Suppress("TooGenericExceptionCaught")
    private inline fun failOnError(block: () -> Unit) {
        try {
            block()
        } catch (failure: Throwable) {
            failed = true
            throw failure
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        key.fill(0)
        opened.clear()
        input.close()
    }
}
