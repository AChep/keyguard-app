package com.artemchep.keyguard.crypto

import com.artemchep.keyguard.nativecrypto.SealedPieces
import kotlinx.io.Buffer
import kotlinx.io.RawSink
import kotlinx.io.Sink
import kotlinx.io.buffered

/**
 * Seals what [write] writes into [output] as one file in the piece format of [SealedPieces],
 * under [key] and with the [associatedData], and returns the size of the file.
 *
 * The file ends only once [write] returns: if it fails, the last piece is not sealed and the
 * plaintext still buffered is dropped unsealed, so what reached [output] does not open as a
 * file. Borrows [output] and [key].
 */
internal fun sealTo(
    output: Sink,
    key: ByteArray,
    associatedData: ByteArray,
    pieces: SealedPieces = SealedPieces(),
    write: (plaintext: Sink) -> Unit,
): Long {
    val sealing = SealingSink(
        output = output,
        key = key,
        associatedData = associatedData,
        pieces = pieces,
    )
    val plaintext = sealing.buffered()
    try {
        write(plaintext)
        plaintext.flush()
        sealing.finish()
    } finally {
        // Closing the sealing sink first drops the plaintext still
        // buffered, unsealed, if the file did not end.
        sealing.close()
        plaintext.close()
    }
    return sealing.plainSize
}

/**
 * Seals what is written to it into [output] in the piece format of [SealedPieces], under
 * [key] and with the [associatedData].
 *
 * A piece is sealed once it is full and more of the file arrives, so the piece that ends the
 * file is the one that [finish] seals, flagged as the last. Until then the sink holds up to a
 * piece of plaintext: [flush] pushes only the sealed pieces. Closing the sink without [finish]
 * abandons the file: it seals no last piece, so what reached [output] does not open as a file.
 * A failure closes the sink, and a closed sink drops what is written to it.
 *
 * Borrows [output]: never closes it. Copies [key] and [associatedData]; the caller wipes its
 * own key. The plaintext the sink holds and its key are wiped when it closes.
 */
internal class SealingSink(
    private val output: Sink,
    key: ByteArray,
    associatedData: ByteArray,
    private val pieces: SealedPieces = SealedPieces(),
) : RawSink {
    private val key = key.copyOf()

    private val associatedData = associatedData.copyOf()

    /** The piece being filled, sealed once it is full and more arrives. */
    private val piece = ByteArray(SealedPieces.PIECE_SIZE)

    private var filled = 0

    private var index = 0L

    private var open = true

    /** The bytes written to the sink so far. */
    var plainSize: Long = 0L
        private set

    override fun write(
        source: Buffer,
        byteCount: Long,
    ) {
        require(byteCount in 0L..source.size) { "Invalid sealing write size" }
        if (!open) {
            // What a buffered wrapper drains once the sink is closed.
            source.skip(byteCount)
            return
        }
        closeOnFailure {
            var remaining = byteCount
            while (remaining > 0L) {
                if (filled == SealedPieces.PIECE_SIZE) {
                    // More of the file arrived, so the full piece is not the last.
                    sealPiece(last = false)
                }
                val count = minOf(remaining, (SealedPieces.PIECE_SIZE - filled).toLong()).toInt()
                val read = source.readAtMostTo(piece, filled, filled + count)
                check(read > 0) { "Sealing source ended early" }
                filled += read
                plainSize += read
                remaining -= read
            }
        }
    }

    /** Pushes the sealed pieces into [output]; the piece being filled stays. */
    override fun flush() {
        if (open) closeOnFailure { output.flush() }
    }

    /**
     * Seals what the sink holds as the last piece, and closes the sink: the file ends here. An
     * empty file is one empty piece.
     *
     * @throws IllegalStateException if the sink is closed, after a failure too.
     */
    fun finish() {
        check(open) { "Sealing sink is closed" }
        try {
            sealPiece(last = true)
        } finally {
            close()
        }
    }

    override fun close() {
        if (!open) return
        open = false
        piece.fill(0)
        filled = 0
        key.fill(0)
    }

    private fun sealPiece(
        last: Boolean,
    ) {
        val plaintext = if (filled == piece.size) piece else piece.copyOf(filled)
        try {
            val sealed = pieces.seal(
                key = key,
                index = index,
                last = last,
                associatedData = associatedData,
                piece = plaintext,
            )
            output.write(sealed)
        } finally {
            if (plaintext !== piece) plaintext.fill(0)
        }
        filled = 0
        index += 1
    }

    // A failure may leave a piece half written to the output,
    // so the sink must not be used again.
    @Suppress("TooGenericExceptionCaught")
    private inline fun closeOnFailure(block: () -> Unit) {
        try {
            block()
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }
}
