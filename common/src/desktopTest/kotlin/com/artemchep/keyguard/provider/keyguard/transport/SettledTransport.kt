package com.artemchep.keyguard.provider.keyguard.transport

import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import com.artemchep.keyguard.feature.p2psync.transport.ConnectRole
import com.artemchep.keyguard.feature.p2psync.transport.PathReportingStream
import com.artemchep.keyguard.feature.p2psync.transport.Transport
import com.artemchep.keyguard.feature.p2psync.transport.TransportKind
import com.artemchep.keyguard.feature.p2psync.transport.TransportPath
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * TEST ONLY: relay forwarding that passes for a WebRTC connection settled on [path]: it takes
 * ICE servers, as WebRTC does, and each stream reports the path of its own connection. The
 * room hears of [roomPath], as it would of the last connection to the peer, which need not be
 * the one a session runs on. Counts the [connections] it opened.
 */
internal class SettledTransport(
    private val context: KeyguardTransportContext,
    private val path: TransportPath,
    private val connections: AtomicInteger,
    private val roomPath: TransportPath = path,
    /** Where given, the first close of each stream fails, once it closed, and is counted here. */
    private val failedCloses: AtomicInteger? = null,
    /** Where given, the streams take no more writes while it is on. */
    private val stalledWrites: StalledWrites? = null,
) : Transport {
    override val kind: TransportKind get() = TransportKind.WEBRTC

    override suspend fun connect(peerId: String, role: ConnectRole): ByteStream {
        context.session.iceServers()
        val stream = context.relayForward.connect(peerId, role)
        context.session.onSelectedPath(peerId, roomPath)
        connections.incrementAndGet()
        return SettledStream(stream, path, failedCloses, stalledWrites)
    }
}

/**
 * TEST ONLY: while [on], the streams of a [SettledTransport] take no more writes, as on a link
 * that stopped draining: a write waits until its stream closes, and then fails, as on a WebRTC
 * data channel.
 */
internal class StalledWrites {
    val on = AtomicBoolean(false)

    /** The writes that waited until their stream closed, and failed. */
    val failed = AtomicInteger()
}

/** TEST ONLY: [inner], on a connection settled on [settled], see [SettledTransport]. */
private class SettledStream(
    private val inner: ByteStream,
    settled: TransportPath,
    private val failedCloses: AtomicInteger?,
    private val stalledWrites: StalledWrites?,
) : PathReportingStream {
    private val failed = AtomicBoolean(false)
    private val closed = CompletableDeferred<Unit>()

    override val path: StateFlow<TransportPath?> = MutableStateFlow(settled)

    override suspend fun read(): ByteArray? = inner.read()

    override suspend fun write(bytes: ByteArray) = inner.write(bytes)

    override suspend fun awaitWritable() {
        if (stalledWrites != null && stalledWrites.on.get()) {
            closed.await()
            stalledWrites.failed.incrementAndGet()
            throw TransportException("The connection closed")
        }
        inner.awaitWritable()
    }

    override suspend fun close() {
        closed.complete(Unit)
        inner.close()
        if (failedCloses != null && failed.compareAndSet(false, true)) {
            failedCloses.incrementAndGet()
            throw TransportException("The connection failed to close")
        }
    }
}

/** TEST ONLY: ICE servers with TURN credentials of [ttlSeconds]. */
internal fun turnIceServers(ttlSeconds: Int): KeyguardIceServers {
    val body = """
        {
          "iceServers": [{ "urls": ["turn:turn.test:3478"], "username": "u", "credential": "c" }],
          "ttlSeconds": $ttlSeconds
        }
    """.trimIndent()
    val client = HttpClient(
        MockEngine {
            respond(body, headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
        },
    )
    return KeyguardIceServers(client)
}
