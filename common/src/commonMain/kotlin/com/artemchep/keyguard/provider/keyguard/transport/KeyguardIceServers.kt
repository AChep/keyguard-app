package com.artemchep.keyguard.provider.keyguard.transport

import io.ktor.client.HttpClient
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * The [IceServersProvider] of each relay, kept for the life of the app so that every
 * session and enrollment with the same relay shares its cached credentials.
 *
 * An owner that must share nothing with the others, such as one native account, makes one
 * of its own and [closes][close] it when it is done; the app's own is never closed.
 */
class KeyguardIceServers(
    private val httpClient: HttpClient,
) : AutoCloseable {
    private data class Key(
        val iceServersUrl: String,
        val token: String?,
        /** Whether a request may carry a ticket, see [RelayEndpoint.iceServersAtRelay]. */
        val atRelay: Boolean,
    )

    private val lock = SynchronizedObject()

    private val providers = mutableMapOf<Key, IceServersProvider>()

    private var closed = false

    /**
     * Returns the provider of the ICE servers of [endpoint].
     *
     * @throws IllegalStateException once [close]d.
     */
    fun get(endpoint: RelayEndpoint): IceServersProvider = synchronized(lock) {
        check(!closed) { "The ICE servers are closed" }
        val key = Key(
            iceServersUrl = endpoint.iceServersUrl,
            token = endpoint.iceToken,
            atRelay = endpoint.iceServersAtRelay,
        )
        providers.getOrPut(key) {
            IceServersProvider(
                httpClient = httpClient,
                endpoint = endpoint,
            )
        }
    }

    /**
     * Forgets the credentials of every provider it handed out, which fetch nothing more and
     * hand out no servers from then on; a later [get] throws.
     */
    override fun close() {
        val closing = synchronized(lock) {
            closed = true
            providers.values.toList().also { providers.clear() }
        }
        closing.forEach(IceServersProvider::close)
    }
}
