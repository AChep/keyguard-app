package com.artemchep.keyguard.provider.nativeaccount.link

import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.provider.keyguard.transport.ClosableKeyguardRelayConnector
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardIceServers
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardRelayConnector
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardRelayQueues
import com.artemchep.keyguard.provider.keyguard.transport.KtorKeyguardRelayQueues
import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

/**
 * An HTTP client that shares nothing with the app's other clients: no connection pool, no
 * dispatcher, no cookies and no cache. It speaks WebSockets. Closing it lets go of its
 * connections.
 *
 * The app's pooled client would let a relay link two native accounts, or an account and
 * linked devices, by a connection kept alive between them.
 */
internal expect fun unsharedHttpClient(json: Json): HttpClient

/**
 * What one link opens of its own: a relay connector, so its rooms get their own WebSocket and
 * relay peer id, and an ICE cache, so its TURN credentials are its own. [close] closes both,
 * and what is under them.
 *
 * The connector also holds a connection to a relay with no room,
 * [KeyguardRelayConnector.hold], whose ticket the requests of [relayQueues] carry; both go
 * over the link's own HTTP client.
 */
class NativeLinkConnection(
    val relayConnector: KeyguardRelayConnector,
    val iceServers: KeyguardIceServers,
    /** The queue slots of each relay; by default, none. */
    val relayQueues: KeyguardRelayQueues = KeyguardRelayQueues.NONE,
    private val onClose: () -> Unit,
) : AutoCloseable {
    override fun close() {
        try {
            onClose()
        } finally {
            iceServers.close()
        }
    }

    /**
     * Closes once the relay connector's sockets wrote what their rooms queued, such as the
     * tail of a sync. The connector bounds that wait; it ends at once as [unlocked] ends, as
     * the vault locks, or as the caller is cancelled. It closes on every way out, and a failed
     * wait is no error.
     */
    suspend fun closeDrained(unlocked: CoroutineScope) {
        val wait = unlocked.launch { runCatchingUnlessCancelled { relayConnector.awaitDrained() } }
        try {
            wait.join()
        } finally {
            wait.cancel()
            close()
        }
    }
}

/** Opens a [NativeLinkConnection] for each link. */
fun interface NativeLinkNetwork {
    /**
     * Opens what the link of the account [accountId], by its local id, uses alone. Its relay
     * connector ends as [unlocked] ends, as the vault locks.
     */
    fun open(
        accountId: String,
        unlocked: Job,
    ): NativeLinkConnection

    companion object {
        /**
         * Each link gets an HTTP client of its own ([unsharedHttpClient]), a relay connector,
         * an ICE cache and the queue slots of the relays over it; closing the link closes
         * the first three.
         */
        fun unshared(json: Json): NativeLinkNetwork = NativeLinkNetwork { _, unlocked ->
            val httpClient = unsharedHttpClient(json)
            val relayConnector = ClosableKeyguardRelayConnector(httpClient, parent = unlocked)
            val relayQueues = KtorKeyguardRelayQueues(httpClient, sha256 = NativeCryptoGenerator()::hashSha256)
            NativeLinkConnection(
                relayConnector = relayConnector,
                iceServers = KeyguardIceServers(httpClient),
                relayQueues = relayQueues,
                onClose = {
                    try {
                        relayConnector.close()
                        // Before the client it shares the engine of: the engine waits for it.
                        relayQueues.close()
                    } finally {
                        httpClient.close()
                    }
                },
            )
        }
    }
}
