package com.artemchep.keyguard.feature.sharing

/** A verified file. The transfer opens only the current nonempty file, until its final acknowledgement. */
class WebAttachment(
    val size: Int,
    val openReader: () -> Reader,
) {
    interface Reader : AutoCloseable {
        /** Reads from [offset] into [data] from [startIndex] to the end and returns the byte count. */
        suspend fun readAt(
            offset: Int,
            data: ByteArray,
            startIndex: Int,
        ): Int
    }
}

/** One owner decision, one ordered stream. The peer can only acknowledge or cancel it. */
class WebTransfer(private val limits: WebLimits = WebLimits.local) {
    private var consumed = false

    suspend fun send(
        metadata: ByteArray,
        files: List<WebAttachment>,
        write: suspend (ByteArray, ShareMessage?) -> Unit,
        progress: (Int, Int) -> Unit,
    ) {
        check(!consumed)
        consumed = true
        require(limits == limits.bounded())
        require(metadata.size in 1..limits.manifestBytes)
        require(files.size <= limits.files && files.all { it.size in 0..limits.fileBytes })
        val fileBytes = files.sumOf { it.size }
        require(fileBytes <= limits.fileBytes)
        val total = metadata.size + fileBytes
        var sent = 0

        suspend fun sendPart(
            index: Int,
            size: Int,
            read: suspend (Int, ByteArray) -> Unit,
        ) {
            var offset = 0
            var outstanding = 0
            while (offset < size) {
                val count = minOf(CHUNK, size - offset)
                val packet = ByteArray(HEADER + count)
                val wait = ++outstanding == WINDOW || offset + count == size
                try {
                    packet[0] = index.toByte()
                    for (i in 0 until OFFSET_BYTES) {
                        packet[OFFSET_BYTES - i] = (offset ushr (i * Byte.SIZE_BITS)).toByte()
                    }
                    read(offset, packet)
                    offset += count
                    sent += count
                    write(packet, if (wait) ShareMessage.Ack(sent) else null)
                } finally {
                    packet.fill(0)
                }
                if (wait) {
                    progress(sent, total)
                    outstanding = 0
                }
            }
        }

        write(ShareProtocol.encode(ShareMessage.TransferStart(metadata.size)), null)
        sendPart(0, metadata.size) { offset, packet ->
            metadata.copyInto(packet, HEADER, offset, offset + packet.size - HEADER)
        }
        files.forEachIndexed { index, file ->
            if (file.size == 0) return@forEachIndexed
            file.openReader().use { reader ->
                sendPart(index + 1, file.size) { offset, packet ->
                    check(reader.readAt(offset, packet, HEADER) == packet.size - HEADER)
                }
            }
        }
        write(ShareProtocol.encode(ShareMessage.Finish), ShareMessage.Received)
    }

    companion object {
        const val MAX_FILES = 5
        const val MAX_BYTES = 10 * 1024 * 1024
        const val MAX_METADATA = 256 * 1024
        const val MAX_FIELDS = 512
        const val TIMEOUT_MS = 180_000L
        internal const val CHUNK = 15 * 1024
        internal const val WINDOW = 4
        internal const val OFFSET_BYTES = 3
        internal const val HEADER = 1 + OFFSET_BYTES
    }
}
