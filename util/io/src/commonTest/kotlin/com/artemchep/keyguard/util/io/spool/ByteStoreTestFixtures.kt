package com.artemchep.keyguard.util.io.spool

import kotlinx.io.Buffer
import kotlinx.io.RawSink
import kotlinx.io.Sink
import kotlinx.io.readByteArray

internal fun ByteSnapshot.readBytes(): ByteArray = openSource().use { source ->
    source.readByteArray()
}

internal class FakeByteStoreWriter : ByteStoreWriter {
    private val buffer = Buffer()
    private var sinkClaimed = false
    private var ownershipTransferred = false
    var sealed = false
        private set
    var closed = false
        private set
    var closeFailure: Throwable? = null
    var snapshotCloseFailure: Throwable? = null
    var snapshotCloseCalls = 0
        private set
    val snapshotClosed: Boolean
        get() = snapshotCloseCalls > 0

    override fun sink(): Sink {
        check(!sinkClaimed)
        check(!sealed)
        check(!closed)
        sinkClaimed = true
        return buffer
    }

    override fun seal(): ByteSnapshot {
        check(!sealed)
        check(!closed)
        sealed = true
        ownershipTransferred = true
        val bytes = buffer.readByteArray()
        return object : ByteSnapshot {
            override val size: Long = bytes.size.toLong()

            override fun openSource() = Buffer().apply {
                check(!snapshotClosed)
                write(bytes)
            }

            override fun close() {
                snapshotCloseCalls += 1
                if (snapshotCloseCalls > 1) return
                bytes.fill(0)
                snapshotCloseFailure?.let { throw it }
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        if (!ownershipTransferred) {
            buffer.readByteArray().fill(0)
        }
        closeFailure?.let { throw it }
    }
}

internal class RecordingRawSink : RawSink {
    val data = Buffer()
    var flushed = false
        private set
    var closed = false
        private set

    override fun write(source: Buffer, byteCount: Long) {
        data.write(source, byteCount)
    }

    override fun flush() {
        flushed = true
    }

    override fun close() {
        closed = true
    }
}

internal class FakeIoFailure : RuntimeException()

internal class FailingRawSink : RawSink {
    override fun write(source: Buffer, byteCount: Long) = throw FakeIoFailure()

    override fun flush() = Unit

    override fun close() = Unit
}
