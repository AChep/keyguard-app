package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.nativecrypto.NativeCrypto
import com.artemchep.keyguard.nativecrypto.NativeCryptoErrorCode
import com.artemchep.keyguard.nativecrypto.NativeCryptoException
import com.artemchep.keyguard.nativecrypto.NativePublicKeyKind

/**
 * The module's [NativeAccountCrypto] over the native library, for the tests: what the app's
 * plug-in will hand the module.
 */
@Suppress("TooManyFunctions") // One function for each of the interface's, and a signing key for the tests.
object NativeCryptoAdapter : NativeAccountCrypto {
    private val primitives = NativeCrypto.primitives

    /** The X25519 base point, u = 9. */
    private val basePoint = ByteArray(32).also { it[0] = 9 }

    override fun sha256(data: ByteArray): ByteArray = primitives.sha256(data)

    override fun hkdfSha256(
        key: ByteArray,
        salt: ByteArray,
        info: ByteArray,
        size: Int,
    ): ByteArray = primitives.hkdfSha256(seed = key, salt = salt, info = info, length = size)

    override fun x25519(
        secret: ByteArray,
        publicKey: ByteArray,
    ): ByteArray? = if (publicKey.size == 32) unlessForged { primitives.x25519(secret, publicKey) } else null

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

    override fun mlDsaPublicKey(seed: ByteArray): ByteArray = primitives.mlDsa65.publicKeyFromSeed(seed)

    override fun mlDsaSign(
        seed: ByteArray,
        message: ByteArray,
    ): ByteArray = primitives.mlDsa65.sign(seed, message)

    override fun mlDsaVerify(
        publicKey: ByteArray,
        message: ByteArray,
        signature: ByteArray,
    ): Boolean = primitives.mlDsa65.verify(publicKey, message, signature)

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

    /** A signing key of a 32-byte Ed25519 [seed]. */
    fun signingKey(seed: ByteArray): SigningKey = SigningKey { message -> primitives.ed25519Sign(seed, message) }

    /** A person's key of [seed]: [signingKey] and the ML-DSA-65 half, under [labels]' prefix. */
    fun personKey(
        labels: Primitives,
        seed: ByteArray,
    ): PersonSigningKey = personSigningKey(labels, seed, signingKey(seed))

    /** A device's key of [seed] for its `deviceAdd`: [signingKey] and its ML-DSA-65 half, under [labels]' prefix. */
    fun deviceKey(
        labels: Primitives,
        seed: ByteArray,
    ): PersonSigningKey = deviceSigningKey(labels, seed, signingKey(seed))

    private inline fun unlessForged(open: () -> ByteArray): ByteArray? = try {
        open()
    } catch (e: NativeCryptoException) {
        if (e.code != NativeCryptoErrorCode.AUTHENTICATION_FAILED) throw e
        null
    }
}
