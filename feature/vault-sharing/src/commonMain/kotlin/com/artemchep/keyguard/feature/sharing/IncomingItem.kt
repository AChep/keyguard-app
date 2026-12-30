package com.artemchep.keyguard.feature.sharing

/** Only a complete, verified selection can be handed off to the result screen. */
class ReceivedItem internal constructor(
    val manifest: WebManifest,
    val files: List<ByteArray>,
) : AutoCloseable {
    override fun close() {
        files.forEach { it.fill(0) }
    }
}

/** The inverse of [WebTransfer]. One bounded manifest, then exactly the files it describes. */
class IncomingItem(
    manifestBytes: Int,
    private val limits: WebLimits,
    private val sha256: (ByteArray) -> ByteArray,
    private val typedFields: Boolean = false,
) : AutoCloseable {
    private var manifest: WebManifest? = null
    private val files = mutableListOf<ByteArray>()
    private var buffer: ByteArray
    private var ordinal = 0
    private var offset = 0
    private var window = 0
    private var received = 0
    private var total = 0
    private var closed = false

    init {
        require(limits == limits.bounded() && manifestBytes > 0)
        if (manifestBytes > limits.manifestBytes) throw ShareViolation(ShareError.LIMIT_EXCEEDED)
        buffer = ByteArray(manifestBytes)
    }

    val progress: Int? get() = if (total == 0) null else received * PERCENT / total

    /** Returns the cumulative acknowledgement at each window boundary and the end of each nonempty part. */
    fun accept(packet: ByteArray): ShareMessage.Ack? {
        require(!closed && packet.size > WebTransfer.HEADER && packet[0].toInt() == ordinal)
        var start = 0
        for (i in 1..WebTransfer.OFFSET_BYTES) {
            start = (start shl Byte.SIZE_BITS) or packet[i].toUByte().toInt()
        }
        val size = packet.size - WebTransfer.HEADER
        require(start == offset && size == minOf(WebTransfer.CHUNK, buffer.size - offset))
        packet.copyInto(buffer, offset, WebTransfer.HEADER)
        received += size
        offset += size
        window++
        if (offset == buffer.size) {
            advance()
        } else if (window < WebTransfer.WINDOW) {
            return null
        }
        window = 0
        return ShareMessage.Ack(received)
    }

    private fun advance() {
        if (ordinal == 0) {
            val parsed = WebManifest.decode(buffer, limits, typedFields)
            manifest = parsed
            total = received + parsed.files.sumOf { it.size }
            buffer.fill(0)
        } else {
            verifyFile()
        }
        ordinal++
        offset = 0
        buffer = byteArrayOf()
        val descriptors = checkNotNull(manifest).files
        // Empty files have no wire record, but their digests must still match.
        while (ordinal <= descriptors.size) {
            buffer = ByteArray(descriptors[ordinal - 1].size)
            if (buffer.isNotEmpty()) break
            verifyFile()
            ordinal++
        }
    }

    private fun verifyFile() {
        require(sha256(buffer).toHexString() == checkNotNull(manifest).files[ordinal - 1].sha256)
        files += buffer
    }

    /** Transfer ownership of the verified buffers exactly once, on the peer's finish command. */
    fun finish(): ReceivedItem {
        val selection = requireNotNull(manifest)
        require(!closed && received == total && files.size == selection.files.size)
        val item = ReceivedItem(selection, files.toList())
        files.clear()
        close()
        return item
    }

    override fun close() {
        closed = true
        buffer.fill(0)
        files.forEach { it.fill(0) }
        files.clear()
        manifest = null
    }

    private companion object {
        const val PERCENT = 100
    }
}
