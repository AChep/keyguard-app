package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.feature.browserextension.protocol.BrowserError
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserRequestException
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserSuite
import kotlin.io.encoding.Base64

/** Only the outside store can hold an interrupted enrollment. */
internal sealed interface BrowserSigningPin {
    data object Classical : BrowserSigningPin
    data class Pending(val digest: String) : BrowserSigningPin
    data class Verified(val digest: String) : BrowserSigningPin

    fun acceptsEnrollment(digest: String): Boolean = when (this) {
        Classical -> true
        is Pending -> this.digest == digest
        is Verified -> this.digest == digest
    }

    companion object {
        fun confirmed(pin: String?): BrowserSigningPin = pin?.let(::Verified) ?: Classical
    }
}

/** The two records can differ in their minimum during an upgrade. */
internal data class BrowserPairingIdentity(
    val id: String,
    /** Base64 of the extension's static X25519 key. */
    val publicKey: String,
    val origin: String,
    val minimumSecurityGeneration: Int = BrowserSuite.XX.generation,
    val signing: BrowserSigningPin = BrowserSigningPin.Classical,
) {
    val profile get() = BrowserSuite.storedProfiles.getValue(minimumSecurityGeneration)

    fun matchesKey(key: String, origin: String): Boolean = publicKey == key && this.origin == origin

    fun matchesKey(other: BrowserPairingIdentity): Boolean = matchesKey(other.publicKey, other.origin)

    fun samePeer(other: BrowserPairingIdentity): Boolean = id == other.id && matchesKey(other)

    fun samePairing(other: BrowserPairingIdentity): Boolean = samePeer(other) && signing == other.signing

    fun permits(suite: BrowserSuite): Boolean = suite.generation >= minimumSecurityGeneration

    /** A previously accepted session ends on removal, a raised minimum or a change of pin. */
    fun keepsSession(id: String, suite: BrowserSuite, pin: String?): Boolean =
        this.id == id && permits(suite) && signing == BrowserSigningPin.confirmed(pin)

    /** A different profile or a matching pending pin needs a new comparison. */
    fun canResume(suite: BrowserSuite, pin: String?): Boolean = when {
        !permits(suite) -> throw BrowserRequestException(BrowserError.NOT_SUPPORTED)
        profile != suite.identity -> false
        !suite.identity.requiresSigningPin -> true
        signing == BrowserSigningPin.Classical -> false
        pin == null || !signing.acceptsEnrollment(pin) -> throw BrowserRequestException(BrowserError.SECURITY)
        else -> signing is BrowserSigningPin.Verified
    }

    /** Check the vault's record after matching the peer. A lower minimum can be reconciled. */
    fun confirmationError(session: BrowserPairingIdentity): BrowserError? = when {
        minimumSecurityGeneration > session.minimumSecurityGeneration -> BrowserError.NOT_SUPPORTED
        signing != session.signing -> BrowserError.SECURITY
        else -> null
    }

    /** A replacement of a vault orphan may have stopped after writing its new pending ID. */
    fun acceptsEnrollment(inside: BrowserPairingIdentity?, pin: String): Boolean =
        if (inside != null && inside.id != id) {
            signing == BrowserSigningPin.Pending(pin)
        } else {
            signing.acceptsEnrollment(pin) && inside?.signing?.acceptsEnrollment(pin) != false
        }

    companion object {
        fun session(id: String, key: ByteArray, origin: String, suite: BrowserSuite, pin: String?) =
            BrowserPairingIdentity(id, Base64.encode(key), origin, suite.generation, BrowserSigningPin.confirmed(pin))
    }
}

/** A pairing outside of the vault, and what the vault's record must match. */
internal data class BrowserPairingRecord(
    val pairing: BrowserPairing,
    val identity: BrowserPairingIdentity,
)
