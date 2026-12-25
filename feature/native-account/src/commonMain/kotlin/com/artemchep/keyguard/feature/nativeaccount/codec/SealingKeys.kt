package com.artemchep.keyguard.feature.nativeaccount.codec

/** A public sealing key: an X25519 public key and an ML-KEM-1024 encapsulation key. */
internal const val SEALING_KEY_SIZE = 1_600

/** The X25519 public key at the start of a public sealing key. */
internal const val X25519_KEY_SIZE = 32

/** The ML-KEM seed `d ‖ z`. */
private const val ML_KEM_SEED_SIZE = 64

/**
 * A person's two sealing keys, made from the sealing secret: an X25519
 * key and an ML-KEM-1024 key, which open what is sealed to [publicKey]. The private parts are
 * the caller's to [wipe], as the sealing secret is.
 */
class SealingKeys internal constructor(
    internal val x25519Secret: ByteArray,
    internal val mlKemDecapsulationKey: ByteArray,
    val publicKey: PublicBytes,
) {
    /** Wipes the private parts: the keys open nothing after. */
    fun wipe() {
        x25519Secret.fill(0)
        mlKemDecapsulationKey.fill(0)
    }

    companion object {
        /** Derives just the public key for a writer or a comparison, wiping both private parts. */
        internal fun publicKeyOf(
            primitives: Primitives,
            sealingSecret: ByteArray,
        ): PublicBytes {
            val keys = of(primitives, sealingSecret)
            keys.wipe()
            return keys.publicKey
        }

        /**
         * The keys of [sealingSecret]: the X25519 secret is `KDF(secret, "person/seal-x25519",
         * "", 32)`, and the ML-KEM-1024 key pair is generated from `KDF(secret,
         * "person/seal-mlkem", "", 64)`, `d` then `z`. What is derived on the way is wiped on
         * every way out, a thrown exception included, but for the keys it hands out.
         */
        fun of(
            primitives: Primitives,
            sealingSecret: ByteArray,
        ): SealingKeys {
            val x25519Secret = x25519Secret(primitives, sealingSecret)
            var decapsulationKey: ByteArray? = null
            var handed = false
            try {
                val mlKemSeed = mlKemSeed(primitives, sealingSecret)
                val pair = try {
                    primitives.crypto.sealingKeyPair(x25519Secret, mlKemSeed)
                } finally {
                    mlKemSeed.fill(0)
                }
                decapsulationKey = pair.mlKemDecapsulationKey
                val keys = SealingKeys(
                    x25519Secret = x25519Secret,
                    mlKemDecapsulationKey = pair.mlKemDecapsulationKey,
                    publicKey = PublicBytes(pair.x25519PublicKey + pair.mlKemEncapsulationKey),
                )
                handed = true
                return keys
            } finally {
                if (!handed) {
                    x25519Secret.fill(0)
                    decapsulationKey?.fill(0)
                }
            }
        }

        /**
         * The X25519 secret of this device's session key, made from its [sessionSecret] (a
         * `sessionKey` has the form of a public sealing key, and its X25519 secret is
         * `KDF(secret, "person/seal-x25519", "", 32)`), which the Noise handshake of a
         * session needs whole (each side uses the X25519 half of its `sessionKey`). The
         * caller wipes it.
         */
        fun sessionX25519Secret(
            primitives: Primitives,
            sessionSecret: ByteArray,
        ): ByteArray = x25519Secret(primitives, sessionSecret)

        internal fun x25519Secret(
            primitives: Primitives,
            sealingSecret: ByteArray,
        ): ByteArray = primitives.kdf(sealingSecret, Labels.PERSON_SEAL_X25519, byteArrayOf(), KEY_SIZE)

        internal fun mlKemSeed(
            primitives: Primitives,
            sealingSecret: ByteArray,
        ): ByteArray = primitives.kdf(sealingSecret, Labels.PERSON_SEAL_MLKEM, byteArrayOf(), ML_KEM_SEED_SIZE)
    }
}
