package com.artemchep.keyguard.provider.keyguard.transport

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.WebSockets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * A relay connection over a real WebSocket, the app's ktor client on OkHttp against a local
 * server: a WebSocket that no room keeps any more hands the relay every frame its rooms
 * queued, in order, then its close, and ends once the relay answered it.
 */
class KtorRelayDialerTest {
    @Test
    fun `a WebSocket that no room keeps hands the relay every queued frame, then its close`() = runBlocking {
        MockWebServer().use { server ->
            val relay = RecordingRelay()
            server.enqueue(MockResponse.Builder().webSocketUpgrade(relay).build())
            server.start()
            val httpClient = HttpClient(OkHttp) { install(WebSockets) }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val endpoint = RelayEndpoint(server.url("/").toString())
                val dialer = WatchedDialer(KtorRelayDialer(httpClient, endpoint))
                val hub = RelayHub(dialer = dialer, scope = scope)
                val connection = hub.open(ROOM)
                val run = scope.launch { connection.run() }
                withTimeout(TIMEOUT) { connection.client.state.filterIsInstance<RelayState.Joined>().first() }
                // Past the burst of the pace: the last frames wait in the outbox as the room stops.
                repeat(FRAMES) { i -> connection.client.forward(PEER, ByteArray(FRAME_BYTES) { i.toByte() }) }
                val releasedAt = TimeSource.Monotonic.markNow()
                run.cancel()

                val code = withTimeout(TIMEOUT) { relay.closed.await() }
                // The frames that arrived before the close, in order, and the close code.
                assertEquals(List(FRAMES) { it } to NORMAL_CLOSURE, relay.framesAtClose to code)
                // The relay holds its answer: the WebSocket waits for it.
                val drained = scope.async { hub.awaitDrained() }
                delay(HOLD_MS)
                assertTrue(drained.isActive, "The WebSocket ended before the relay answered its close.")
                relay.answer()
                withTimeout(TIMEOUT) { drained.await() }
                // The relay's answer ended the dial, not the drain bound: that would cancel it.
                val drainedIn = releasedAt.elapsedNow()
                assertFalse(dialer.cancelled.isCompleted, "The drain bound cut the WebSocket.")
                assertTrue(dialer.returned.isCompleted, "The dial did not return.")
                val bound = RelayHub.DRAIN_TIMEOUT_MS.milliseconds
                assertTrue(drainedIn < bound, "The WebSocket ended $drainedIn after the release.")
            } finally {
                scope.cancel()
                httpClient.close()
            }
        }
    }

    /** The dials of [inner], and how they ended: each returned, or was cancelled. */
    private class WatchedDialer(private val inner: RelayDialer) : RelayDialer {
        val returned = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()

        override suspend fun dial(session: suspend (RelayWire) -> RelayError?): RelayError? = try {
            inner.dial(session).also { returned.complete(Unit) }
        } catch (e: CancellationException) {
            cancelled.complete(Unit)
            throw e
        }
    }

    /**
     * A relay that welcomes the connection, lets it join any room, and records the number of each
     * of its frames until its close, which it answers once told to.
     */
    private class RecordingRelay : WebSocketListener() {
        private val frames = Collections.synchronizedList(mutableListOf<Int>())

        /** The close code of the connection, once its close arrived. */
        val closed = CompletableDeferred<Int>()

        @Volatile
        var framesAtClose: List<Int> = emptyList()
            private set

        @Volatile
        private var answer: () -> Unit = {}

        override fun onOpen(
            webSocket: WebSocket,
            response: Response,
        ) {
            webSocket.send("""{"t":"welcome","v":1,"peer":"$SELF","features":["room-forward"],"limits":{}}""")
        }

        override fun onMessage(
            webSocket: WebSocket,
            text: String,
        ) {
            if (""""t":"join"""" in text) webSocket.send("""{"t":"joined","room":"$ROOM","peers":["$PEER"]}""")
        }

        override fun onMessage(
            webSocket: WebSocket,
            bytes: ByteString,
        ) {
            // The payload follows the header of a forwarded frame; each byte of it is its number.
            frames += bytes[RelayCodec.FORWARD_HEADER_SIZE].toInt()
        }

        override fun onClosing(
            webSocket: WebSocket,
            code: Int,
            reason: String,
        ) {
            framesAtClose = synchronized(frames) { frames.toList() }
            answer = { webSocket.close(code, null) }
            closed.complete(code)
        }

        override fun onFailure(
            webSocket: WebSocket,
            t: Throwable,
            response: Response?,
        ) {
            framesAtClose = synchronized(frames) { frames.toList() }
            closed.completeExceptionally(t)
        }

        /** Answers the close of the connection. */
        fun answer() = answer.invoke()
    }

    private companion object {
        val ROOM = "5a".repeat(RelayCodec.ROOM_ID_BYTES)
        val SELF = "6b".repeat(16)
        val PEER = "7c".repeat(16)

        /** Past the burst of the default pace, 20 frames, then 40 a second. */
        const val FRAMES = 40
        const val FRAME_BYTES = 1_000
        const val NORMAL_CLOSURE = 1_000
        const val TIMEOUT = 10_000L

        /** How long the relay holds its answer to the close: well within the drain bound. */
        const val HOLD_MS = 300L
    }
}
