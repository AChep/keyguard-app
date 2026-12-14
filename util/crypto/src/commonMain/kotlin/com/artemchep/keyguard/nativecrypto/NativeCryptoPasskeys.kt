@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package com.artemchep.keyguard.nativecrypto

import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.protobuf.ProtoBuf

public enum class NativePasskeyAlgorithm(
    internal val profile: NativePasskeyKeyProfile,
) {
    ES256(NativePasskeyKeyProfile.EC_P256),
    ES384(NativePasskeyKeyProfile.EC_P384),
    ML_DSA_44(NativePasskeyKeyProfile.ML_DSA_44),
    ML_DSA_65(NativePasskeyKeyProfile.ML_DSA_65),
}

private const val P256_COORDINATE_BYTES = 32
private const val P384_COORDINATE_BYTES = 48

// FIPS 204 table 2.
private const val ML_DSA_44_PUBLIC_KEY_BYTES = 1312
internal const val ML_DSA_44_SIGNATURE_BYTES = 2420
private const val ML_DSA_65_PUBLIC_KEY_BYTES = 1952
private const val ML_DSA_65_SIGNATURE_BYTES = 3309

public enum class NativePasskeyKeyProfile(
    internal val coordinateBytes: Int = 0,
    internal val rawPublicKeyBytes: Int = 0,
    internal val rawSignatureBytes: Int? = null,
) {
    EC_P256(P256_COORDINATE_BYTES),
    EC_P384(P384_COORDINATE_BYTES),
    ML_DSA_44(rawPublicKeyBytes = ML_DSA_44_PUBLIC_KEY_BYTES, rawSignatureBytes = ML_DSA_44_SIGNATURE_BYTES),
    ML_DSA_65(rawPublicKeyBytes = ML_DSA_65_PUBLIC_KEY_BYTES, rawSignatureBytes = ML_DSA_65_SIGNATURE_BYTES),
}

public data class NativePasskeyKeyMaterial(
    val profile: NativePasskeyKeyProfile,
    val privateKeyPkcs8: ByteArray,
    val publicKeyX: ByteArray,
    val publicKeyY: ByteArray,
    val publicKeySpki: ByteArray,
    val publicKeyRaw: ByteArray,
) {
    public fun clear() {
        privateKeyPkcs8.fill(0)
        publicKeyX.fill(0)
        publicKeyY.fill(0)
        publicKeySpki.fill(0)
        publicKeyRaw.fill(0)
    }

    override fun toString(): String = "NativePasskeyKeyMaterial(" +
        "profile=$profile, " +
        "privateKeyPkcs8=<redacted>, " +
        "publicKeyX=<redacted>, " +
        "publicKeyY=<redacted>, " +
        "publicKeyRaw=<redacted>, " +
        "publicKeySpki=<redacted>" +
        ")"
}

public enum class NativePasskeyKeyError {
    MALFORMED,
    UNSUPPORTED,
    RESOURCE_LIMIT,
}

public sealed interface NativePasskeyKeyInspectionResult {
    public data class Success(
        val keyMaterial: NativePasskeyKeyMaterial,
    ) : NativePasskeyKeyInspectionResult

    public data class Error(
        val reason: NativePasskeyKeyError,
    ) : NativePasskeyKeyInspectionResult
}

public sealed interface NativePasskeySignResult {
    public data class Success(
        val signature: ByteArray,
    ) : NativePasskeySignResult

    public data class Error(
        val reason: NativePasskeyKeyError,
    ) : NativePasskeySignResult
}

public object NativeCryptoPasskeys {
    // A combined ML-DSA-65 PKCS#8 key is 4098 bytes before the optional public key.
    public const val MAX_PRIVATE_KEY_INPUT_BYTES: Int = 8 * 1024
    private const val MAX_CANONICAL_KEY_BYTES: Int = 4 * 1024
    private const val MAX_SIGN_DATA_BYTES: Int = 64 * 1024
    // SEQUENCE and two INTEGER headers, with up to one sign byte per scalar.
    private const val DER_SIGNATURE_OVERHEAD: Int = 8

    public fun generate(
        algorithm: NativePasskeyAlgorithm,
    ): NativePasskeyKeyMaterial {
        val operation = "passkey_key_generate"
        val payload = NativeCrypto.call(
            operationName = operation,
            operation = PasskeyKeyGenerateOperationProto(
                PasskeyKeyGenerateRequestProto(algorithm.toProto()),
            ),
        ).requireBytes(operation)
        return decodePayload<PasskeyKeyMaterialProto>(operation, payload)
            .let { value -> decodeMaterial(operation, value, algorithm.profile) }
    }

    public fun inspect(
        privateKeyPkcs8: ByteArray,
    ): NativePasskeyKeyInspectionResult {
        if (privateKeyPkcs8.size > MAX_PRIVATE_KEY_INPUT_BYTES) {
            return NativePasskeyKeyInspectionResult.Error(
                NativePasskeyKeyError.RESOURCE_LIMIT,
            )
        }
        val operation = "passkey_key_inspect"
        val payload = NativeCrypto.call(
            operationName = operation,
            operation = PasskeyKeyInspectOperationProto(
                PasskeyKeyInspectRequestProto(privateKeyPkcs8),
            ),
        ).requireBytes(operation)
        val result = decodePayload<PasskeyKeyInspectionProto>(operation, payload)
        return decodeInspectionResult(operation, result)
    }

    public fun sign(
        algorithm: NativePasskeyAlgorithm,
        privateKeyPkcs8: ByteArray,
        data: ByteArray,
    ): NativePasskeySignResult {
        if (privateKeyPkcs8.size > MAX_PRIVATE_KEY_INPUT_BYTES) {
            return NativePasskeySignResult.Error(NativePasskeyKeyError.RESOURCE_LIMIT)
        }
        if (data.size > MAX_SIGN_DATA_BYTES) {
            throw NativeCryptoException(
                operation = "passkey_sign",
                code = NativeCryptoErrorCode.RESOURCE_LIMIT,
            )
        }
        val operation = "passkey_sign"
        val payload = NativeCrypto.call(
            operationName = operation,
            operation = PasskeySignOperationProto(
                PasskeySignRequestProto(
                    algorithm = algorithm.toProto(),
                    privateKeyPkcs8 = privateKeyPkcs8,
                    data = data,
                ),
            ),
        ).requireBytes(operation)
        val result = decodePayload<PasskeySignResultProto>(operation, payload)
        return decodeSignResult(operation, algorithm, result)
    }

    internal fun decodeInspectionResult(
        operation: String,
        result: PasskeyKeyInspectionProto,
    ): NativePasskeyKeyInspectionResult {
        val keyMaterial = result.keyMaterial
        var ownershipTransferred = false
        return try {
            when {
                keyMaterial != null &&
                        result.error == PasskeyKeyErrorProto.UNSPECIFIED -> {
                    val decoded = decodeMaterial(operation, keyMaterial)
                    val success = NativePasskeyKeyInspectionResult.Success(decoded)
                    ownershipTransferred = true
                    success
                }

                keyMaterial == null &&
                        result.error != PasskeyKeyErrorProto.UNSPECIFIED ->
                    NativePasskeyKeyInspectionResult.Error(result.error.toPublic(operation))

                else -> malformed(operation)
            }
        } finally {
            if (!ownershipTransferred) {
                keyMaterial?.scrub()
            }
        }
    }

    internal fun decodeSignResult(
        operation: String,
        algorithm: NativePasskeyAlgorithm,
        result: PasskeySignResultProto,
    ): NativePasskeySignResult {
        val signature = result.signature
        var ownershipTransferred = false
        return try {
            when {
                signature != null &&
                        result.error == PasskeyKeyErrorProto.UNSPECIFIED -> {
                    if (signature.algorithm != algorithm.toProto() ||
                        !algorithm.profile.acceptsSignature(signature.signature)
                    ) {
                        malformed(operation)
                    }
                    val success = NativePasskeySignResult.Success(signature.signature)
                    ownershipTransferred = true
                    success
                }

                signature == null &&
                        result.error != PasskeyKeyErrorProto.UNSPECIFIED ->
                    NativePasskeySignResult.Error(result.error.toPublic(operation))

                else -> malformed(operation)
            }
        } finally {
            if (!ownershipTransferred) {
                signature?.signature?.fill(0)
            }
        }
    }

    private fun NativePasskeyKeyProfile.acceptsSignature(bytes: ByteArray): Boolean {
        rawSignatureBytes?.let { return bytes.size == it }
        val maxSize = DER_SIGNATURE_OVERHEAD + 2 * coordinateBytes
        return bytes.size in DER_SIGNATURE_OVERHEAD..maxSize && bytes.first() == 0x30.toByte()
    }

    private fun decodeMaterial(
        operation: String,
        value: PasskeyKeyMaterialProto,
        expectedProfile: NativePasskeyKeyProfile? = null,
    ): NativePasskeyKeyMaterial {
        var ownershipTransferred = false
        return try {
            val profile = when (value.profile) {
                PasskeyKeyProfileProto.EC_P256 -> NativePasskeyKeyProfile.EC_P256
                PasskeyKeyProfileProto.EC_P384 -> NativePasskeyKeyProfile.EC_P384
                PasskeyKeyProfileProto.ML_DSA_44 -> NativePasskeyKeyProfile.ML_DSA_44
                PasskeyKeyProfileProto.ML_DSA_65 -> NativePasskeyKeyProfile.ML_DSA_65
                PasskeyKeyProfileProto.UNSPECIFIED -> malformed(operation)
            }
            if (expectedProfile != null && profile != expectedProfile) {
                malformed(operation)
            }
            if (!value.hasExpectedBufferSizes(profile)) {
                malformed(operation)
            }
            val decoded = NativePasskeyKeyMaterial(
                profile = profile,
                privateKeyPkcs8 = value.privateKeyPkcs8,
                publicKeyX = value.publicKeyX,
                publicKeyY = value.publicKeyY,
                publicKeySpki = value.publicKeySpki,
                publicKeyRaw = value.publicKeyRaw,
            )
            ownershipTransferred = true
            decoded
        } finally {
            if (!ownershipTransferred) {
                value.scrub()
            }
        }
    }

    private fun PasskeyKeyMaterialProto.hasExpectedBufferSizes(expected: NativePasskeyKeyProfile): Boolean =
        privateKeyPkcs8.size in 1..MAX_CANONICAL_KEY_BYTES &&
            publicKeySpki.size in 1..MAX_CANONICAL_KEY_BYTES &&
            publicKeyX.size == expected.coordinateBytes &&
            publicKeyY.size == expected.coordinateBytes &&
            publicKeyRaw.size == expected.rawPublicKeyBytes

    private fun PasskeyKeyMaterialProto.scrub() {
        privateKeyPkcs8.fill(0)
        publicKeyX.fill(0)
        publicKeyY.fill(0)
        publicKeySpki.fill(0)
        publicKeyRaw.fill(0)
    }

    private inline fun <reified T> decodePayload(
        operation: String,
        payload: ByteArray,
    ): T = try {
        ProtoBuf.decodeFromByteArray<T>(payload)
    } catch (_: SerializationException) {
        malformed(operation)
    } finally {
        payload.fill(0)
    }

    private fun malformed(operation: String): Nothing = throw NativeCryptoException(
        operation = operation,
        code = NativeCryptoErrorCode.MALFORMED_RESPONSE,
    )
}

private fun NativePasskeyAlgorithm.toProto(): PasskeyAlgorithmProto = when (this) {
    NativePasskeyAlgorithm.ES256 -> PasskeyAlgorithmProto.ES256
    NativePasskeyAlgorithm.ES384 -> PasskeyAlgorithmProto.ES384
    NativePasskeyAlgorithm.ML_DSA_44 -> PasskeyAlgorithmProto.ML_DSA_44
    NativePasskeyAlgorithm.ML_DSA_65 -> PasskeyAlgorithmProto.ML_DSA_65
}

private fun PasskeyKeyErrorProto.toPublic(
    operation: String,
): NativePasskeyKeyError = when (this) {
    PasskeyKeyErrorProto.MALFORMED -> NativePasskeyKeyError.MALFORMED
    PasskeyKeyErrorProto.UNSUPPORTED -> NativePasskeyKeyError.UNSUPPORTED
    PasskeyKeyErrorProto.RESOURCE_LIMIT -> NativePasskeyKeyError.RESOURCE_LIMIT
    PasskeyKeyErrorProto.UNSPECIFIED -> throw NativeCryptoException(
        operation = operation,
        code = NativeCryptoErrorCode.MALFORMED_RESPONSE,
    )
}
