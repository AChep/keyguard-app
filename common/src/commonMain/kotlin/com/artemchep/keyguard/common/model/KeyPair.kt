package com.artemchep.keyguard.common.model

import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.nativecrypto.NativeCryptoSsh
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*

// `ssh-keygen` names the key file the same for every curve.
private const val ECDSA_FILE_NAME = "id_ecdsa"

interface KeyParameterRawZero {
    val type: KeyPair.Type
    val privateKey: KeyParameterRaw
    val publicKey: KeyParameterRaw

    interface KeyParameterRaw {
        val encoded: ByteArray
    }
}

data class KeyPairRaw(
    override val type: KeyPair.Type,
    override val privateKey: KeyParameter,
    override val publicKey: KeyParameter,
) : KeyParameterRawZero {
    data class KeyParameter(
        override val encoded: ByteArray,
    ) : KeyParameterRawZero.KeyParameterRaw {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (this::class != other?.let { it::class }) return false

            other as KeyParameter

            return encoded.contentEquals(other.encoded)
        }

        override fun hashCode(): Int {
            return encoded.contentHashCode()
        }
    }
}

data class KeyPairDecor(
    val privateKey: String,
    val publicKey: String,
    val fingerprint: String,
)

data class KeyPair(
    override val type: Type,
    override val privateKey: KeyParameter,
    override val publicKey: KeyParameter,
) : KeyParameterRawZero {
    // Sorted by the priority
    enum class Type(
        val key: String,
        val title: String,
        /** The OpenSSH name of the key, as in its public key line. */
        val sshAlgorithm: String,
        /** The default file name of `ssh-keygen` for the private key. */
        val fileName: String,
        val shortDescription: TextHolder,
    ) {
        ED25519(
            key = "ed25519",
            title = "Ed25519",
            sshAlgorithm = NativeCryptoSsh.ALGORITHM_SSH_ED25519,
            fileName = "id_ed25519",
            shortDescription = TextHolder.Res(Res.string.generator_key_ed25519_text),
        ),
        RSA(
            key = "rsa",
            title = "RSA",
            sshAlgorithm = NativeCryptoSsh.ALGORITHM_SSH_RSA,
            fileName = "id_rsa",
            shortDescription = TextHolder.Res(Res.string.generator_key_rsa_text),
        ),
        MLDSA44_ED25519(
            key = "mldsa44-ed25519",
            title = "ML-DSA-44 + Ed25519",
            sshAlgorithm = NativeCryptoSsh.ALGORITHM_SSH_MLDSA44_ED25519,
            fileName = "id_mldsa44_ed25519",
            shortDescription = TextHolder.Res(Res.string.generator_key_mldsa44_ed25519_text),
        ),
        ECDSA_P256(
            key = "ecdsa-p256",
            title = "ECDSA P-256",
            sshAlgorithm = NativeCryptoSsh.ALGORITHM_ECDSA_SHA2_NISTP256,
            fileName = ECDSA_FILE_NAME,
            shortDescription = TextHolder.Res(Res.string.generator_key_ecdsa_text),
        ),
        ECDSA_P384(
            key = "ecdsa-p384",
            title = "ECDSA P-384",
            sshAlgorithm = NativeCryptoSsh.ALGORITHM_ECDSA_SHA2_NISTP384,
            fileName = ECDSA_FILE_NAME,
            shortDescription = TextHolder.Res(Res.string.generator_key_ecdsa_text),
        ),
        ECDSA_P521(
            key = "ecdsa-p521",
            title = "ECDSA P-521",
            sshAlgorithm = NativeCryptoSsh.ALGORITHM_ECDSA_SHA2_NISTP521,
            fileName = ECDSA_FILE_NAME,
            shortDescription = TextHolder.Res(Res.string.generator_key_ecdsa_text),
        );

        companion object {
            val default get() = entries.first()

            fun getOrDefault(
                key: String?,
                default: Type = this.default,
            ): Type = Type.entries.firstOrNull { it.key == key }
                ?: default
        }
    }

    data class KeyParameter(
        override val encoded: ByteArray,
        val type: Type,
        val ssh: String,
        val fingerprint: String,
    ) : KeyParameterRawZero.KeyParameterRaw {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (this::class != other?.let { it::class }) return false

            other as KeyParameter

            if (!encoded.contentEquals(other.encoded)) return false
            if (type != other.type) return false
            if (ssh != other.ssh) return false
            if (fingerprint != other.fingerprint) return false

            return true
        }

        override fun hashCode(): Int {
            var result = encoded.contentHashCode()
            result = 31 * result + type.hashCode()
            result = 31 * result + ssh.hashCode()
            result = 31 * result + fingerprint.hashCode()
            return result
        }
    }

    fun toTrimModel(): KeyParameterRawZero = this
}
