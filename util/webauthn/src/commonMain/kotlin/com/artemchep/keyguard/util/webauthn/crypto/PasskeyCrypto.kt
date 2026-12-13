package com.artemchep.keyguard.util.webauthn.crypto

enum class PasskeySignatureAlgorithm(
    val coseValue: Int,
) {
    ES256(coseValue = -7),
    ES384(coseValue = -35),
    ;

    companion object {
        fun fromCoseOrNull(coseValue: Int): PasskeySignatureAlgorithm? =
            entries.firstOrNull { it.coseValue == coseValue }
    }
}

enum class PasskeyKeyProfile(
    val keyAlgorithm: String,
    val keyCurve: String,
    val signatureAlgorithm: PasskeySignatureAlgorithm,
) {
    EC_P256(
        keyAlgorithm = "ECDSA",
        keyCurve = "P-256",
        signatureAlgorithm = PasskeySignatureAlgorithm.ES256,
    ),
    EC_P384(
        keyAlgorithm = "ECDSA",
        keyCurve = "P-384",
        signatureAlgorithm = PasskeySignatureAlgorithm.ES384,
    );

    companion object {
        fun fromStored(keyAlgorithm: String, keyCurve: String): PasskeyKeyProfile? =
            entries.firstOrNull { it.keyAlgorithm == keyAlgorithm && it.keyCurve == keyCurve }
    }
}

sealed interface PasskeyPublicKey {
    val profile: PasskeyKeyProfile
    val x: ByteArray
    val y: ByteArray
    val spki: ByteArray

    data class EcP256(
        override val x: ByteArray,
        override val y: ByteArray,
        override val spki: ByteArray,
    ) : PasskeyPublicKey {
        override val profile = PasskeyKeyProfile.EC_P256
    }

    data class EcP384(
        override val x: ByteArray,
        override val y: ByteArray,
        override val spki: ByteArray,
    ) : PasskeyPublicKey {
        override val profile = PasskeyKeyProfile.EC_P384
    }
}

data class PasskeyKeyMaterial(
    val privateKeyPkcs8: ByteArray,
    val publicKey: PasskeyPublicKey,
) {
    val profile: PasskeyKeyProfile get() = publicKey.profile

    fun clear() {
        privateKeyPkcs8.fill(0)
        publicKey.x.fill(0)
        publicKey.y.fill(0)
        publicKey.spki.fill(0)
    }

    override fun toString(): String = "PasskeyKeyMaterial(" +
        "profile=$profile, " +
        "privateKeyPkcs8=<redacted>, " +
        "publicKey=<redacted>" +
        ")"
}

enum class PasskeyKeyError {
    MALFORMED,
    UNSUPPORTED,
    RESOURCE_LIMIT,
}

sealed interface PasskeyKeyInspectionResult {
    data class Success(
        val keyMaterial: PasskeyKeyMaterial,
    ) : PasskeyKeyInspectionResult

    data class Error(
        val reason: PasskeyKeyError,
    ) : PasskeyKeyInspectionResult
}

sealed interface PasskeySignResult {
    data class Success(
        val signatureDer: ByteArray,
    ) : PasskeySignResult

    data class Error(
        val reason: PasskeyKeyError,
    ) : PasskeySignResult
}

interface PasskeyCrypto {
    val supportedAlgorithms: Set<PasskeySignatureAlgorithm>

    /**
     * Returns caller-owned key material. The caller must invoke
     * [PasskeyKeyMaterial.clear] after copying the representations it needs.
     */
    fun generate(
        algorithm: PasskeySignatureAlgorithm,
    ): PasskeyKeyMaterial

    /**
     * Validates and canonicalizes PKCS#8 key material. A successful result is
     * caller-owned and must be cleared after use.
     */
    fun inspect(
        privateKeyPkcs8: ByteArray,
    ): PasskeyKeyInspectionResult

    fun sign(
        algorithm: PasskeySignatureAlgorithm,
        privateKeyPkcs8: ByteArray,
        data: ByteArray,
    ): PasskeySignResult
}
