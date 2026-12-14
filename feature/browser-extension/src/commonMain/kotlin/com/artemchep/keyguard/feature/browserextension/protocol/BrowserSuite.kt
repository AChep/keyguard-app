package com.artemchep.keyguard.feature.browserextension.protocol

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/** Suites can reuse a verified pin only when they authenticate the same keys. */
enum class BrowserIdentityProfile(val wireName: String) {
    X25519("x25519"),
    X25519_ML_DSA_87("x25519_ml_dsa_87"),
    ;

    val requiresSigningPin: Boolean get() = when (this) {
        X25519 -> false
        X25519_ML_DSA_87 -> true
    }
}

/** An opaque wire ID, its security guarantees and its Noise domain separator. */
data class BrowserSuite(
    val id: Int,
    val generation: Int,
    val prefix: String,
    val pattern: Int,
    val identity: BrowserIdentityProfile,
) {
    fun prologue(origin: String, binding: ByteArray = byteArrayOf()): ByteArray =
        prefix.encodeToByteArray() + binding + origin.encodeToByteArray()

    companion object {
        val XX = BrowserSuite(3, 1, "keyguard-browser/v1\n", pattern = 3, identity = BrowserIdentityProfile.X25519)
        // Browser ID 5 is reserved. Native Noise pattern 5 remains the key exchange of suite 6.
        val SIGNED = BrowserSuite(
            6, 3, "keyguard-browser/v3\n", pattern = 5, identity = BrowserIdentityProfile.X25519_ML_DSA_87,
        )

        val enabled = BrowserSuites(listOf(SIGNED, XX))
        // Development builds stored generation 2 before signed identities were added.
        const val RETIRED_GENERATION = 2
        // Keep the identity of retired generations readable independently of the enabled list.
        val storedProfiles = mapOf(
            XX.generation to XX.identity,
            RETIRED_GENERATION to BrowserIdentityProfile.X25519,
            SIGNED.generation to SIGNED.identity,
        ) + enabled.profiles
    }
}

/** Highest generation first. Both peers break ties in the extension's bound offer order. */
class BrowserSuites(suites: List<BrowserSuite>) {
    private val preference = suites.sortedByDescending { it.generation }
    val ids = preference.map { it.id }
    internal val profiles = suites.associate { it.generation to it.identity }

    init {
        require(validOffer(ids))
        require(suites.all { profiles[it.generation] == it.identity })
    }

    fun select(offered: List<Int>, minimum: Int): BrowserSuite? =
        offered.mapNotNull { id -> preference.find { it.id == id && it.generation >= minimum } }
            .maxByOrNull { it.generation }

    /** A direct selection or the exact two offers and choice bound into an upgrade handshake. */
    fun parse(frame: ByteArray): BrowserSelection? = when {
        frame.size == 1 -> preference.find { it.id == frame[0].toUByte().toInt() }?.let { BrowserSelection(this, it) }
        frame.size in MIN_FRAME..MAX_FRAME && frame[0] == 0.toByte() -> parseUpgrade(frame)
        else -> null
    }

    private fun parseUpgrade(frame: ByteArray): BrowserSelection? {
        val bytes = frame.map { it.toUByte().toInt() }
        val end = 3 + bytes[2]
        if (end >= bytes.size || end + 1 + bytes[end] != bytes.size) return null
        val offer = bytes.subList(3, end)
        return select(offer, BrowserSuite.XX.generation)
            ?.takeIf { validOffer(offer) && bytes.drop(end + 1) == ids && it.id == bytes[1] }
            ?.let { BrowserSelection(this, it, offer, frame) }
    }

    companion object {
        const val MAX_SUITES = 16
        private const val MIN_FRAME = 6
        private const val MAX_FRAME = 4 + 2 * MAX_SUITES
        private const val MAX_ID = 255

        fun validOffer(offer: List<Int>): Boolean =
            offer.size in 1..MAX_SUITES && offer.all { it in 1..MAX_ID } && offer.distinct().size == offer.size
    }
}

class BrowserSelection internal constructor(
    private val suites: BrowserSuites,
    val suite: BrowserSuite,
    val offer: List<Int>? = null,
    val binding: ByteArray = byteArrayOf(),
) {
    val localOffer: List<Int> get() = suites.ids

    fun negotiate(request: BrowserRequestEnvelope, signedOffer: List<Int>? = null): BrowserAgreement {
        val hello = request.decode<HelloRequest>()
        if (suite.identity.requiresSigningPin && (signedOffer == null || signedOffer != hello.supportedSuites)) {
            throw BrowserRequestException(BrowserError.INVALID_REQUEST)
        }
        val version = BrowserProtocol.negotiate(hello.protocol)
            ?: throw BrowserRequestException(BrowserError.NOT_SUPPORTED)
        val chosen = choose(request, hello)
        return BrowserAgreement(
            version = version,
            capabilities = hello.capabilities.mapNotNull(BrowserCapability::of).toSet(),
            discovery = chosen != suite,
            supported = hello.supportedSuites?.let { suites.ids },
            selected = hello.supportedSuites?.let { chosen.id },
        )
    }

    /** A reconnect repeats the exact extension offer from the bound handshake. */
    private fun choose(request: BrowserRequestEnvelope, hello: HelloRequest): BrowserSuite {
        val offered = hello.supportedSuites
        val chosen = when {
            offer != null && offer != offered -> null
            offered == null && "supported_suites" !in request.body -> suite.takeIf { it == BrowserSuite.XX }
            offered == null || !BrowserSuites.validOffer(offered) || suite.id !in offered -> null
            request.body["supported_suites"] != JsonArray(offered.map { JsonPrimitive(it) }) -> null
            else -> suites.select(offered, suite.generation)
        }
        return chosen ?: throw BrowserRequestException(BrowserError.INVALID_REQUEST)
    }
}

class BrowserAgreement internal constructor(
    private val version: Int,
    val capabilities: Set<BrowserCapability>,
    val discovery: Boolean,
    private val supported: List<Int>?,
    private val selected: Int?,
) {
    fun response(paired: Boolean, vault: BrowserVaultState) = HelloResponse(
        protocol = version,
        capabilities = capabilities.map { it.wireName },
        paired = paired,
        vault = vault,
        supportedSuites = supported,
        selectedSuite = selected,
    )
}
