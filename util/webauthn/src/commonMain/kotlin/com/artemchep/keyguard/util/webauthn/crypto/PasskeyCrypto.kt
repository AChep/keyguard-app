package com.artemchep.keyguard.util.webauthn.crypto

enum class PasskeySignatureAlgorithm(
    val coseValue: Int,
    val coseName: String,
) {
    ES256(coseValue = -7, coseName = "ES256"),
    ES384(coseValue = -35, coseName = "ES384"),
    ES512(coseValue = -36, coseName = "ES512"),
    ML_DSA_44(coseValue = -48, coseName = "ML-DSA-44"),
    ML_DSA_65(coseValue = -49, coseName = "ML-DSA-65"),
    ML_DSA_87(coseValue = -50, coseName = "ML-DSA-87"),
    EDDSA(coseValue = -8, coseName = "EdDSA"),
    RS256(coseValue = -257, coseName = "RS256"),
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
    ),
    EC_P521(
        keyAlgorithm = "ECDSA",
        keyCurve = "P-521",
        signatureAlgorithm = PasskeySignatureAlgorithm.ES512,
    ),
    ML_DSA_44("ML-DSA-44", "", PasskeySignatureAlgorithm.ML_DSA_44),
    ML_DSA_65("ML-DSA-65", "", PasskeySignatureAlgorithm.ML_DSA_65),
    ML_DSA_87("ML-DSA-87", "", PasskeySignatureAlgorithm.ML_DSA_87),
    ED25519("EdDSA", "Ed25519", PasskeySignatureAlgorithm.EDDSA),

    /** A modulus of 2048 or 3072 bits, 2048 for a new key. The WebCrypto name, as RSA keys sign in other ways too. */
    RSA("RSASSA-PKCS1-v1_5", "", PasskeySignatureAlgorithm.RS256);

    companion object {
        fun fromStored(keyAlgorithm: String, keyCurve: String): PasskeyKeyProfile? =
            entries.firstOrNull { it.keyAlgorithm == keyAlgorithm && it.keyCurve == keyCurve }

        /** Legacy ECDSA records may omit the curve, which then means P-256. */
        fun legacyKeyCurve(keyAlgorithm: String, keyCurve: String): String =
            if (keyCurve.isEmpty() && keyAlgorithm == EC_P256.keyAlgorithm) EC_P256.keyCurve else keyCurve
    }
}

sealed interface PasskeyPublicKey {
    val profile: PasskeyKeyProfile
    val spki: ByteArray

    sealed interface Ec : PasskeyPublicKey {
        val x: ByteArray
        val y: ByteArray
    }

    data class MlDsa(
        override val profile: PasskeyKeyProfile,
        val raw: ByteArray,
        override val spki: ByteArray,
    ) : PasskeyPublicKey {
        init {
            require(
                profile == PasskeyKeyProfile.ML_DSA_44 ||
                    profile == PasskeyKeyProfile.ML_DSA_65 ||
                    profile == PasskeyKeyProfile.ML_DSA_87,
            )
        }
    }

    data class Ed25519(
        val raw: ByteArray,
        override val spki: ByteArray,
    ) : PasskeyPublicKey {
        override val profile = PasskeyKeyProfile.ED25519
    }

    /** The [modulus] and the [exponent] are big-endian, without leading zeros. */
    data class Rsa(
        val modulus: ByteArray,
        val exponent: ByteArray,
        override val spki: ByteArray,
    ) : PasskeyPublicKey {
        override val profile = PasskeyKeyProfile.RSA
    }

    data class EcP256(
        override val x: ByteArray,
        override val y: ByteArray,
        override val spki: ByteArray,
    ) : Ec {
        override val profile = PasskeyKeyProfile.EC_P256
    }

    data class EcP384(
        override val x: ByteArray,
        override val y: ByteArray,
        override val spki: ByteArray,
    ) : Ec {
        override val profile = PasskeyKeyProfile.EC_P384
    }

    data class EcP521(
        override val x: ByteArray,
        override val y: ByteArray,
        override val spki: ByteArray,
    ) : Ec {
        override val profile = PasskeyKeyProfile.EC_P521
    }
}

data class PasskeyKeyMaterial(
    val privateKeyPkcs8: ByteArray,
    val publicKey: PasskeyPublicKey,
) {
    val profile: PasskeyKeyProfile get() = publicKey.profile

    fun clear() {
        privateKeyPkcs8.fill(0)
        when (publicKey) {
            is PasskeyPublicKey.Ec -> {
                publicKey.x.fill(0)
                publicKey.y.fill(0)
            }
            is PasskeyPublicKey.MlDsa -> publicKey.raw.fill(0)
            is PasskeyPublicKey.Ed25519 -> publicKey.raw.fill(0)
            is PasskeyPublicKey.Rsa -> {
                publicKey.modulus.fill(0)
                publicKey.exponent.fill(0)
            }
        }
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
        val signature: ByteArray,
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
