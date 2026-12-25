package com.artemchep.keyguard.nativecrypto

// FIPS 204, table 2. Raw public keys and signatures, excluding protocol framing.
internal const val ML_DSA_44_PUBLIC_KEY_BYTES = 1312
internal const val ML_DSA_44_SIGNATURE_BYTES = 2420
internal const val ML_DSA_65_PUBLIC_KEY_BYTES = 1952
internal const val ML_DSA_65_SIGNATURE_BYTES = 3309
internal const val ML_DSA_87_PUBLIC_KEY_BYTES = 2592
internal const val ML_DSA_87_SIGNATURE_BYTES = 4627

/**
 * One FIPS 204 parameter set. The native library derives the key pair from the
 * 32-byte seed for each call and never exports the expanded private key.
 */
public class NativeMlDsa internal constructor(
    public val publicKeyBytes: Int,
    public val signatureBytes: Int,
    operationPrefix: String,
    private val deriveOperation: (MlDsaPublicKeyFromSeedRequestProto) -> NativeRequestOperationProto,
    private val signOperation: (MlDsaSignRequestProto) -> NativeRequestOperationProto,
    private val verifyOperation: (MlDsaVerifyRequestProto) -> NativeRequestOperationProto,
) {
    private val deriveName = "${operationPrefix}_public_key_from_seed"
    private val signName = "${operationPrefix}_sign"
    private val verifyName = "${operationPrefix}_verify"

    /** The public key produced by `KeyGen_internal` with [seed] as xi. */
    public fun publicKeyFromSeed(seed: ByteArray): ByteArray {
        val request = deriveOperation(MlDsaPublicKeyFromSeedRequestProto(seed))
        val payload = NativeCrypto.call(deriveName, request).requireBytes(deriveName)
        return decodeNativeCryptoPayload<MlDsaPublicKeyFromSeedResultProto>(deriveName, payload)
            .publicKey
            .requireNativeCryptoOutputSize(deriveName, publicKeyBytes)
    }

    /** Pure ML-DSA with hedged signing and an empty context. */
    public fun sign(
        seed: ByteArray,
        message: ByteArray,
    ): ByteArray {
        val request = signOperation(MlDsaSignRequestProto(seed = seed, message = message))
        val payload = NativeCrypto.call(signName, request).requireBytes(signName)
        return decodeNativeCryptoPayload<MlDsaSignResultProto>(signName, payload)
            .signature
            .requireNativeCryptoOutputSize(signName, signatureBytes)
    }

    /** Verifies with an empty context. A key or signature of another size is invalid. */
    public fun verify(
        publicKey: ByteArray,
        message: ByteArray,
        signature: ByteArray,
    ): Boolean {
        // Reject mismatched sizes before encoding the native envelope.
        if (publicKey.size != publicKeyBytes || signature.size != signatureBytes) return false
        val request = verifyOperation(
            MlDsaVerifyRequestProto(publicKey = publicKey, message = message, signature = signature),
        )
        val payload = NativeCrypto.call(verifyName, request).requireBytes(verifyName)
        return decodeNativeCryptoPayload<MlDsaVerifyResultProto>(verifyName, payload).valid
    }
}
