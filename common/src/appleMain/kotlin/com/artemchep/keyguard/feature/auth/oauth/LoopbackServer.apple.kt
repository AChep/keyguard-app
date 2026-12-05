@file:OptIn(ExperimentalForeignApi::class)

package com.artemchep.keyguard.feature.auth.oauth

import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import platform.posix.AF_INET
import platform.posix.EINTR
import platform.posix.POLLIN
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_NOSIGPIPE
import platform.posix.SO_SNDTIMEO
import platform.posix.accept
import platform.posix.bind
import platform.posix.errno
import platform.posix.getsockname
import platform.posix.listen
import platform.posix.poll
import platform.posix.pollfd
import platform.posix.recv
import platform.posix.send
import platform.posix.setsockopt
import platform.posix.sockaddr
import platform.posix.socket
import platform.posix.socklen_tVar
import platform.posix.timeval
import platform.posix.close as closeDescriptor

/** The size of a `sockaddr_in`. */
private const val SOCKADDR_IN_SIZE = 16

/** Where the port of a `sockaddr_in` starts: after its length and family. */
private const val SOCKADDR_IN_PORT_OFFSET = 2

private const val LISTEN_BACKLOG = 16

/** A request or a response that failed; it must not end the attempt. */
private class LoopbackIoException(message: String) : Exception(message)

internal actual suspend fun <T : Any> serveLoopback(
    isDone: () -> Boolean,
    handler: LoopbackHandler<T>,
    finish: (T) -> Unit,
    launch: suspend (origin: String) -> Unit,
) = withContext(Dispatchers.IO) {
    val listener = bindLoopbackListener()
    try {
        val origin = "http://$LOOPBACK_IPV4:${localPort(listener)}"
        launch(origin)
        while (!isDone()) {
            currentCoroutineContext().ensureActive()
            val connection = acceptWithin(listener) ?: continue
            try {
                respond(connection, origin, handler, finish)
            } catch (_: LoopbackIoException) {
                // A broken or unrelated local request must not consume the attempt.
            } finally {
                closeDescriptor(connection)
            }
        }
    } finally {
        closeDescriptor(listener)
    }
}

/** Listens on 127.0.0.1 at a free port. */
private fun bindLoopbackListener(): Int {
    val fd = socket(AF_INET, SOCK_STREAM, 0)
    if (fd < 0) throw LoopbackIoException("Could not create the loopback socket.")
    // A sockaddr_in as bytes: its length, the family, port 0 and 127.0.0.1,
    // both in network order.
    val address = ByteArray(SOCKADDR_IN_SIZE).also {
        it[0] = SOCKADDR_IN_SIZE.toByte()
        it[1] = AF_INET.toByte()
        it[4] = 127
        it[7] = 1
    }
    val bound = address.usePinned { bind(fd, it.addressOf(0).reinterpret<sockaddr>(), address.size.convert()) } == 0
    if (!bound || listen(fd, LISTEN_BACKLOG) != 0) {
        closeDescriptor(fd)
        throw LoopbackIoException("Could not listen on the loopback address.")
    }
    return fd
}

private fun localPort(fd: Int): Int = memScoped {
    val address = ByteArray(SOCKADDR_IN_SIZE)
    val length = alloc<socklen_tVar> { value = SOCKADDR_IN_SIZE.convert() }
    val result = address.usePinned { getsockname(fd, it.addressOf(0).reinterpret<sockaddr>(), length.ptr) }
    if (result != 0) throw LoopbackIoException("Could not read the loopback port.")
    // The port of a sockaddr_in follows its length and family, in network order.
    val high = address[SOCKADDR_IN_PORT_OFFSET].toUByte().toInt()
    val low = address[SOCKADDR_IN_PORT_OFFSET + 1].toUByte().toInt()
    (high shl Byte.SIZE_BITS) or low
}

/** Waits a short while for a connection, so that the caller can check for cancellation. */
private fun acceptWithin(listener: Int): Int? {
    if (!awaitReadable(listener, LOOPBACK_ACCEPT_TIMEOUT_MS)) return null
    // Fails when the client has gone away in the meantime.
    val connection = accept(listener, null, null)
    return when {
        connection < 0 -> null
        configureConnection(connection) -> connection
        else -> {
            closeDescriptor(connection)
            null
        }
    }
}

private fun awaitReadable(fd: Int, timeoutMs: Int): Boolean = memScoped {
    val entry = alloc<pollfd> {
        this.fd = fd
        events = POLLIN.convert()
    }
    poll(entry.ptr, 1.convert(), timeoutMs) > 0
}

/**
 * A write to a closed peer fails with EPIPE instead of a signal that ends
 * the app, and a peer that does not read can not hold the server.
 */
private fun configureConnection(fd: Int): Boolean = memScoped {
    val enabled = alloc<IntVar> { value = 1 }
    val timeout = alloc<timeval> {
        tv_sec = (LOOPBACK_READ_TIMEOUT_MS / 1000).convert()
        tv_usec = 0
    }
    setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, enabled.ptr, sizeOf<IntVar>().convert()) == 0 &&
        setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, timeout.ptr, sizeOf<timeval>().convert()) == 0
}

/**
 * Reads the request header within one deadline: a client that sends it byte
 * by byte must not hold the server, or delay its cancellation.
 */
private fun readHeader(fd: Int): String {
    val deadline = TimeSource.Monotonic.markNow() + LOOPBACK_READ_TIMEOUT_MS.milliseconds
    val buffer = ByteArray(LOOPBACK_MAX_HEADER_SIZE)
    var size = 0
    var end = -1
    var closed = false
    while (!closed && end < 0 && size < buffer.size) {
        val remaining = (-deadline.elapsedNow()).inWholeMilliseconds.toInt()
        if (remaining <= 0 || !awaitReadable(fd, remaining)) {
            throw LoopbackIoException("The request header timed out.")
        }
        val count = buffer.usePinned { recv(fd, it.addressOf(size), (buffer.size - size).convert(), 0) }
        if (count > 0L) {
            val from = (size - HEADER_END.size + 1).coerceAtLeast(0)
            size += count.toInt()
            end = buffer.indexOfHeaderEnd(from, size)
        } else if (count == 0L || errno != EINTR) {
            // The end of the stream, or an error: the request is incomplete.
            closed = true
        }
    }
    val headerSize = if (end >= 0) end + HEADER_END.size else size
    return buffer.toLoopbackHeader(headerSize)
}

private val HEADER_END = "\r\n\r\n".encodeToByteArray()

private fun ByteArray.indexOfHeaderEnd(from: Int, until: Int): Int =
    (from..until - HEADER_END.size).firstOrNull { start ->
        HEADER_END.indices.all { this[start + it] == HEADER_END[it] }
    } ?: -1

private fun sendAll(fd: Int, bytes: ByteArray) {
    var offset = 0
    while (offset < bytes.size) {
        val count = bytes.usePinned { send(fd, it.addressOf(offset), (bytes.size - offset).convert(), 0) }
        when {
            count > 0L -> offset += count.toInt()
            count < 0L && errno == EINTR -> continue
            else -> throw LoopbackIoException("Could not send the response.")
        }
    }
}

private fun <T : Any> respond(
    fd: Int,
    origin: String,
    handler: LoopbackHandler<T>,
    finish: (T) -> Unit,
) {
    val exchange = handler.handle(parseLoopbackRequest(readHeader(fd)), origin)
    sendAll(fd, exchange.response.encode())
    // The browser has its page before the attempt ends and the server closes.
    exchange.result?.let(finish)
}
