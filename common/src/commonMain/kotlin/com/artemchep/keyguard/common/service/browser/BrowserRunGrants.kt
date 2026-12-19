package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.util.useAndClear
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserError
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserProtocol
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserRequestException
import com.artemchep.keyguard.util.foundation.constantTimeEquals
import kotlin.io.encoding.Base64
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred

/**
 * The run tokens of the paired extensions, README section 8: one per
 * pairing, for the browser's current run. The app keeps only a digest of
 * each token, in memory: a restart of the app, a new token of the pairing,
 * its removal, or turning the integration off ends it. Locking the vault
 * doesn't. App-scoped.
 */
internal class BrowserRunGrants(
    private val cryptoGenerator: CryptoGenerator,
) {
    /**
     * The run token of the pairing [pairingId], bound to the extension's
     * static key and origin. Identifies the approvals of the run, see
     * [BrowserApprovals]: each token starts without any.
     */
    class Grant internal constructor(
        val id: String,
        val pairingId: String,
        internal val publicKey: ByteArray,
        internal val origin: String,
        internal val digest: ByteArray,
    ) {
        /** Existing sessions close when another run replaces this one. */
        val replaced = CompletableDeferred<Unit>()
    }

    private val lock = SynchronizedObject()

    /** An existing connection cannot issue another grant after the integration was turned off. */
    private var currentGeneration = CompletableDeferred<Unit>()
    val generation: Deferred<Unit> get() = synchronized(lock) { currentGeneration }

    /** The grant of each pairing, by pairing id. Guarded by the lock. */
    private val grants = mutableMapOf<String, Grant>()

    /**
     * Creates the run token of the pairing [pairingId] of the extension with
     * [publicKey] at [origin], replacing its earlier one and any other of the
     * same key there. Only after the user approved a prompt with the code of
     * the session.
     *
     * @return The grant, and the token, which only the extension keeps.
     */
    fun mint(
        pairingId: String,
        publicKey: ByteArray,
        origin: String,
        sessionGeneration: Deferred<Unit>,
    ): Pair<Grant, String>? {
        val token = cryptoGenerator.seed(BrowserProtocol.RUN_TOKEN_SIZE)
        val grant = Grant(
            id = cryptoGenerator.uuid(),
            pairingId = pairingId,
            publicKey = publicKey.copyOf(),
            origin = origin,
            digest = digest(token),
        )
        val previous = synchronized(lock) {
            if (currentGeneration !== sessionGeneration) {
                token.fill(0)
                return null
            }
            val previous = grants[pairingId]
            // A different pairing id is removed via the revocation event, which also clears the client pin.
            grants.values.removeAll { it.publicKey.contentEquals(publicKey) && it.origin == origin }
            grants[pairingId] = grant
            previous
        }
        previous?.replaced?.complete(Unit)
        return grant to token.useAndClear { Base64.encode(it) }
    }

    /**
     * The grant of [encoded], if it is the current token of the pairing
     * [pairingId] of the extension with [publicKey] at [origin].
     */
    fun requireGrant(pairingId: String, publicKey: ByteArray, origin: String, encoded: String): Grant {
        val token = try {
            Base64.decode(encoded)
        } catch (_: IllegalArgumentException) {
            throw BrowserRequestException(BrowserError.INVALID_REQUEST)
        }
        return token.useAndClear { find(pairingId, publicKey, origin, it) }
            ?: throw BrowserRequestException(BrowserError.UNAUTHORIZED)
    }

    private fun find(pairingId: String, publicKey: ByteArray, origin: String, token: ByteArray): Grant? {
        val grant = synchronized(lock) { grants[pairingId] }
            .takeIf { token.size == BrowserProtocol.RUN_TOKEN_SIZE }
            ?: return null
        val matches = grant.digest.constantTimeEquals(digest(token)) &&
            grant.publicKey.contentEquals(publicKey) &&
            grant.origin == origin
        return grant.takeIf { matches }
    }

    /** Whether [grant] is still the token of its pairing. */
    fun isCurrent(grant: Grant): Boolean = synchronized(lock) { grants[grant.pairingId] === grant }

    /** Ends the token of the pairing [pairingId], as when the user removes it. */
    fun revoke(pairingId: String) {
        synchronized(lock) { grants.remove(pairingId) }
    }

    /** Ends every token, as when the integration turns off. */
    fun clear() {
        val disabled = synchronized(lock) {
            grants.clear()
            currentGeneration.also { currentGeneration = CompletableDeferred() }
        }
        disabled.complete(Unit)
    }

    private fun digest(token: ByteArray): ByteArray =
        (TOKEN_DOMAIN + token).useAndClear(cryptoGenerator::hashSha256)

    private companion object {
        val TOKEN_DOMAIN = "keyguard-browser-run-token/v1\n".encodeToByteArray()
    }
}
