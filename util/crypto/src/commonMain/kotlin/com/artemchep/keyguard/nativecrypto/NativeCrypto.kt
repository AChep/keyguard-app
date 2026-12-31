@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package com.artemchep.keyguard.nativecrypto

import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.protobuf.ProtoBuf

public enum class NativeCryptoCapability(
    internal val bit: Long,
) {
    HKDF(bit = 1L shl 0),
    PBKDF2(bit = 1L shl 1),
    ARGON2(bit = 1L shl 2),
    RNG(bit = 1L shl 3),
    HMAC(bit = 1L shl 4),
    DIGEST(bit = 1L shl 5),
    AES(bit = 1L shl 6),
    STREAMING(bit = 1L shl 7),
    KDBX_ARGON2(bit = 1L shl 8),
    STREAM_CIPHER_XOR_AT_OFFSET(bit = 1L shl 9),
    TWOFISH_CBC_PKCS7(bit = 1L shl 10),
    RSA_OAEP(bit = 1L shl 11),
    RSA_KEY_FORMATS(bit = 1L shl 12),
    SSH_AGENT_TCP_CHACHA20_POLY1305(bit = 1L shl 13),
    SSH_KEYS(bit = 1L shl 14),
    SSH_AGENT_SIGNING(bit = 1L shl 15),
    SSH_PRIVATE_KEY_IMPORT(bit = 1L shl 16),
    OPENPGP_READ(bit = 1L shl 17),
    OPENPGP_WRITE(bit = 1L shl 18),
    OPENPGP_MUTATION_AGENT(bit = 1L shl 19),
    AES_CBC_HMAC_SHA256(bit = 1L shl 20),
    AES_CBC_HMAC_SHA256_FAST_PATH(bit = 1L shl 21),
    AES_CBC_HMAC_SHA256_STREAMING(bit = 1L shl 22),
    RNG_FAST_PATH(bit = 1L shl 23),
    PASSKEYS(bit = 1L shl 24),
    SSH_CXF_EXPORT(bit = 1L shl 25),
    SSH_PUBLIC_KEY_DECODE(bit = 1L shl 26),
    OPENPGP_CLEAR_VERIFY(bit = 1L shl 27),
    /** Native OpenPGP sign/encrypt operations enforce external designated revocations. */
    OPENPGP_EXTERNAL_REVOCATION_POLICY(bit = 1L shl 28),
    /** Native OpenPGP operations can emit signed User ID revocations. */
    OPENPGP_SIGNED_REVOCATION(bit = 1L shl 29),
    /** Native OpenPGP operations can replace textual User IDs atomically. */
    OPENPGP_USER_ID_REPLACEMENT(bit = 1L shl 30),
    /** Native OpenPGP reconciliation exposes separate local and transferable V2 outputs. */
    OPENPGP_CERTIFICATE_MATERIAL_RECONCILE_V2(bit = 1L shl 32),
    /** Native OpenPGP evaluates exact User ID certifications against explicit trust roots. */
    OPENPGP_USER_ID_CERTIFICATION(bit = 1L shl 33),
    /** Native OpenPGP decryption supports bounded output draining after input EOF. */
    OPENPGP_STREAM_DRAIN(bit = 1L shl 34),
    /** Native OpenPGP generation and certificate mutations support V4 and V6. */
    OPENPGP_V6_GENERATION_MUTATION(bit = 1L shl 35),
    PKCS12(bit = 1L shl 36),
    HYBRID(bit = 1L shl 37),
    CTAP_PRF(bit = 1L shl 38),

    /** RFC 8032 Ed25519 key generation, signing, and strict verification. */
    ED25519(bit = 1L shl 39),

    /** Noise XX, XXhfs, XXpsk3 and XXhfs+psk3. Device KKhfs also needs [ML_KEM]. */
    NOISE(bit = 1L shl 40),

    /** RFC 7748 X25519 key agreement that rejects low-order public keys. */
    X25519(bit = 1L shl 41),

    /** FIPS 203 ML-KEM-1024 key generation, encapsulation and decapsulation. */
    ML_KEM(bit = 1L shl 42),

    /** Incremental OpenPGP detached verification sessions. */
    OPENPGP_DETACHED_VERIFY_STREAMING(bit = 1L shl 43),

    /** Incremental OpenPGP message encryption and authenticated decryption. */
    OPENPGP_MESSAGE_STREAMING(bit = 1L shl 44),

    /** Bounded RFC 7468 / RFC 1421 PEM container and metadata inspection. */
    PEM_INSPECT(bit = 1L shl 45),

    /** XChaCha20-Poly1305 with a 24-byte nonce. */
    XCHACHA20_POLY1305(bit = 1L shl 46),

    /** Bitwarden account encryption v2: COSE EncStrings, DataEnvelopes and the signed account state. */
    BITWARDEN_V2(bit = 1L shl 47),

    /** The Ed25519 public key of a private key, the seed. */
    ED25519_PUBLIC_KEY(bit = 1L shl 48),

    /** ML-KEM-1024 key pairs from a 64-byte seed, FIPS 203 `KeyGen_internal`. */
    ML_KEM_SEED(bit = 1L shl 49),

    /**
     * Checks of Ed25519, X25519 and ML-KEM-1024 public keys, and Ed25519 verification that
     * refuses a public key that is not encoded canonically.
     */
    PUBLIC_KEY_CHECK(bit = 1L shl 50),

    /** Sealing to an X25519 and ML-KEM-1024 public key, and opening, each in one call. */
    X25519_ML_KEM_SEAL(bit = 1L shl 51),

    /** Wrapping a secret under an app password with Argon2id, and opening it. */
    PASSWORD_WRAP(bit = 1L shl 52),

    /**
     * ML-DSA-87 public keys and signatures by the key pair of a 32-byte seed, FIPS 204
     * `KeyGen_internal`, and verification.
     */
    ML_DSA_87(bit = 1L shl 53),
    PASSKEYS_ES384(bit = 1L shl 54),

    /** ML-DSA-44 and ML-DSA-65. */
    PASSKEYS_ML_DSA(bit = 1L shl 55),

    /** ML-DSA-65 public key derivation, signing and verification. */
    ML_DSA_65(bit = 1L shl 56),

    /** ML-DSA-87 identity keys, extension proof signing and desktop proof verification. */
    BROWSER_IDENTITY(bit = 1L shl 57),

    /**
     * SHA-256 of a prefix and data in one direct call, without joining them. Optional: where the
     * library lacks it, the client hashes the joined input.
     */
    SHA256_PREFIXED_FAST_PATH(bit = 1L shl 58),

    /** Signing with existing Ed25519 and RSA (2048 or 3072 bits) passkeys, without generation. */
    PASSKEYS_EDDSA_RS256(bit = 1L shl 59),
    PASSKEYS_ES512_ML_DSA_87(bit = 1L shl 60),
}

/** Capabilities the client uses where the library has them, and does without where it does not. */
internal val optionalNativeCryptoCapabilitiesMask: Long = NativeCryptoCapability.SHA256_PREFIXED_FAST_PATH.bit

internal val nativeCryptoCapabilitiesMask: Long = NativeCryptoCapability.entries
    .fold(0L) { mask, capability -> mask or capability.bit } and optionalNativeCryptoCapabilitiesMask.inv()

internal val webCryptoCapabilitiesMask: Long = nativeCryptoCapabilitiesMask and (
    NativeCryptoCapability.OPENPGP_DETACHED_VERIFY_STREAMING.bit or
        NativeCryptoCapability.OPENPGP_MESSAGE_STREAMING.bit or
        NativeCryptoCapability.OPENPGP_STREAM_DRAIN.bit
    ).inv()

@Suppress("TooManyFunctions") // One function for each way into the native library.
public object NativeCrypto {
    public const val EXPECTED_ABI_VERSION: Int = 1
    public const val PROTOCOL_VERSION: Int = 3
    public const val MAX_CONTROL_ENVELOPE_BYTES: Int = 16 * 1024 * 1024

    private val client: NativeCryptoClient by lazy {
        NativeCryptoClient(NativeCryptoPlatform)
    }

    public val primitives: NativeCryptoPrimitives
        get() = NativeCryptoPrimitives

    public val ssh: NativeCryptoSsh
        get() = NativeCryptoSsh

    public val openPgp: NativeCryptoOpenPgp
        get() = NativeCryptoOpenPgp

    public val passkeys: NativeCryptoPasskeys
        get() = NativeCryptoPasskeys

    public val noise: NativeCryptoNoise
        get() = NativeCryptoNoise

    public val pem: NativeCryptoPem
        get() = NativeCryptoPem

    public val bitwarden: NativeCryptoBitwarden
        get() = NativeCryptoBitwarden

    public val abiVersion: Int
        get() = client.abiVersion

    /** Operations supported by the loaded backend, after ABI validation. */
    public val capabilities: Set<NativeCryptoCapability>
        get() = client.capabilities

    internal fun requireCapability(capability: NativeCryptoCapability, operation: String) {
        if (capability !in capabilities) {
            throw NativeCryptoException(operation, NativeCryptoErrorCode.UNSUPPORTED_OPERATION)
        }
    }

    /** Eagerly loads the native library and verifies its ABI and required capabilities. */
    public fun ensureReady() {
        client.ensureReady()
    }

    internal fun call(
        operationName: String,
        operation: NativeRequestOperationProto,
    ): NativeResponseResultProto = client.call(operationName, operation)

    internal fun callInt32(
        operationName: String,
        operation: NativeRequestOperationProto,
    ): Int = client.callInt32(operationName, operation)

    /** Calls an operation that answers with a new session handle. */
    internal fun callHandle(
        operationName: String,
        operation: NativeRequestOperationProto,
    ): Long = client.callHandle(operationName, operation)

    internal fun randomInt(exclusiveUpperBound: Int): Int =
        client.randomInt(exclusiveUpperBound)

    internal fun aesCbcPkcs7HmacSha256EncryptFast(
        encryptionKey: ByteArray,
        macKey: ByteArray,
        iv: ByteArray,
        plaintext: ByteArray,
        ciphertextOutput: ByteArray,
        macOutput: ByteArray,
    ): Int = client.aesCbcPkcs7HmacSha256EncryptFast(
        encryptionKey = encryptionKey,
        macKey = macKey,
        iv = iv,
        plaintext = plaintext,
        ciphertextOutput = ciphertextOutput,
        macOutput = macOutput,
    )

    internal fun aesCbcPkcs7HmacSha256DecryptFast(
        encryptionKey: ByteArray,
        macKey: ByteArray,
        iv: ByteArray,
        ciphertext: ByteArray,
        expectedMac: ByteArray,
        plaintextOutput: ByteArray,
    ): Int = client.aesCbcPkcs7HmacSha256DecryptFast(
        encryptionKey = encryptionKey,
        macKey = macKey,
        iv = iv,
        ciphertext = ciphertext,
        expectedMac = expectedMac,
        plaintextOutput = plaintextOutput,
    )

    /** SHA-256 of `prefix ‖ data` without joining them; null where the platform has no such entry point. */
    internal fun sha256PrefixedFast(
        prefix: ByteArray,
        data: ByteArray,
    ): ByteArray? = client.sha256PrefixedFast(prefix, data)

    internal fun openSession(
        operationName: String,
        operation: NativeStreamOpenOperationProto,
    ): NativeCryptoSession = client.openSession(operationName, operation)

    /** Opens a session whose requests go through [call] with its handle. */
    internal fun openHandle(
        operationName: String,
        operation: NativeStreamOpenOperationProto,
    ): Long = client.openHandle(operationName, operation)

    /** Releases a session [openHandle] returned. This operation is idempotent. */
    internal fun closeHandle(handle: Long) {
        client.streamClose(handle)
    }
}

internal class NativeCryptoClient(
    private val bridge: NativeCryptoBridge,
    private val requiredCapabilitiesMask: Long = bridge.requiredCapabilitiesMask,
    private val onDiscardedOutputCleared: ((ByteArray) -> Unit)? = null,
) {
    private data class RuntimeInfo(
        val abiVersion: Int,
        val capabilitiesMask: Long,
    )

    private val runtimeInfo: RuntimeInfo by lazy {
        val actualAbiVersion = invokePlatform("bootstrap.abi") {
            bridge.abiVersion()
        }
        if (actualAbiVersion != NativeCrypto.EXPECTED_ABI_VERSION) {
            throw NativeCryptoException(
                operation = "bootstrap.abi",
                code = NativeCryptoErrorCode.ABI_MISMATCH,
            )
        }

        val actualCapabilities = invokePlatform("bootstrap.capabilities") {
            bridge.capabilities()
        }
        if (actualCapabilities and requiredCapabilitiesMask != requiredCapabilitiesMask) {
            throw NativeCryptoException(
                operation = "bootstrap.capabilities",
                code = NativeCryptoErrorCode.MISSING_CAPABILITY,
            )
        }
        RuntimeInfo(actualAbiVersion, actualCapabilities)
    }

    val abiVersion: Int
        get() = runtimeInfo.abiVersion

    val capabilities: Set<NativeCryptoCapability>
        get() = NativeCryptoCapability.entries
            .filterTo(linkedSetOf()) { capability ->
                runtimeInfo.capabilitiesMask and capability.bit != 0L
            }

    fun ensureReady() {
        runtimeInfo
    }

    fun call(
        operationName: String,
        operation: NativeRequestOperationProto,
    ): NativeResponseResultProto {
        ensureReady()
        val request = encodeEnvelope(
            operation = operationName,
            value = NativeRequestProto(
                protocolVersion = NativeCrypto.PROTOCOL_VERSION,
                operation = operation,
            ),
        )
        val response = invokePlatform(operationName) {
            try {
                bridge.call(request)
            } finally {
                request.fill(0)
            }
        }
        return decodeResponse(
            expectedOperation = operationName,
            response = response,
            requireResult = true,
        ) ?: throw malformedResponse(operationName)
    }

    fun callInt32(
        operationName: String,
        operation: NativeRequestOperationProto,
    ): Int = requireResultType<Int32ResultProto>(
        operation = operationName,
        result = call(operationName, operation),
    ).value

    fun callHandle(
        operationName: String,
        operation: NativeRequestOperationProto,
    ): Long = requireHandle(
        operation = operationName,
        result = call(operationName, operation),
    )

    fun randomInt(exclusiveUpperBound: Int): Int {
        ensureReady()
        val result = invokePlatform(RANDOM_INT_OPERATION) {
            bridge.randomInt(exclusiveUpperBound)
        }
        val statusCode = result.nativeCryptoFastStatusCode()
        if (statusCode != 0) {
            val code = NativeCryptoErrorCode.fromWireValue(statusCode)
                ?: NativeCryptoErrorCode.INTERNAL
            throw NativeCryptoException(RANDOM_INT_OPERATION, code)
        }
        val value = result.nativeCryptoIntValue()
        if (exclusiveUpperBound > 0 && value !in 0 until exclusiveUpperBound) {
            throw malformedResponse(RANDOM_INT_OPERATION)
        }
        return value
    }

    fun aesCbcPkcs7HmacSha256EncryptFast(
        encryptionKey: ByteArray,
        macKey: ByteArray,
        iv: ByteArray,
        plaintext: ByteArray,
        ciphertextOutput: ByteArray,
        macOutput: ByteArray,
    ): Int = clearFastOutputsOnFailure(ciphertextOutput, macOutput) {
        ensureReady()
        ensureFastOutputsNotAliased(
            operation = AES_CBC_HMAC_SHA256_ENCRYPT_OPERATION,
            outputs = arrayOf(ciphertextOutput, macOutput),
            inputs = arrayOf(encryptionKey, macKey, iv, plaintext),
        )
        val result = invokePlatform(AES_CBC_HMAC_SHA256_ENCRYPT_OPERATION) {
            bridge.aesCbcPkcs7HmacSha256Encrypt(
                encryptionKey = encryptionKey,
                macKey = macKey,
                iv = iv,
                plaintext = plaintext,
                ciphertextOutput = ciphertextOutput,
                macOutput = macOutput,
            )
        }
        decodeFastResult(
            operation = AES_CBC_HMAC_SHA256_ENCRYPT_OPERATION,
            result = result,
            outputCapacity = ciphertextOutput.size,
            exactOutputLength = ciphertextOutput.size,
        )
    }

    fun aesCbcPkcs7HmacSha256DecryptFast(
        encryptionKey: ByteArray,
        macKey: ByteArray,
        iv: ByteArray,
        ciphertext: ByteArray,
        expectedMac: ByteArray,
        plaintextOutput: ByteArray,
    ): Int = clearFastOutputsOnFailure(plaintextOutput) {
        ensureReady()
        ensureFastOutputsNotAliased(
            operation = AES_CBC_HMAC_SHA256_DECRYPT_OPERATION,
            outputs = arrayOf(plaintextOutput),
            inputs = arrayOf(encryptionKey, macKey, iv, ciphertext, expectedMac),
        )
        val result = invokePlatform(AES_CBC_HMAC_SHA256_DECRYPT_OPERATION) {
            bridge.aesCbcPkcs7HmacSha256Decrypt(
                encryptionKey = encryptionKey,
                macKey = macKey,
                iv = iv,
                ciphertext = ciphertext,
                expectedMac = expectedMac,
                plaintextOutput = plaintextOutput,
            )
        }
        decodeFastResult(
            operation = AES_CBC_HMAC_SHA256_DECRYPT_OPERATION,
            result = result,
            outputCapacity = plaintextOutput.size,
            exactOutputLength = null,
        )
    }

    /**
     * SHA-256 of `prefix ‖ data` in one direct call; null where the library lacks it
     * ([NativeCryptoCapability.SHA256_PREFIXED_FAST_PATH]), which is then not called, or answers
     * UNSUPPORTED_OPERATION.
     */
    fun sha256PrefixedFast(
        prefix: ByteArray,
        data: ByteArray,
    ): ByteArray? {
        ensureReady()
        if (runtimeInfo.capabilitiesMask and NativeCryptoCapability.SHA256_PREFIXED_FAST_PATH.bit == 0L) return null
        val digest = ByteArray(SHA256_BYTES)
        return clearFastOutputsOnFailure(digest) {
            val result = invokePlatform(SHA256_PREFIXED_OPERATION) {
                bridge.sha256Prefixed(prefix = prefix, data = data, digestOutput = digest)
            }
            if (result.nativeCryptoFastStatusCode() == NativeCryptoErrorCode.UNSUPPORTED_OPERATION.wireValue) {
                // What a bridge may have written before it answered is discarded.
                clearDiscardedOutput(digest)
                null
            } else {
                decodeFastResult(
                    operation = SHA256_PREFIXED_OPERATION,
                    result = result,
                    outputCapacity = SHA256_BYTES,
                    exactOutputLength = SHA256_BYTES,
                )
                digest
            }
        }
    }

    fun openSession(
        operationName: String,
        operation: NativeStreamOpenOperationProto,
    ): NativeCryptoSession = NativeCryptoSessionImpl(
        client = this,
        handle = openHandle(operationName, operation),
    )

    fun openHandle(
        operationName: String,
        operation: NativeStreamOpenOperationProto,
    ): Long {
        ensureReady()
        val request = encodeEnvelope(
            operation = operationName,
            value = NativeStreamOpenRequestProto(
                protocolVersion = NativeCrypto.PROTOCOL_VERSION,
                operation = operation,
            ),
        )
        val response = invokePlatform(operationName) {
            try {
                bridge.streamOpen(request)
            } finally {
                request.fill(0)
            }
        }
        return requireHandle(
            operation = operationName,
            result = decodeResponse(
                expectedOperation = operationName,
                response = response,
                requireResult = true,
            ),
        )
    }

    internal fun streamUpdate(handle: Long, input: ByteArray): ByteArray {
        ensureEnvelopeSize("stream.update", input)
        val response = invokePlatform("stream.update") {
            bridge.streamUpdate(handle, input)
        }
        return when (
            val result = decodeResponse(
                expectedOperation = "stream.update",
                response = response,
                requireResult = false,
            )
        ) {
            null -> ByteArray(0)
            is BytesResultProto -> result.value
            else -> throw malformedResponse("stream.update")
        }
    }

    internal fun streamDrain(handle: Long): ByteArray {
        val operation = "open_pgp_stream_drain"
        val result = call(
            operationName = operation,
            operation = OpenPgpStreamDrainOperationProto(OpenPgpStreamDrainRequestProto(handle)),
        )
        val output = requireResultType<BytesResultProto>(operation, result).value
        if (output.size > NATIVE_CRYPTO_STREAM_CHUNK_BYTES) {
            clearDiscardedOutput(output)
            throw malformedResponse(operation)
        }
        return output
    }

    internal fun streamFinish(handle: Long): ByteArray {
        val response = invokePlatform("stream.finish") {
            bridge.streamFinish(handle)
        }
        return when (
            val result = decodeResponse(
                expectedOperation = "stream.finish",
                response = response,
                requireResult = true,
            )
        ) {
            is BytesResultProto -> result.value
            else -> throw malformedResponse("stream.finish")
        }
    }

    internal fun streamClose(handle: Long) {
        val response = invokePlatform("stream.close") {
            bridge.streamClose(handle)
        }
        when (
            val result = decodeResponse(
                expectedOperation = "stream.close",
                response = response,
                requireResult = false,
            )
        ) {
            null -> Unit
            is BytesResultProto -> if (result.value.isNotEmpty()) {
                clearDiscardedOutput(result.value)
                throw malformedResponse("stream.close")
            }

            else -> throw malformedResponse("stream.close")
        }
    }

    internal fun clearDiscardedOutput(output: ByteArray) {
        output.fill(0)
        onDiscardedOutputCleared?.invoke(output)
    }

    private inline fun <reified T> encodeEnvelope(
        operation: String,
        value: T,
    ): ByteArray {
        val encoded = try {
            ProtoBuf.encodeToByteArray(value)
        } catch (_: SerializationException) {
            throw NativeCryptoException(operation, NativeCryptoErrorCode.INTERNAL)
        }
        try {
            ensureEnvelopeSize(operation, encoded)
        } catch (failure: Throwable) {
            encoded.fill(0)
            throw failure
        }
        return encoded
    }

    internal fun decodeResponse(
        expectedOperation: String,
        response: ByteArray,
        requireResult: Boolean,
    ): NativeResponseResultProto? {
        var ownedResult: NativeResponseResultProto? = null
        return try {
            ensureEnvelopeSize(expectedOperation, response)
            val decoded = try {
                ProtoBuf.decodeFromByteArray<NativeResponseProto>(response)
            } catch (_: SerializationException) {
                throw malformedResponse(expectedOperation)
            } catch (_: IllegalArgumentException) {
                throw malformedResponse(expectedOperation)
            }
            ownedResult = decoded.result

            if (decoded.protocolVersion != NativeCrypto.PROTOCOL_VERSION) {
                throw NativeCryptoException(
                    operation = expectedOperation,
                    code = NativeCryptoErrorCode.UNSUPPORTED_PROTOCOL,
                )
            }
            val status = decoded.status ?: throw malformedResponse(expectedOperation)
            if (status.code != NativeErrorCodeProto.OK) {
                throw NativeCryptoException(expectedOperation, status.code.toErrorCode())
            }
            if (requireResult && ownedResult == null) {
                throw malformedResponse(expectedOperation)
            }
            ownedResult.also { ownedResult = null }
        } finally {
            try {
                clearDiscardedResult(ownedResult)
            } finally {
                response.fill(0)
            }
        }
    }

    private inline fun <reified T : NativeResponseResultProto> requireResultType(
        operation: String,
        result: NativeResponseResultProto?,
    ): T {
        if (result is T) return result
        clearDiscardedResult(result)
        throw malformedResponse(operation)
    }

    private fun requireHandle(
        operation: String,
        result: NativeResponseResultProto?,
    ): Long {
        val handle = requireResultType<UInt64ResultProto>(operation, result).value
        if (handle == 0L) {
            throw malformedResponse(operation)
        }
        return handle
    }

    private fun clearDiscardedResult(result: NativeResponseResultProto?) {
        when (result) {
            is BytesResultProto -> clearDiscardedOutput(result.value)
            is Int32ResultProto,
            is UInt64ResultProto,
            null,
            -> Unit
        }
    }

    private fun ensureEnvelopeSize(operation: String, value: ByteArray) {
        if (value.size > NativeCrypto.MAX_CONTROL_ENVELOPE_BYTES) {
            throw NativeCryptoException(operation, NativeCryptoErrorCode.RESOURCE_LIMIT)
        }
    }

    /** The native fast path writes into pinned output arrays, so aliasing would corrupt inputs. */
    private fun ensureFastOutputsNotAliased(
        operation: String,
        outputs: Array<ByteArray>,
        inputs: Array<ByteArray>,
    ) {
        for (index in outputs.indices) {
            val output = outputs[index]
            val aliased = inputs.any { input -> input === output } ||
                (index + 1 until outputs.size).any { otherIndex -> outputs[otherIndex] === output }
            if (aliased) {
                throw NativeCryptoException(operation, NativeCryptoErrorCode.INVALID_ARGUMENT)
            }
        }
    }

    private fun decodeFastResult(
        operation: String,
        result: Long,
        outputCapacity: Int,
        exactOutputLength: Int?,
    ): Int {
        val statusCode = result.nativeCryptoFastStatusCode()
        if (statusCode != 0) {
            val code = NativeCryptoErrorCode.fromWireValue(statusCode)
                ?: NativeCryptoErrorCode.INTERNAL
            throw NativeCryptoException(operation, code)
        }
        val outputLength = result.nativeCryptoFastOutputLength()
        if (
            outputLength < 0 ||
            outputLength > outputCapacity ||
            (exactOutputLength != null && outputLength != exactOutputLength)
        ) {
            throw malformedResponse(operation)
        }
        return outputLength
    }

    private inline fun <T> clearFastOutputsOnFailure(
        first: ByteArray,
        second: ByteArray,
        block: () -> T,
    ): T {
        var succeeded = false
        return try {
            block().also { succeeded = true }
        } finally {
            if (!succeeded) {
                first.fill(0)
                second.fill(0)
            }
        }
    }

    private inline fun <T> clearFastOutputsOnFailure(
        output: ByteArray,
        block: () -> T,
    ): T {
        var succeeded = false
        return try {
            block().also { succeeded = true }
        } finally {
            if (!succeeded) {
                output.fill(0)
            }
        }
    }

    private inline fun <T> invokePlatform(
        operation: String,
        block: () -> T,
    ): T = try {
        block()
    } catch (e: NativeCryptoException) {
        throw e
    } catch (ignored: NativeCryptoPlatformException) {
        // Platform diagnostics can contain sensitive paths;
        // retain only the stable error code.
        throw NativeCryptoException(operation, ignored.code)
    } catch (_: Exception) {
        throw NativeCryptoException(operation, NativeCryptoErrorCode.INTERNAL)
    }

    private fun malformedResponse(operation: String): NativeCryptoException = NativeCryptoException(
        operation = operation,
        code = NativeCryptoErrorCode.MALFORMED_RESPONSE,
    )

    private companion object {
        const val RANDOM_INT_OPERATION: String = "random_int"
        const val AES_CBC_HMAC_SHA256_ENCRYPT_OPERATION: String =
            "aes_cbc_pkcs7_hmac_sha256_encrypt"
        const val AES_CBC_HMAC_SHA256_DECRYPT_OPERATION: String =
            "aes_cbc_pkcs7_hmac_sha256_decrypt"
        const val SHA256_PREFIXED_OPERATION: String = "sha256_prefixed"
        const val SHA256_BYTES: Int = 32
    }
}

public interface NativeCryptoSession : AutoCloseable {
    /** Updates this session. Callers must externally serialize access to a session. */
    public fun update(
        data: ByteArray,
        offset: Int = 0,
        length: Int = data.size - offset,
    ): ByteArray

    /** Drains OpenPGP decryption output after signaling input EOF. */
    public fun drain(): ByteArray = throw NativeCryptoException(
        "open_pgp_stream_drain",
        NativeCryptoErrorCode.INVALID_SESSION,
    )

    /** Finishes and consumes this session. */
    public fun finish(): ByteArray

    /** Releases this session. This operation is idempotent. */
    override fun close()
}

private class NativeCryptoSessionImpl(
    private val client: NativeCryptoClient,
    private val handle: Long,
) : NativeCryptoSession {
    private var consumed = false
    private var closeAcknowledged = false

    override fun update(
        data: ByteArray,
        offset: Int,
        length: Int,
    ): ByteArray {
        checkOpen("stream.update")
        require(offset >= 0 && length >= 0 && offset <= data.size - length) {
            "Invalid native crypto stream range"
        }
        if (length > NATIVE_CRYPTO_STREAM_CHUNK_BYTES) {
            throw NativeCryptoException("stream.update", NativeCryptoErrorCode.RESOURCE_LIMIT)
        }
        val ownedInput = if (offset == 0 && length == data.size) {
            null
        } else {
            data.copyOfRange(offset, offset + length)
        }
        return try {
            client.streamUpdate(handle, ownedInput ?: data)
        } finally {
            ownedInput?.fill(0)
        }
    }

    override fun drain(): ByteArray {
        checkOpen("open_pgp_stream_drain")
        return client.streamDrain(handle)
    }

    override fun finish(): ByteArray {
        checkOpen("stream.finish")
        consumed = true
        var primaryFailure: Throwable? = null
        var output: ByteArray? = null
        val result = try {
            client.streamFinish(handle).also { result -> output = result }
        } catch (t: Throwable) {
            primaryFailure = t
            throw t
        } finally {
            try {
                client.streamClose(handle)
                closeAcknowledged = true
            } catch (closeFailure: Throwable) {
                if (primaryFailure != null) {
                    primaryFailure.addSuppressed(closeFailure)
                } else {
                    output?.let(client::clearDiscardedOutput)
                    primaryFailure = closeFailure
                }
            }
        }
        primaryFailure?.let { throw it }
        return result
    }

    override fun close() {
        if (closeAcknowledged) return
        consumed = true
        client.streamClose(handle)
        closeAcknowledged = true
    }

    private fun checkOpen(operation: String) {
        if (consumed) {
            throw NativeCryptoException(operation, NativeCryptoErrorCode.INVALID_SESSION)
        }
    }

}
