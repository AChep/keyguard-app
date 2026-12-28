package com.artemchep.keyguard.feature.nativeaccount.codec

/**
 * Cryptographic operations provided by the app's native library. [Primitives] adds the
 * protocol labels. Opening or verifying invalid bytes returns null or `false` without
 * throwing.
 *
 * The module does no cryptography of its own and holds no signing seed: a signature is made by
 * a [SigningKey] its caller hands in.
 */
@Suppress("TooManyFunctions") // One function for each algorithm in the protocol.
interface NativeAccountCrypto {
    /** SHA-256 of [data]. */
    fun sha256(data: ByteArray): ByteArray

    /**
     * HKDF-SHA256 (RFC 5869), both steps, yielding [size] bytes. The [salt] is empty except
     * for pairing digits, which use the handshake hash.
     */
    fun hkdfSha256(
        key: ByteArray,
        salt: ByteArray,
        info: ByteArray,
        size: Int,
    ): ByteArray

    /**
     * RFC 7748 X25519 of a 32-byte [secret] and a 32-byte [publicKey]: the shared secret, the
     * caller's to wipe; null where it is all zeros, which a public key of small order gives.
     * The names a relay is given come from it.
     */
    fun x25519(
        secret: ByteArray,
        publicKey: ByteArray,
    ): ByteArray?

    /** XChaCha20-Poly1305 with a 24-byte [nonce]: the ciphertext and the 16-byte tag. */
    fun xChaCha20Poly1305Seal(
        key: ByteArray,
        nonce: ByteArray,
        associatedData: ByteArray,
        plaintext: ByteArray,
    ): ByteArray

    /** Opens what [xChaCha20Poly1305Seal] sealed, or null if the tag does not check. */
    fun xChaCha20Poly1305Open(
        key: ByteArray,
        nonce: ByteArray,
        associatedData: ByteArray,
        ciphertext: ByteArray,
    ): ByteArray?

    /** `true` if [signature] is a valid Ed25519 signature of [message] by the strict signature verification rules. */
    fun ed25519Verify(
        publicKey: ByteArray,
        message: ByteArray,
        signature: ByteArray,
    ): Boolean

    /** The Ed25519 public key of a 32-byte [seed]. */
    fun ed25519PublicKey(seed: ByteArray): ByteArray

    /**
     * The ML-DSA-65 public key, 1,952 bytes, that FIPS 204 `KeyGen_internal(xi)` makes of a
     * 32-byte [seed], `xi` (a person's or a device's post-quantum key).
     */
    fun mlDsaPublicKey(seed: ByteArray): ByteArray

    /**
     * The ML-DSA-65 signature, 3,309 bytes, of [message] by the key pair of [seed], `xi`: pure
     * ML-DSA with an empty context, hedged.
     */
    fun mlDsaSign(
        seed: ByteArray,
        message: ByteArray,
    ): ByteArray

    /** `true` if [signature] is a valid ML-DSA-65 signature of [message], with an empty context, under [publicKey]. */
    fun mlDsaVerify(
        publicKey: ByteArray,
        message: ByteArray,
        signature: ByteArray,
    ): Boolean

    /**
     * A sealing key pair: the X25519 public key of [x25519Secret], and the
     * ML-KEM-1024 key pair that FIPS 203 `KeyGen_internal(d, z)` makes of [mlKemSeed], `d ‖ z`.
     */
    fun sealingKeyPair(
        x25519Secret: ByteArray,
        mlKemSeed: ByteArray,
    ): SealingKeyPair

    /** `true` if [publicKey] is a usable key of [kind]. */
    fun isUsablePublicKey(
        kind: PublicKeyKind,
        publicKey: ByteArray,
    ): Boolean

    /**
     * Seals [plaintext] to a 1,600-byte [publicKey] as one operation.
     * [label] is the use's whole label; [labelPrefix] stands before the operation's own labels,
     * `seal` and `seal/keys`. Callers seal only to keys checked when they arrived.
     */
    fun x25519MlKemSeal(
        labelPrefix: String,
        label: String,
        context: ByteArray,
        publicKey: ByteArray,
        plaintext: ByteArray,
    ): ByteArray

    /** Opens what [x25519MlKemSeal] sealed, or null if it does not open. */
    @Suppress("LongParameterList") // The labels, the context and both private keys are distinct inputs.
    fun x25519MlKemOpen(
        labelPrefix: String,
        label: String,
        context: ByteArray,
        x25519Secret: ByteArray,
        mlKemDecapsulationKey: ByteArray,
        sealed: ByteArray,
    ): ByteArray?

    /** [size] bytes from the system's generator. */
    fun randomBytes(size: Int): ByteArray
}

/**
 * What [NativeAccountCrypto.sealingKeyPair] makes: [x25519PublicKey], 32 bytes, and the
 * ML-KEM-1024 [mlKemDecapsulationKey], 3,168 bytes and secret, with [mlKemEncapsulationKey],
 * 1,568 bytes.
 */
class SealingKeyPair(
    val x25519PublicKey: ByteArray,
    val mlKemDecapsulationKey: ByteArray,
    val mlKemEncapsulationKey: ByteArray,
)

/** A kind of public key that the protocol checks when it arrives. */
enum class PublicKeyKind {
    /** Rule 2 of the strict signatures: a canonical point, not of small order. */
    Ed25519,

    /** Not of small order. */
    X25519,

    /** The check of FIPS 203, section 7.2. */
    MlKem1024,
}

/**
 * SHA-256 of a prefix and data without joining the two, which an app's [NativeAccountCrypto]
 * also implements where its library hashes them in one call. [Primitives.hash] uses it where
 * it is there; else it joins the label and the data, and wipes the joined copy.
 */
interface NativeAccountPrefixedSha256 {
    /** SHA-256 of `prefix ‖ data`. */
    fun sha256(
        prefix: ByteArray,
        data: ByteArray,
    ): ByteArray
}

/**
 * A device's key that signs. Whoever holds the seed makes an Ed25519 signature of [sign]'s
 * message, 64 bytes; the module never holds the seed.
 */
fun interface SigningKey {
    fun sign(message: ByteArray): ByteArray
}

/**
 * A key that signs with `PSign`: [sign] makes the Ed25519 signature of its
 * message, 64 bytes, then the ML-DSA-65 one of the message and those 64 bytes, 3,309 bytes. A
 * person's key, which
 * [personSigningKey] makes of a seed, or a device key for enrollment, mailbox items
 * and session proofs, which [deviceSigningKey] makes of the device's seed.
 */
fun interface PersonSigningKey {
    fun sign(message: ByteArray): ByteArray
}
