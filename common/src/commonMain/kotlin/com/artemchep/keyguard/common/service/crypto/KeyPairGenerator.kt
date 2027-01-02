package com.artemchep.keyguard.common.service.crypto

import com.artemchep.keyguard.common.model.KeyPair
import com.artemchep.keyguard.common.model.KeyParameterRawZero

interface KeyPairGenerator {
    enum class RsaLength(
        val size: Int,
    ) {
        B2048(2048),
        B3072(3072),
        B4096(4096);

        companion object {
            inline val default get() = B4096

            fun getOrDefault(
                length: String,
                default: RsaLength = this.default,
            ): RsaLength {
                return getOrDefault(
                    length = length.toIntOrNull()
                        ?: return default,
                    default = default,
                )
            }

            fun getOrDefault(
                length: Int,
                default: RsaLength = this.default,
            ): RsaLength = RsaLength.entries.firstOrNull { it.size == length }
                ?: default
        }
    }

    enum class EcdsaCurve(
        val key: String,
        val title: String,
        val type: KeyPair.Type,
    ) {
        P256("p256", "P-256", KeyPair.Type.ECDSA_P256),
        P384("p384", "P-384", KeyPair.Type.ECDSA_P384),
        P521("p521", "P-521", KeyPair.Type.ECDSA_P521);

        companion object {
            inline val default get() = P384

            fun getOrDefault(
                key: String,
                default: EcdsaCurve = this.default,
            ): EcdsaCurve = EcdsaCurve.entries.firstOrNull { it.key == key }
                ?: default

            fun of(
                type: KeyPair.Type,
            ): EcdsaCurve? = EcdsaCurve.entries.firstOrNull { it.type == type }
        }
    }

    fun rsa(
        length: RsaLength = RsaLength.B4096,
    ): KeyParameterRawZero

    fun ed25519(
    ): KeyParameterRawZero

    fun mldsa44Ed25519(
    ): KeyParameterRawZero

    fun ecdsa(
        curve: EcdsaCurve,
    ): KeyParameterRawZero

    fun parse(
        privateKey: String,
        publicKey: String,
    ): KeyParameterRawZero

    /**
     * Copies an authentication key out of a GPG key. Fails when the key with the
     * [fingerprint] cannot be used for SSH, see [findAuthenticationKeysForSsh].
     */
    fun fromGpgKey(
        privateKeyArmored: String,
        fingerprint: String,
    ): KeyParameterRawZero

    fun populate(
        keyPair: KeyParameterRawZero,
    ): KeyPair

    //
    // Other
    //

    fun getPrivateKeyLengthOrNull(
        keyPair: KeyParameterRawZero,
    ): Int?

    fun getPrivateKeyLengthOrNull(
        privateKey: String,
    ): Int?
}
