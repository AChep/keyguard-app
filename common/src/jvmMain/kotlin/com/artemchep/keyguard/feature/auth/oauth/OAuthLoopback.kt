package com.artemchep.keyguard.feature.auth.oauth

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Browsers resolve it to both loopback addresses; an IP address names just one. */
private const val LOCALHOST = "localhost"

/** Where a loopback receiver listens. */
internal class OAuthLoopbackAddress(
    /**
     * The host of the redirect URI, which browsers send back in the Host
     * header: `localhost`, or a loopback IP address.
     */
    val host: String,
    /** The ports to try, in order; 0 picks any free port. */
    val ports: IntRange,
)

/** None of the ports of an [OAuthLoopbackAddress] is free. */
internal class OAuthLoopbackPortsException : IOException("The loopback callback ports are busy.")

/** What the browser hands back to the receiver of an OAuth redirect. */
internal class OAuthLoopbackCallbacks<T : Any>(
    /** Returns true once the attempt has ended, also elsewhere. */
    val isDone: () -> Boolean,
    /**
     * Reads a callback to the redirect URI, as the URI was registered.
     * Returns null for an unrelated request, which keeps the receiver
     * listening.
     */
    val accept: (callback: String, redirect: String) -> T?,
    /** Ends the attempt, after the browser has its page. */
    val finish: (T) -> Unit,
)

/**
 * Small, bounded, loopback-only HTTP receiver of an OAuth redirect. The
 * attempt's owner bounds it with a timeout.
 *
 * [launch] receives the redirect URI to open the browser with.
 */
internal suspend fun <T : Any> receiveOAuthLoopback(
    address: OAuthLoopbackAddress,
    successText: String,
    callbacks: OAuthLoopbackCallbacks<T>,
    readTimeoutMs: Int = LOOPBACK_READ_TIMEOUT_MS,
    launch: suspend (redirect: String) -> Unit,
) = serveLoopbackAt(
    address = address,
    isDone = callbacks.isDone,
    handler = oauthRedirectHandler(successText, callbacks),
    finish = callbacks.finish,
    readTimeoutMs = readTimeoutMs,
    launch = { redirect -> withContext(Dispatchers.Main) { launch(redirect) } },
)

internal actual suspend fun <T : Any> serveLoopback(
    isDone: () -> Boolean,
    handler: LoopbackHandler<T>,
    finish: (T) -> Unit,
    launch: suspend (origin: String) -> Unit,
) = serveLoopbackAt(
    address = OAuthLoopbackAddress(host = LOOPBACK_IPV4, ports = 0..0),
    isDone = isDone,
    handler = handler,
    finish = finish,
    launch = launch,
)

/**
 * Accepts a callback to the redirect URI: browsers send its empty path as
 * '/', and the callback keeps the URI as it was registered.
 */
private fun <T : Any> oauthRedirectHandler(
    successText: String,
    callbacks: OAuthLoopbackCallbacks<T>,
) = LoopbackHandler { request, origin ->
    val accepted = request
        ?.takeIf { it.method == "GET" && it.target.startsWith("/?") && it.isFor(origin) }
        ?.let { callbacks.accept(origin + it.target.removePrefix("/"), origin) }
    if (accepted != null) {
        val response = LoopbackHttpResponse(status = 200, body = successText.encodeToByteArray())
        LoopbackExchange(response, accepted)
    } else {
        LoopbackExchange(LoopbackHttpResponse(status = 400))
    }
}

private suspend fun <T : Any> serveLoopbackAt(
    address: OAuthLoopbackAddress,
    isDone: () -> Boolean,
    handler: LoopbackHandler<T>,
    finish: (T) -> Unit,
    readTimeoutMs: Int = LOOPBACK_READ_TIMEOUT_MS,
    launch: suspend (origin: String) -> Unit,
) = withContext(Dispatchers.IO) {
    val servers = bindListeners(address)
    try {
        val origin = "http://${address.host}:${servers.first().localPort}"
        launch(origin)
        acceptRequests(servers, isDone) { socket ->
            respond(socket, origin, handler, finish, readTimeoutMs)
        }
    } finally {
        servers.forEach(ServerSocket::close)
    }
}

private suspend fun acceptRequests(
    servers: List<ServerSocket>,
    isDone: () -> Boolean,
    respond: (Socket) -> Unit,
) = coroutineScope {
    servers.forEach { server ->
        launch {
            while (!isDone()) {
                currentCoroutineContext().ensureActive()
                val connection = try {
                    server.accept()
                } catch (_: SocketTimeoutException) {
                    continue
                }
                connection.use { socket ->
                    try {
                        respond(socket)
                    } catch (_: IOException) {
                        // A broken or unrelated local request must not consume the attempt.
                    }
                }
            }
        }
    }
}

/**
 * Holding the port on each of the addresses stops another app from
 * receiving the callback: browsers resolve localhost to both loopback
 * addresses and use the first one that accepts.
 */
private fun bindListeners(address: OAuthLoopbackAddress): List<ServerSocket> {
    val addresses = if (address.host == LOCALHOST) {
        loopbackAddresses()
    } else {
        listOf(InetAddress.getByName(address.host))
    }
    return address.ports.firstNotNullOfOrNull { port ->
        val servers = mutableListOf<ServerSocket>()
        try {
            addresses.forEach { inetAddress ->
                // Port 0 picks a free port; the other addresses then hold the same one.
                val boundPort = servers.firstOrNull()?.localPort ?: port
                servers += bindListener(inetAddress, boundPort)
            }
            servers
        } catch (_: IOException) {
            servers.forEach(ServerSocket::close)
            null
        }
    } ?: throw OAuthLoopbackPortsException()
}

/** Without an IPv6 loopback, browsers fall back to 127.0.0.1 and no app can listen on ::1. */
private fun loopbackAddresses(): List<InetAddress> {
    val ipv4 = InetAddress.getByName(LOOPBACK_IPV4)
    val ipv6 = InetAddress.getByName("::1")
    val hasIpv6 = try {
        ServerSocket().use { it.bind(InetSocketAddress(ipv6, 0)) }
        true
    } catch (_: IOException) {
        false
    }
    return listOfNotNull(ipv4, ipv6.takeIf { hasIpv6 })
}

private fun bindListener(address: InetAddress, port: Int): ServerSocket {
    val socket = ServerSocket()
    try {
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(address, port))
        socket.soTimeout = LOOPBACK_ACCEPT_TIMEOUT_MS
    } catch (e: IOException) {
        socket.close()
        throw e
    }
    return socket
}

/**
 * Reads the request header within one deadline: a client that sends it byte
 * by byte must not hold the listener, or delay its cancellation.
 */
private fun readHeader(socket: Socket, readTimeoutMs: Int): String {
    val deadline = TimeSource.Monotonic.markNow() + readTimeoutMs.milliseconds
    val input = socket.getInputStream().buffered()
    val header = StringBuilder()
    while (header.length < LOOPBACK_MAX_HEADER_SIZE && !header.endsWith("\r\n\r\n")) {
        if (deadline.hasPassedNow()) throw SocketTimeoutException()
        // A zero timeout would wait forever.
        socket.soTimeout = (-deadline.elapsedNow()).inWholeMilliseconds.toInt().coerceAtLeast(1)
        val byte = input.read()
        if (byte < 0) break
        header.append(byte.toChar())
    }
    return header.toString()
}

private fun <T : Any> respond(
    socket: Socket,
    origin: String,
    handler: LoopbackHandler<T>,
    finish: (T) -> Unit,
    readTimeoutMs: Int,
) {
    val exchange = handler.handle(parseLoopbackRequest(readHeader(socket, readTimeoutMs)), origin)
    socket.getOutputStream().apply {
        write(exchange.response.encode())
        flush()
    }
    // The browser has its page before the attempt ends and the receiver closes.
    exchange.result?.let(finish)
}
