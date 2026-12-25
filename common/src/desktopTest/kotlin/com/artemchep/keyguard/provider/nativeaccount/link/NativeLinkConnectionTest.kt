package com.artemchep.keyguard.provider.nativeaccount.link

import com.artemchep.keyguard.provider.keyguard.transport.KeyguardIceServers
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardRelayConnection
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardRelayConnector
import com.artemchep.keyguard.provider.keyguard.transport.RelayEndpoint
import com.artemchep.keyguard.provider.keyguard.transport.RelayRoom
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The end of a link's connection: it closes on every way out of the wait for its sockets, and reports nothing. */
class NativeLinkConnectionTest {
    @Test
    fun `a connector whose wait for its sockets fails closes the connection, and nothing is reported`() = runBlocking {
        val reported = Collections.synchronizedList(mutableListOf<Throwable>())
        val handler = CoroutineExceptionHandler { _, e -> reported += e }
        val unlocked = CoroutineScope(SupervisorJob() + Dispatchers.Default + handler)
        val closed = CompletableDeferred<Unit>()
        val connection = connection(drain = { error("The wait failed.") }, onClose = { closed.complete(Unit) })
        try {
            connection.closeDrained(unlocked)
            assertTrue(closed.isCompleted, "The connection did not close.")
            assertEquals(emptyList(), reported.toList())
        } finally {
            unlocked.cancel()
        }
    }

    @Test
    fun `a caller cancelled while the sockets drain still closes the connection, and leaves no wait behind`() =
        runBlocking {
            val unlocked = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val waiting = CompletableDeferred<Unit>()
            val waitEnded = CompletableDeferred<Unit>()
            val closed = CompletableDeferred<Unit>()
            val connection = connection(
                drain = {
                    waiting.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        waitEnded.complete(Unit)
                    }
                },
                onClose = { closed.complete(Unit) },
            )
            try {
                val caller = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                    connection.closeDrained(unlocked)
                }
                waiting.await()
                caller.cancelAndJoin()
                assertTrue(closed.isCompleted, "The connection did not close.")
                // The vault is still unlocked: the wait ends with its caller.
                assertNotNull(withTimeoutOrNull(WAIT_END_MS) { waitEnded.await() }, "The wait outlived its caller.")
            } finally {
                unlocked.cancel()
            }
        }

    /** A connection whose connector waits for its sockets by [drain]. */
    private fun connection(
        drain: suspend () -> Unit,
        onClose: () -> Unit,
    ) = NativeLinkConnection(
        relayConnector = object : KeyguardRelayConnector {
            override fun open(
                endpoint: RelayEndpoint,
                room: RelayRoom,
            ): KeyguardRelayConnection = error("No rooms.")

            override suspend fun awaitDrained() = drain()
        },
        iceServers = KeyguardIceServers(httpClient),
        onClose = onClose,
    )

    private companion object {
        val httpClient = HttpClient(MockEngine { respondError(HttpStatusCode.NotFound) })

        /** Ample time for a cancelled wait to end. */
        const val WAIT_END_MS = 1_000L
    }
}
