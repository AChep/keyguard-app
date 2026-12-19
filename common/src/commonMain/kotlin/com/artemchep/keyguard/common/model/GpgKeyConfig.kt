package com.artemchep.keyguard.common.model

sealed interface GpgKeyConfig {
    val userId: String
    val type: Type
    val expiry: GpgKeyExpiry
    val version: GpgKeyVersion

    data class Modern(
        override val userId: String,
        override val expiry: GpgKeyExpiry = GpgKeyExpiry.default,
        override val version: GpgKeyVersion = GpgKeyVersion.default,
    ) : GpgKeyConfig {
        override val type: Type
            get() = Type.MODERN
    }

    data class Rsa(
        override val userId: String,
        val length: RsaLength = RsaLength.default,
        override val expiry: GpgKeyExpiry = GpgKeyExpiry.default,
        override val version: GpgKeyVersion = GpgKeyVersion.default,
    ) : GpgKeyConfig {
        override val type: Type
            get() = Type.RSA
    }

    /**
     * An RFC 9980 key: ML-DSA-65+Ed25519 signing keys and an ML-KEM-768+X25519
     * encryption subkey. RFC 9980 allows these only in v6 certificates.
     */
    data class MlDsa65MlKem768(
        override val userId: String,
        override val expiry: GpgKeyExpiry = GpgKeyExpiry.default,
    ) : GpgKeyConfig {
        override val type: Type
            get() = Type.ML_DSA_65_ML_KEM_768

        override val version: GpgKeyVersion
            get() = GpgKeyVersion.V6
    }

    enum class Type(
        val key: String,
        val title: String,
    ) {
        MODERN(
            key = "modern",
            title = "Ed25519 + X25519",
        ),
        RSA(
            key = "rsa",
            title = "RSA",
        ),
        ML_DSA_65_ML_KEM_768(
            key = "mldsa65-mlkem768",
            title = "ML-DSA-65 + ML-KEM-768",
        );

        companion object {
            val default get() = MODERN

            fun getOrDefault(
                key: String?,
                default: Type = this.default,
            ): Type = entries.firstOrNull { it.key == key }
                ?: default
        }
    }

    enum class RsaLength(
        val size: Int,
    ) {
        B3072(3072),
        B4096(4096);

        companion object {
            val default get() = B4096

            fun getOrDefault(
                length: String,
                default: RsaLength = this.default,
            ): RsaLength = getOrDefault(
                length = length.toIntOrNull() ?: return default,
                default = default,
            )

            fun getOrDefault(
                length: Int,
                default: RsaLength = this.default,
            ): RsaLength = entries.firstOrNull { it.size == length }
                ?: default
        }
    }
}
