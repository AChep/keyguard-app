package com.artemchep.keyguard.provider.nativeaccount.crypto

import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountPrefixedSha256
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonSigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicKeyKind
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeyPair
import com.artemchep.keyguard.feature.nativeaccount.codec.Sha256Stream
import com.artemchep.keyguard.feature.nativeaccount.codec.SigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.deviceSigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.personSigningKey
import com.artemchep.keyguard.nativecrypto.NATIVE_CRYPTO_STREAM_CHUNK_BYTES
import com.artemchep.keyguard.nativecrypto.NativeCryptoErrorCode
import com.artemchep.keyguard.nativecrypto.NativeCryptoException
import com.artemchep.keyguard.nativecrypto.NativeCryptoPrimitives
import com.artemchep.keyguard.nativecrypto.NativeCryptoSession
import com.artemchep.keyguard.nativecrypto.NativePublicKeyKind

/** The size of an X25519 key and of an Ed25519 public key. */
private const val KEY_SIZE = 32

/**
 * The protocol module's [NativeAccountCrypto] over the native library. A function that opens
 * gives null for bytes that do not open.
 */
@Suppress("TooManyFunctions") // One function for each of the interface's.
class NativeAccountCryptoImpl :
    NativeAccountCrypto,
    NativeAccountPrefixedSha256 {
    private val primitives = NativeCryptoPrimitives

    /** The X25519 base point, u = 9. */
    private val basePoint = ByteArray(KEY_SIZE).also { it[0] = 9 }

    override fun sha256(data: ByteArray): ByteArray = primitives.sha256(data)

    override fun sha256(
        prefix: ByteArray,
        data: ByteArray,
    ): ByteArray = primitives.sha256(prefix, data)

    override fun hkdfSha256(
        key: ByteArray,
        salt: ByteArray,
        info: ByteArray,
        size: Int,
    ): ByteArray = primitives.hkdfSha256(seed = key, salt = salt, info = info, length = size)

    override fun x25519(
        secret: ByteArray,
        publicKey: ByteArray,
    ): ByteArray? = if (publicKey.size == KEY_SIZE) unlessForged { primitives.x25519(secret, publicKey) } else null

    override fun xChaCha20Poly1305Seal(
        key: ByteArray,
        nonce: ByteArray,
        associatedData: ByteArray,
        plaintext: ByteArray,
    ): ByteArray = primitives.xChaCha20Poly1305Seal(key, nonce, associatedData, plaintext)

    override fun xChaCha20Poly1305Open(
        key: ByteArray,
        nonce: ByteArray,
        associatedData: ByteArray,
        ciphertext: ByteArray,
    ): ByteArray? = unlessForged { primitives.xChaCha20Poly1305Open(key, nonce, associatedData, ciphertext) }

    override fun ed25519Verify(
        publicKey: ByteArray,
        message: ByteArray,
        signature: ByteArray,
    ): Boolean = primitives.ed25519Verify(publicKey, message, signature)

    override fun ed25519PublicKey(seed: ByteArray): ByteArray = primitives.ed25519PublicKey(seed)

    override fun mlDsaSign(
        seed: ByteArray,
        message: ByteArray,
    ): ByteArray = primitives.mlDsa65.sign(seed, message)

    override fun mlDsaVerify(
        publicKey: ByteArray,
        message: ByteArray,
        signature: ByteArray,
    ): Boolean = primitives.mlDsa65.verify(publicKey, message, signature)

    override fun mlDsaPublicKey(seed: ByteArray): ByteArray = primitives.mlDsa65.publicKeyFromSeed(seed)

    override fun sealingKeyPair(
        x25519Secret: ByteArray,
        mlKemSeed: ByteArray,
    ): SealingKeyPair {
        val mlKem = primitives.mlKemKeyPairFromSeed(mlKemSeed)
        return SealingKeyPair(
            x25519PublicKey = primitives.x25519(x25519Secret, basePoint),
            mlKemDecapsulationKey = mlKem.privateKey,
            mlKemEncapsulationKey = mlKem.publicKey,
        )
    }

    override fun isUsablePublicKey(
        kind: PublicKeyKind,
        publicKey: ByteArray,
    ): Boolean = primitives.isUsablePublicKey(
        kind = when (kind) {
            PublicKeyKind.Ed25519 -> NativePublicKeyKind.ED25519
            PublicKeyKind.X25519 -> NativePublicKeyKind.X25519
            PublicKeyKind.MlKem1024 -> NativePublicKeyKind.ML_KEM_1024
        },
        publicKey = publicKey,
    )

    override fun x25519MlKemSeal(
        labelPrefix: String,
        label: String,
        context: ByteArray,
        publicKey: ByteArray,
        plaintext: ByteArray,
    ): ByteArray = primitives.x25519MlKemSeal(labelPrefix, label, context, publicKey, plaintext)

    override fun x25519MlKemOpen(
        labelPrefix: String,
        label: String,
        context: ByteArray,
        x25519Secret: ByteArray,
        mlKemDecapsulationKey: ByteArray,
        sealed: ByteArray,
    ): ByteArray? = unlessForged {
        primitives.x25519MlKemOpen(labelPrefix, label, context, x25519Secret, mlKemDecapsulationKey, sealed)
    }

    override fun randomBytes(size: Int): ByteArray = primitives.randomBytes(size)

    private inline fun unlessForged(open: () -> ByteArray): ByteArray? = try {
        open()
    } catch (e: NativeCryptoException) {
        if (e.code != NativeCryptoErrorCode.AUTHENTICATION_FAILED) throw e
        null
    }
}

/**
 * A key that signs with the 32-byte Ed25519 [seed]. The seed stays the caller's: it wipes it
 * when the key is no longer needed, and the key signs nothing of use after.
 */
fun nativeSigningKey(seed: ByteArray): SigningKey = SigningKey { message ->
    NativeCryptoPrimitives.ed25519Sign(seed, message)
}

/**
 * A person's key of the 32-byte signing [seed]: Ed25519, then ML-DSA-65, under [primitives]'
 * labels. The seed stays the caller's, as for [nativeSigningKey].
 */
fun nativePersonSigningKey(
    primitives: Primitives,
    seed: ByteArray,
): PersonSigningKey = personSigningKey(primitives, seed, nativeSigningKey(seed))

/**
 * A device's key of its 32-byte signing [seed] for enrollment, mail and session proofs: Ed25519,
 * then the ML-DSA-65 key of the seed under `"device/sign-mldsa"`. The device signs its entries
 * with [nativeSigningKey] alone. The seed stays the caller's, as for [nativeSigningKey].
 */
fun nativeDeviceSigningKey(
    primitives: Primitives,
    seed: ByteArray,
): PersonSigningKey = deviceSigningKey(primitives, seed, nativeSigningKey(seed))

/**
 * A SHA-256 of the native library that is handed its input in parts, for a blob's id
 * (`Blobs.idStream`): a blob is never held whole. [Sha256Stream.finish] closes it; a caller
 * that stops before calls [AutoCloseable.close].
 */
fun nativeSha256Stream(): NativeSha256Stream = NativeSha256Stream(NativeCryptoPrimitives.createSha256())

class NativeSha256Stream internal constructor(private val session: NativeCryptoSession) :
    Sha256Stream,
    AutoCloseable {
    override fun update(
        data: ByteArray,
        offset: Int,
        length: Int,
    ) {
        // The native library takes at most one chunk of a stream in one call.
        var done = 0
        while (done < length) {
            val chunk = minOf(NATIVE_CRYPTO_STREAM_CHUNK_BYTES, length - done)
            session.update(data, offset + done, chunk)
            done += chunk
        }
    }

    override fun finish(): ByteArray = session.use { it.finish() }

    override fun close() = session.close()
}
