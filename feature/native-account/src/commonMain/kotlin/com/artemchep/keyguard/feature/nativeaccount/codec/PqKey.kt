package com.artemchep.keyguard.feature.nativeaccount.codec

/** An ML-DSA-65 public key, `pqSignKey`: a person's, a device's or the kit's. */
internal const val PQ_SIGN_KEY_SIZE = 1_952

/** The ML-DSA seed `xi`. */
private const val ML_DSA_SEED_SIZE = 32

/**
 * The public keys a signature of `PSign` is checked under: [signKey],
 * Ed25519, 32 bytes, and [pqSignKey], ML-DSA-65, 1,952 bytes. A person's keys, which every
 * statement and recovery box is checked under, or a device's for enrollment, mailbox
 * items and session proofs. The signature is valid only under both
 * ([Primitives.verifyPerson]).
 */
data class PersonPublicKey(
    val signKey: PublicBytes,
    val pqSignKey: PublicBytes,
)

/**
 * `xi = KDF(seed, label, "", 32)`, the seed of an ML-DSA-65 key pair. The
 * caller wipes it.
 */
private fun pqSeedOf(
    primitives: Primitives,
    seed: ByteArray,
    label: String,
): ByteArray = primitives.kdf(seed, label, byteArrayOf(), ML_DSA_SEED_SIZE)

/** The ML-DSA-65 public key of `KeyGen_internal(xi)`, `xi` of [seed] under [label]. `xi` is wiped on every way out. */
private fun pqPublicKeyOf(
    primitives: Primitives,
    seed: ByteArray,
    label: String,
): PublicBytes {
    val xi = pqSeedOf(primitives, seed, label)
    return try {
        PublicBytes(primitives.crypto.mlDsaPublicKey(xi))
    } finally {
        xi.fill(0)
    }
}

/**
 * A key of `PSign`: [ed25519] signs first, then the ML-DSA-65 key pair of
 * `xi`, made of [seed] under [label] again for each signature in the native library, signs the
 * same message and the Ed25519 signature after it. So nobody else can replace the Ed25519 half,
 * even once Ed25519 is broken. `xi` is wiped after each.
 */
private fun hybridSigningKey(
    primitives: Primitives,
    seed: ByteArray,
    label: String,
    ed25519: SigningKey,
): PersonSigningKey = PersonSigningKey { message ->
    val classical = ed25519.sign(message)
    val xi = pqSeedOf(primitives, seed, label)
    val pq = try {
        primitives.crypto.mlDsaSign(xi, message + classical)
    } finally {
        xi.fill(0)
    }
    classical + pq
}

/**
 * The person's ML-DSA-65 public key, `pqSignKey`, of their [signingSeed]: the key pair of
 * `KeyGen_internal(xi)`, `xi = KDF(signing seed, "person/sign-mldsa", "", 32)`. `xi` is
 * wiped on every way out.
 */
fun pqSignKeyOf(
    primitives: Primitives,
    signingSeed: ByteArray,
): PublicBytes = pqPublicKeyOf(primitives, signingSeed, Labels.PERSON_SIGN_MLDSA)

/**
 * The person's key of [signingSeed]: [ed25519] signs first, then
 * the ML-DSA-65 key pair of `xi`, made again for each signature in the native library, signs
 * the same message and the Ed25519 signature after it. The key reads [signingSeed] when it
 * signs, as [ed25519] does: the caller keeps it until the last signature and wipes it after.
 */
fun personSigningKey(
    primitives: Primitives,
    signingSeed: ByteArray,
    ed25519: SigningKey,
): PersonSigningKey = hybridSigningKey(primitives, signingSeed, Labels.PERSON_SIGN_MLDSA, ed25519)

/**
 * A device's ML-DSA-65 public key, the `pqSignKey` of its `deviceAdd`, of the device's
 * [signingSeed]: `xi = KDF(device signing seed, "device/sign-mldsa", "", 32)`. `xi` is wiped on
 * every way out.
 */
fun devicePqSignKeyOf(
    primitives: Primitives,
    signingSeed: ByteArray,
): PublicBytes = pqPublicKeyOf(primitives, signingSeed, Labels.DEVICE_SIGN_MLDSA)

/**
 * The device key for enrollment, session proofs and mailbox items:
 * `PSign` by its [ed25519] key, the key of its [signingSeed], and the ML-DSA-65 key of the same
 * seed under `"device/sign-mldsa"`. Entries use [ed25519] alone.
 * The caller keeps [signingSeed] until the
 * signature is made and wipes it after, as for [personSigningKey].
 */
fun deviceSigningKey(
    primitives: Primitives,
    signingSeed: ByteArray,
    ed25519: SigningKey,
): PersonSigningKey = hybridSigningKey(primitives, signingSeed, Labels.DEVICE_SIGN_MLDSA, ed25519)
