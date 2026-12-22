@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package com.artemchep.keyguard.nativecrypto

import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.protobuf.ProtoBuf

public enum class NativeArgon2Mode {
    ARGON2_D,
    ARGON2_I,
    ARGON2_ID,
}

public enum class NativeArgon2Version {
    VERSION_1_0,
    VERSION_1_3,
}

public enum class NativeStreamCipherAlgorithm {
    SALSA20,
    CHACHA20,
}

public enum class NativeHashAlgorithm {
    SHA_1,
    SHA_256,
    SHA_512,
    MD5,
}

public enum class NativeRsaOaepHash {
    SHA_1,
    SHA_256,
}

public data class NativeAesCbcHmacSha256Result(
    val ciphertext: ByteArray,
    val mac: ByteArray,
)

/** An RFC 8032 Ed25519 key pair. */
public class NativeEd25519KeyPair(
    /** The 32-byte private key: the RFC 8032 seed. */
    val privateKey: ByteArray,
    /** The 32-byte encoded public key. */
    val publicKey: ByteArray,
)

/** A FIPS 203 ML-KEM-1024 key pair. */
public class NativeMlKemKeyPair(
    /** The 3168-byte decapsulation key. */
    val privateKey: ByteArray,
    /** The 1568-byte encapsulation key. */
    val publicKey: ByteArray,
)

/** A secret encapsulated with ML-KEM-1024: its 1568-byte [ciphertext] and the 32-byte [sharedSecret]. */
public class NativeMlKemEncapsulation(
    val ciphertext: ByteArray,
    val sharedSecret: ByteArray,
)

/** A kind of public key that [NativeCryptoPrimitives.isUsablePublicKey] checks. */
public enum class NativePublicKeyKind {
    /** Usable if it is the canonical encoding of a curve point that is not of small order. */
    ED25519,

    /**
     * Usable if it is the canonical encoding of u, its top bit clear and u below p, and not of
     * small order on the curve or its twist.
     */
    X25519,

    /** Usable if it passes the encapsulation key check of FIPS 203, section 7.2. */
    ML_KEM_1024,
}

/**
 * The Argon2id cost of a secret wrapped under the app password. A new wrapping takes no less than
 * [MIN_MEMORY_KIB] KiB, [MIN_ITERATIONS] passes and [MIN_PARALLELISM] lanes; opening does not
 * check that floor, so that it may rise. Both refuse more than [MAX_MEMORY_KIB] KiB,
 * [MAX_ITERATIONS] passes or [MAX_PARALLELISM] lanes, or memory times passes above [MAX_COST],
 * before Argon2id runs.
 */
public class NativePasswordWrapCost(
    val memoryKib: Int = MIN_MEMORY_KIB,
    val iterations: Int = MIN_ITERATIONS,
    val parallelism: Int = MIN_PARALLELISM,
) {
    public companion object {
        public const val MIN_MEMORY_KIB: Int = 64 * 1024
        public const val MIN_ITERATIONS: Int = 3
        public const val MIN_PARALLELISM: Int = 4
        public const val MAX_MEMORY_KIB: Int = 1024 * 1024
        public const val MAX_ITERATIONS: Int = 10_000
        public const val MAX_PARALLELISM: Int = 64

        /** 16 times the least cost, in KiB times passes. */
        public const val MAX_COST: Long = 16L * MIN_MEMORY_KIB * MIN_ITERATIONS
    }
}

/**
 * What is stored beside a secret wrapped under the app password: the 16-byte [salt] the wrapping
 * drew, and its [cost].
 */
public class NativePasswordWrapParameters(
    val salt: ByteArray,
    val cost: NativePasswordWrapCost,
) {
    public companion object {
        public const val SALT_BYTES: Int = 16
    }
}

/** A secret wrapped under the app password: [wrapped], and the [parameters] to store beside it. */
public class NativePasswordWrapping(
    val parameters: NativePasswordWrapParameters,
    val wrapped: ByteArray,
)

public interface NativeAesCbcPkcs7HmacSha256EncryptSession : AutoCloseable {
    /** Encrypts and authenticates the next plaintext chunk. */
    public fun update(
        data: ByteArray,
        offset: Int = 0,
        length: Int = data.size - offset,
    ): ByteArray

    /** Finishes encryption and returns the final ciphertext block and MAC. */
    public fun finish(): NativeAesCbcHmacSha256Result

    /** Releases this session. This operation is idempotent. */
    override fun close()
}

/**
 * Incrementally decrypts AES-CBC ciphertext authenticated with HMAC-SHA256.
 *
 * Plaintext returned by [updateProvisional] is not authenticated. It must not be parsed,
 * displayed, executed, or permanently committed until [authenticateAndFinish] returns
 * successfully. If authentication or finalization fails, callers must discard all previously
 * returned provisional plaintext.
 */
public interface NativeAesCbcPkcs7HmacSha256DecryptSession : AutoCloseable {
    /**
     * Decrypts the next ciphertext chunk.
     *
     * The returned plaintext is provisional and attacker-controlled until
     * [authenticateAndFinish] succeeds.
     */
    public fun updateProvisional(
        data: ByteArray,
        offset: Int = 0,
        length: Int = data.size - offset,
    ): ByteArray

    /**
     * Verifies the HMAC before validating the final encrypted block.
     *
     * A successful return authenticates all plaintext previously returned by
     * [updateProvisional] and returns the final plaintext bytes.
     */
    public fun authenticateAndFinish(): ByteArray

    /**
     * Releases this session without authenticating it.
     *
     * Previously returned provisional plaintext remains unauthenticated.
     */
    override fun close()
}

public object NativeCryptoPrimitives {
    public fun hkdfSha256(
        seed: ByteArray,
        salt: ByteArray? = null,
        info: ByteArray? = null,
        length: Int = DEFAULT_KDF_OUTPUT_BYTES,
    ): ByteArray {
        require(length in 0..HKDF_SHA256_MAX_LENGTH) {
            "HKDF-SHA256 output length must be in 0..$HKDF_SHA256_MAX_LENGTH"
        }
        return NativeCrypto.call(
            operationName = "hkdf_sha256",
            operation = HkdfSha256OperationProto(
                HkdfSha256RequestProto(
                    seed = seed,
                    salt = salt,
                    info = info,
                    length = length,
                ),
            ),
        ).requireBytes("hkdf_sha256")
            .requireNativeCryptoOutputSize("hkdf_sha256", length)
    }

    public fun pbkdf2Sha256(
        seed: ByteArray,
        salt: ByteArray,
        iterations: Int = 1,
        length: Int = DEFAULT_KDF_OUTPUT_BYTES,
    ): ByteArray {
        require(iterations > 0) { "PBKDF2 iterations must be positive" }
        require(length >= 0) { "PBKDF2 output length must not be negative" }
        return NativeCrypto.call(
            operationName = "pbkdf2_sha256",
            operation = Pbkdf2Sha256OperationProto(
                Pbkdf2Sha256RequestProto(
                    seed = seed,
                    salt = salt,
                    iterations = iterations,
                    length = length,
                ),
            ),
        ).requireBytes("pbkdf2_sha256")
            .requireNativeCryptoOutputSize("pbkdf2_sha256", length)
    }

    public fun argon2(
        mode: NativeArgon2Mode,
        seed: ByteArray,
        salt: ByteArray,
        iterations: Int,
        memoryKb: Int,
        parallelism: Int,
        length: Int = DEFAULT_KDF_OUTPUT_BYTES,
        version: NativeArgon2Version = NativeArgon2Version.VERSION_1_3,
        secret: ByteArray? = null,
        associatedData: ByteArray? = null,
    ): ByteArray {
        require(iterations > 0) { "Argon2 iterations must be positive" }
        require(memoryKb >= 0) { "Argon2 memory must not be negative" }
        require(parallelism > 0) { "Argon2 parallelism must be positive" }
        require(length >= ARGON2_MIN_OUTPUT_LENGTH) {
            "Argon2 output length must be at least $ARGON2_MIN_OUTPUT_LENGTH bytes"
        }
        return NativeCrypto.call(
            operationName = "argon2",
            operation = Argon2OperationProto(
                Argon2RequestProto(
                    mode = when (mode) {
                        NativeArgon2Mode.ARGON2_D -> Argon2ModeProto.D
                        NativeArgon2Mode.ARGON2_I -> Argon2ModeProto.I
                        NativeArgon2Mode.ARGON2_ID -> Argon2ModeProto.ID
                    },
                    seed = seed,
                    salt = salt,
                    iterations = iterations,
                    memoryKib = memoryKb,
                    parallelism = parallelism,
                    length = length,
                    version = when (version) {
                        NativeArgon2Version.VERSION_1_0 -> 0x10
                        NativeArgon2Version.VERSION_1_3 -> 0
                    },
                    secret = secret,
                    associatedData = associatedData,
                ),
            ),
        ).requireBytes("argon2")
            .requireNativeCryptoOutputSize("argon2", length)
    }

    public fun randomBytes(length: Int): ByteArray {
        require(length >= 0) { "Random byte count must not be negative" }
        if (length <= NATIVE_CRYPTO_INLINE_DATA_BYTES) {
            return requestRandomBytes(length)
        }

        val result = ByteArray(length)
        return try {
            var offset = 0
            while (offset < result.size) {
                val chunkLength = minOf(NATIVE_CRYPTO_INLINE_DATA_BYTES, result.size - offset)
                val chunk = requestRandomBytes(chunkLength)
                try {
                    chunk.copyInto(result, destinationOffset = offset)
                } finally {
                    chunk.fill(0)
                }
                offset += chunkLength
            }
            result
        } catch (failure: Throwable) {
            result.fill(0)
            throw failure
        }
    }

    private fun requestRandomBytes(length: Int): ByteArray {
        val result = NativeCrypto.call(
            operationName = "random_bytes",
            operation = RandomBytesOperationProto(RandomBytesRequestProto(length)),
        ).requireBytes("random_bytes")
        return result.requireNativeCryptoOutputSize("random_bytes", length)
    }

    public fun randomInt(): Int = NativeCrypto.randomInt(exclusiveUpperBound = 0)

    public fun randomInt(until: Int): Int {
        require(until > 0) { "Random upper bound must be positive" }
        return NativeCrypto.randomInt(exclusiveUpperBound = until)
    }

    public fun hmac(
        key: ByteArray,
        data: ByteArray,
        algorithm: NativeHashAlgorithm,
    ): ByteArray {
        val proto = algorithm.toProto()
        val expectedOutputSize = algorithm.outputSizeBytes()
        if (shouldUseOneShotHmac(key.size, data.size)) {
            return NativeCrypto.call(
                operationName = "hmac",
                operation = HmacOperationProto(
                    HmacRequestProto(
                        algorithm = proto,
                        key = key,
                        data = data,
                    ),
                ),
            ).requireBytes("hmac")
                .requireNativeCryptoOutputSize("hmac", expectedOutputSize)
        }

        val streamKey = if (key.size > NATIVE_CRYPTO_INLINE_DATA_BYTES) {
            digest(algorithm, key)
        } else {
            key
        }
        return try {
            collectNativeStreamToExpectedSize(
                input = data,
                operation = "hmac",
                destination = ByteArray(expectedOutputSize),
                openSession = { openHmacSession(proto, streamKey) },
            )
        } finally {
            if (streamKey !== key) streamKey.fill(0)
        }
    }

    public fun createHmac(
        key: ByteArray,
        algorithm: NativeHashAlgorithm,
    ): NativeCryptoSession {
        val streamKey = if (key.size > NATIVE_CRYPTO_INLINE_DATA_BYTES) {
            digest(algorithm, key)
        } else {
            key
        }
        return try {
            ExpectedFinalOutputSizeSession(
                operation = "hmac.stream_finish",
                expectedSize = algorithm.outputSizeBytes(),
                openSession = { openHmacSession(algorithm.toProto(), streamKey) },
            )
        } finally {
            if (streamKey !== key) streamKey.fill(0)
        }
    }

    public fun createHmacSha256(key: ByteArray): NativeCryptoSession =
        createHmac(key, NativeHashAlgorithm.SHA_256)

    /**
     * Opens an incremental digest session.
     *
     * Updates return no output; [NativeCryptoSession.finish] returns the final
     * digest and closes the native session.
     */
    public fun createDigest(
        algorithm: NativeHashAlgorithm,
    ): NativeCryptoSession = ExpectedFinalOutputSizeSession(
        operation = "digest.stream_finish",
        expectedSize = algorithm.outputSizeBytes(),
        openSession = { openDigestSession(algorithm.toProto()) },
    )

    public fun createSha256(): NativeCryptoSession =
        createDigest(NativeHashAlgorithm.SHA_256)

    public fun sha1(data: ByteArray): ByteArray = digest(NativeHashAlgorithm.SHA_1, data)

    public fun sha256(data: ByteArray): ByteArray = digest(NativeHashAlgorithm.SHA_256, data)

    public fun sha512(data: ByteArray): ByteArray = digest(NativeHashAlgorithm.SHA_512, data)

    public fun md5(data: ByteArray): ByteArray = digest(NativeHashAlgorithm.MD5, data)

    public fun aesEcbNoPaddingEncrypt(
        key: ByteArray,
        data: ByteArray,
    ): ByteArray {
        requireValidAesKey(key)
        require(data.size % AES_BLOCK_BYTES == 0) {
            "AES-ECB input must contain complete blocks"
        }
        return processAesEcbChunks(
            operationName = "aes_ecb_no_padding_encrypt",
            data = data,
        ) { chunk ->
            NativeCrypto.call(
                operationName = "aes_ecb_no_padding_encrypt",
                operation = AesEcbNoPaddingEncryptOperationProto(
                    AesEcbNoPaddingEncryptRequestProto(key = key, data = chunk),
                ),
            ).requireBytes("aes_ecb_no_padding_encrypt")
        }
    }

    /** Applies AES-ECB encryption repeatedly without crossing the native boundary per round. */
    public fun aesEcbNoPaddingTransform(
        key: ByteArray,
        data: ByteArray,
        rounds: Int,
    ): ByteArray {
        require(rounds >= 0) { "AES-ECB transform rounds must not be negative" }
        if (rounds > MAX_AES_TRANSFORM_ROUNDS) {
            throw NativeCryptoException(
                operation = "aes_ecb_no_padding_transform",
                code = NativeCryptoErrorCode.RESOURCE_LIMIT,
            )
        }
        // Zero rounds is an identity transform regardless of key and data shape.
        if (rounds == 0) {
            return data.copyOf()
        }
        requireValidAesKey(key)
        require(data.size % AES_BLOCK_BYTES == 0) {
            "AES-ECB transform input must contain complete blocks"
        }
        val work = rounds.toLong() * (data.size / AES_BLOCK_BYTES)
        if (work > MAX_AES_TRANSFORM_BLOCK_ROUNDS) {
            throw NativeCryptoException(
                operation = "aes_ecb_no_padding_transform",
                code = NativeCryptoErrorCode.RESOURCE_LIMIT,
            )
        }

        return processAesEcbChunks(
            operationName = "aes_ecb_no_padding_transform",
            data = data,
        ) { chunk ->
            NativeCrypto.call(
                operationName = "aes_ecb_no_padding_transform",
                operation = AesEcbNoPaddingTransformOperationProto(
                    AesEcbNoPaddingTransformRequestProto(
                        key = key,
                        data = chunk,
                        rounds = rounds,
                    ),
                ),
            ).requireBytes("aes_ecb_no_padding_transform")
        }
    }

    public fun aesCbcPkcs7Encrypt(
        key: ByteArray,
        iv: ByteArray,
        data: ByteArray,
    ): ByteArray = aesCbcPkcs7(
        direction = CipherDirectionProto.ENCRYPT,
        key = key,
        iv = iv,
        data = data,
    )

    public fun aesCbcPkcs7Decrypt(
        key: ByteArray,
        iv: ByteArray,
        data: ByteArray,
    ): ByteArray = aesCbcPkcs7(
        direction = CipherDirectionProto.DECRYPT,
        key = key,
        iv = iv,
        data = data,
    )

    /**
     * Encrypts and authenticates a Bitwarden-compatible `iv || ciphertext` frame in one native
     * call, using caller-owned fixed-shape output buffers at the platform boundary.
     */
    public fun aesCbcPkcs7HmacSha256Encrypt(
        encryptionKey: ByteArray,
        macKey: ByteArray,
        iv: ByteArray,
        plaintext: ByteArray,
    ): NativeAesCbcHmacSha256Result {
        requireValidAesKey(encryptionKey)
        require(iv.size == AES_BLOCK_BYTES) { "AES-CBC IV must be 16 bytes" }
        val ciphertext = ByteArray(aesCbcHmacEncryptedSize(plaintext.size))
        val mac = ByteArray(HMAC_SHA256_BYTES)
        return try {
            NativeCrypto.aesCbcPkcs7HmacSha256EncryptFast(
                encryptionKey = encryptionKey,
                macKey = macKey,
                iv = iv,
                plaintext = plaintext,
                ciphertextOutput = ciphertext,
                macOutput = mac,
            )
            NativeAesCbcHmacSha256Result(ciphertext = ciphertext, mac = mac)
        } catch (failure: Throwable) {
            ciphertext.fill(0)
            mac.fill(0)
            throw failure
        }
    }

    /**
     * Authenticates `iv || ciphertext` before validating or decrypting the CBC payload.
     *
     * The ciphertext shape is deliberately not validated here: the MAC check must run first so
     * that malformed attacker-supplied ciphertext fails with [NativeCryptoErrorCode.AUTHENTICATION_FAILED].
     */
    public fun aesCbcPkcs7HmacSha256Decrypt(
        encryptionKey: ByteArray,
        macKey: ByteArray,
        iv: ByteArray,
        ciphertext: ByteArray,
        expectedMac: ByteArray,
    ): ByteArray {
        requireValidAesKey(encryptionKey)
        require(iv.size == AES_BLOCK_BYTES) { "AES-CBC IV must be 16 bytes" }
        val plaintextOutput = ByteArray(ciphertext.size)
        return try {
            val plaintextLength = NativeCrypto.aesCbcPkcs7HmacSha256DecryptFast(
                encryptionKey = encryptionKey,
                macKey = macKey,
                iv = iv,
                ciphertext = ciphertext,
                expectedMac = expectedMac,
                plaintextOutput = plaintextOutput,
            )
            if (plaintextLength >= ciphertext.size) {
                throw NativeCryptoException(
                    operation = AES_CBC_HMAC_SHA256_DECRYPT_OPERATION,
                    code = NativeCryptoErrorCode.MALFORMED_RESPONSE,
                )
            }
            plaintextOutput.copyOf(plaintextLength)
        } finally {
            plaintextOutput.fill(0)
        }
    }

    public fun createAesCbcPkcs7Encryptor(
        key: ByteArray,
        iv: ByteArray,
    ): NativeCryptoSession = openAesCbcPkcs7(
        direction = CipherDirectionProto.ENCRYPT,
        key = key,
        iv = iv,
    )

    public fun createAesCbcPkcs7Decryptor(
        key: ByteArray,
        iv: ByteArray,
    ): NativeCryptoSession = openAesCbcPkcs7(
        direction = CipherDirectionProto.DECRYPT,
        key = key,
        iv = iv,
    )

    public fun createTwofishCbcPkcs7Encryptor(
        key: ByteArray,
        iv: ByteArray,
    ): NativeCryptoSession = openTwofishCbcPkcs7(
        direction = CipherDirectionProto.ENCRYPT,
        key = key,
        iv = iv,
    )

    public fun createTwofishCbcPkcs7Decryptor(
        key: ByteArray,
        iv: ByteArray,
    ): NativeCryptoSession = openTwofishCbcPkcs7(
        direction = CipherDirectionProto.DECRYPT,
        key = key,
        iv = iv,
    )

    public fun createAesCbcPkcs7HmacSha256Encryptor(
        encryptionKey: ByteArray,
        macKey: ByteArray,
        iv: ByteArray,
    ): NativeAesCbcPkcs7HmacSha256EncryptSession {
        requireValidAesKey(encryptionKey)
        require(iv.size == AES_BLOCK_BYTES) { "AES-CBC IV must be 16 bytes" }
        return NativeAesCbcPkcs7HmacSha256EncryptSessionImpl(
            delegate = NativeCrypto.openSession(
                operationName = "aes_cbc_pkcs7_hmac_sha256_encrypt.stream_open",
                operation = AesCbcPkcs7HmacSha256EncryptStreamOpenOperationProto(
                    AesCbcPkcs7HmacSha256EncryptStreamOpenRequestProto(
                        encryptionKey = encryptionKey,
                        macKey = macKey,
                        iv = iv,
                    ),
                ),
            ),
        )
    }

    public fun createAesCbcPkcs7HmacSha256Decryptor(
        encryptionKey: ByteArray,
        macKey: ByteArray,
        iv: ByteArray,
        expectedMac: ByteArray,
    ): NativeAesCbcPkcs7HmacSha256DecryptSession {
        requireValidAesKey(encryptionKey)
        require(iv.size == AES_BLOCK_BYTES) { "AES-CBC IV must be 16 bytes" }
        return NativeAesCbcPkcs7HmacSha256DecryptSessionImpl(
            delegate = NativeCrypto.openSession(
                operationName = "aes_cbc_pkcs7_hmac_sha256_decrypt.stream_open",
                operation = AesCbcPkcs7HmacSha256DecryptStreamOpenOperationProto(
                    AesCbcPkcs7HmacSha256DecryptStreamOpenRequestProto(
                        encryptionKey = encryptionKey,
                        macKey = macKey,
                        iv = iv,
                        expectedMac = expectedMac,
                    ),
                ),
            ),
        )
    }

    public fun rsaOaepDecrypt(
        privateKeyPkcs8: ByteArray,
        ciphertext: ByteArray,
        hash: NativeRsaOaepHash,
    ): ByteArray {
        require(privateKeyPkcs8.isNotEmpty()) { "RSA private key must not be empty" }
        return NativeCrypto.call(
            operationName = "rsa_oaep_decrypt",
            operation = RsaOaepDecryptOperationProto(
                RsaOaepDecryptRequestProto(
                    hash = hash.toProto(),
                    privateKeyPkcs8 = privateKeyPkcs8,
                    ciphertext = ciphertext,
                ),
            ),
        ).requireBytes("rsa_oaep_decrypt")
    }

    public fun rsaOaepEncrypt(
        publicKeySpki: ByteArray,
        plaintext: ByteArray,
        hash: NativeRsaOaepHash,
    ): ByteArray {
        require(publicKeySpki.isNotEmpty()) { "RSA public key must not be empty" }
        return NativeCrypto.call(
            operationName = "rsa_oaep_encrypt",
            operation = RsaOaepEncryptOperationProto(
                RsaOaepEncryptRequestProto(
                    hash = hash.toProto(),
                    publicKeySpki = publicKeySpki,
                    plaintext = plaintext,
                ),
            ),
        ).requireBytes("rsa_oaep_encrypt")
    }

    public fun rsaPublicKeySpkiFromPkcs8(
        privateKeyPkcs8: ByteArray,
    ): ByteArray {
        require(privateKeyPkcs8.isNotEmpty()) { "RSA private key must not be empty" }
        return NativeCrypto.call(
            operationName = "rsa_pkcs8_to_spki",
            operation = RsaPkcs8ToSpkiOperationProto(
                RsaPkcs8ToSpkiRequestProto(
                    privateKeyPkcs8 = privateKeyPkcs8,
                ),
            ),
        ).requireBytes("rsa_pkcs8_to_spki")
    }

    /** Generates a random RFC 8032 Ed25519 key pair. */
    public fun ed25519Generate(): NativeEd25519KeyPair {
        val payload = NativeCrypto.call(
            operationName = ED25519_KEY_GENERATE_OPERATION,
            operation = Ed25519KeyGenerateOperationProto(Ed25519KeyGenerateRequestProto()),
        ).requireBytes(ED25519_KEY_GENERATE_OPERATION)
        val result = decodeNativeCryptoPayload<Ed25519KeyGenerateResultProto>(
            operation = ED25519_KEY_GENERATE_OPERATION,
            payload = payload,
        )
        requireNativeCryptoKeyPairSizes(
            operation = ED25519_KEY_GENERATE_OPERATION,
            privateKey = result.privateKey,
            privateKeySize = ED25519_PRIVATE_KEY_BYTES,
            publicKey = result.publicKey,
            publicKeySize = ED25519_PUBLIC_KEY_BYTES,
        )
        return NativeEd25519KeyPair(
            privateKey = result.privateKey,
            publicKey = result.publicKey,
        )
    }

    /**
     * Signs [data] with an RFC 8032 Ed25519 private key, the 32-byte seed, and
     * returns the 64-byte signature. Signatures are deterministic.
     */
    public fun ed25519Sign(
        privateKey: ByteArray,
        data: ByteArray,
    ): ByteArray {
        require(privateKey.size == ED25519_PRIVATE_KEY_BYTES) {
            "Ed25519 private key must contain $ED25519_PRIVATE_KEY_BYTES bytes"
        }
        val payload = NativeCrypto.call(
            operationName = ED25519_SIGN_OPERATION,
            operation = Ed25519SignOperationProto(
                Ed25519SignRequestProto(
                    privateKey = privateKey,
                    data = data,
                ),
            ),
        ).requireBytes(ED25519_SIGN_OPERATION)
        return decodeNativeCryptoPayload<Ed25519SignResultProto>(ED25519_SIGN_OPERATION, payload)
            .signature
            .requireNativeCryptoOutputSize(ED25519_SIGN_OPERATION, ED25519_SIGNATURE_BYTES)
    }

    /**
     * Verifies an RFC 8032 Ed25519 [signature] of [data] under a 32-byte public key.
     *
     * Verification is strict: S must be below the group order, the public key and R
     * must each be the canonical encoding of a point that is not of small order, and
     * the equation must hold without the cofactor. Returns `false` for any signature
     * that does not verify, including a [publicKey] that is not 32 bytes long or a
     * [signature] that is not 64: a failed decoding, as RFC 8032 has it.
     */
    public fun ed25519Verify(
        publicKey: ByteArray,
        data: ByteArray,
        signature: ByteArray,
    ): Boolean {
        // Answered here, so that bytes of any size never reach the native envelope's limit.
        if (publicKey.size != ED25519_PUBLIC_KEY_BYTES || signature.size != ED25519_SIGNATURE_BYTES) {
            return false
        }
        val payload = NativeCrypto.call(
            operationName = ED25519_VERIFY_OPERATION,
            operation = Ed25519VerifyOperationProto(
                Ed25519VerifyRequestProto(
                    publicKey = publicKey,
                    data = data,
                    signature = signature,
                ),
            ),
        ).requireBytes(ED25519_VERIFY_OPERATION)
        return decodeNativeCryptoPayload<Ed25519VerifyResultProto>(ED25519_VERIFY_OPERATION, payload)
            .valid
    }

    /**
     * RFC 7748 X25519: the 32-byte shared secret of a 32-byte private key and a 32-byte public key.
     * The private key is a raw scalar, as in a [NativeNoiseKeyPair].
     *
     * Throws [NativeCryptoException] with [NativeCryptoErrorCode.INVALID_ARGUMENT] for keys of
     * the wrong size, and with [NativeCryptoErrorCode.AUTHENTICATION_FAILED] for a low-order
     * public key, whose shared secret is all zeros.
     */
    public fun x25519(
        privateKey: ByteArray,
        publicKey: ByteArray,
    ): ByteArray {
        val payload = NativeCrypto.call(
            operationName = X25519_AGREE_OPERATION,
            operation = X25519AgreeOperationProto(
                X25519AgreeRequestProto(
                    privateKey = privateKey,
                    publicKey = publicKey,
                ),
            ),
        ).requireBytes(X25519_AGREE_OPERATION)
        return decodeNativeCryptoPayload<X25519AgreeResultProto>(X25519_AGREE_OPERATION, payload)
            .sharedSecret
            .requireNativeCryptoOutputSize(X25519_AGREE_OPERATION, X25519_SHARED_SECRET_BYTES)
    }

    /** Generates a random FIPS 203 ML-KEM-1024 key pair. */
    public fun mlKemGenerate(): NativeMlKemKeyPair {
        val payload = NativeCrypto.call(
            operationName = ML_KEM_KEY_GENERATE_OPERATION,
            operation = MlKemKeyGenerateOperationProto(MlKemKeyGenerateRequestProto()),
        ).requireBytes(ML_KEM_KEY_GENERATE_OPERATION)
        val result = decodeNativeCryptoPayload<MlKemKeyGenerateResultProto>(
            operation = ML_KEM_KEY_GENERATE_OPERATION,
            payload = payload,
        )
        requireNativeCryptoKeyPairSizes(
            operation = ML_KEM_KEY_GENERATE_OPERATION,
            privateKey = result.privateKey,
            privateKeySize = ML_KEM_PRIVATE_KEY_BYTES,
            publicKey = result.publicKey,
            publicKeySize = ML_KEM_PUBLIC_KEY_BYTES,
        )
        return NativeMlKemKeyPair(
            privateKey = result.privateKey,
            publicKey = result.publicKey,
        )
    }

    /**
     * Encapsulates a fresh secret to the ML-KEM-1024 [publicKey].
     *
     * Throws [NativeCryptoException] with [NativeCryptoErrorCode.INVALID_ARGUMENT] for a key of
     * the wrong size, or one that fails the FIPS 203 modulus check.
     */
    public fun mlKemEncapsulate(publicKey: ByteArray): NativeMlKemEncapsulation {
        val payload = NativeCrypto.call(
            operationName = ML_KEM_ENCAPSULATE_OPERATION,
            operation = MlKemEncapsulateOperationProto(MlKemEncapsulateRequestProto(publicKey)),
        ).requireBytes(ML_KEM_ENCAPSULATE_OPERATION)
        val result = decodeNativeCryptoPayload<MlKemEncapsulateResultProto>(ML_KEM_ENCAPSULATE_OPERATION, payload)
        return NativeMlKemEncapsulation(
            ciphertext = result.ciphertext
                .requireNativeCryptoOutputSize(ML_KEM_ENCAPSULATE_OPERATION, ML_KEM_CIPHERTEXT_BYTES),
            sharedSecret = result.sharedSecret
                .requireNativeCryptoOutputSize(ML_KEM_ENCAPSULATE_OPERATION, ML_KEM_SHARED_SECRET_BYTES),
        )
    }

    /**
     * Returns the 32-byte secret the [ciphertext] encapsulates to the ML-KEM-1024 [privateKey].
     * A forged ciphertext yields a pseudorandom secret: ML-KEM rejects it implicitly, so what
     * the secret keys does not open.
     *
     * Throws [NativeCryptoException] with [NativeCryptoErrorCode.INVALID_ARGUMENT] for a key or
     * ciphertext of the wrong size, or a key that fails the FIPS 203 hash check.
     */
    public fun mlKemDecapsulate(
        privateKey: ByteArray,
        ciphertext: ByteArray,
    ): ByteArray {
        val payload = NativeCrypto.call(
            operationName = ML_KEM_DECAPSULATE_OPERATION,
            operation = MlKemDecapsulateOperationProto(
                MlKemDecapsulateRequestProto(
                    privateKey = privateKey,
                    ciphertext = ciphertext,
                ),
            ),
        ).requireBytes(ML_KEM_DECAPSULATE_OPERATION)
        return decodeNativeCryptoPayload<MlKemDecapsulateResultProto>(ML_KEM_DECAPSULATE_OPERATION, payload)
            .sharedSecret
            .requireNativeCryptoOutputSize(ML_KEM_DECAPSULATE_OPERATION, ML_KEM_SHARED_SECRET_BYTES)
    }

    /**
     * Seals [plaintext] with XChaCha20-Poly1305 under a 32-byte [key] and a 24-byte [nonce],
     * and returns the ciphertext followed by the 16-byte tag. The plaintext is at most 1 MiB and
     * the associated data at most 64 KiB.
     */
    public fun xChaCha20Poly1305Seal(
        key: ByteArray,
        nonce: ByteArray,
        associatedData: ByteArray,
        plaintext: ByteArray,
    ): ByteArray = xChaCha20Poly1305(
        direction = CipherDirectionProto.ENCRYPT,
        key = key,
        nonce = nonce,
        associatedData = associatedData,
        data = plaintext,
    ).requireNativeCryptoOutputSize(
        XCHACHA20_POLY1305_OPERATION,
        plaintext.size + CHACHA20_POLY1305_TAG_BYTES,
    )

    /**
     * Opens what [xChaCha20Poly1305Seal] sealed and returns the plaintext.
     *
     * Throws [NativeCryptoException] with [NativeCryptoErrorCode.AUTHENTICATION_FAILED] for a
     * ciphertext that does not open, a short one included.
     */
    public fun xChaCha20Poly1305Open(
        key: ByteArray,
        nonce: ByteArray,
        associatedData: ByteArray,
        ciphertext: ByteArray,
    ): ByteArray = xChaCha20Poly1305(
        direction = CipherDirectionProto.DECRYPT,
        key = key,
        nonce = nonce,
        associatedData = associatedData,
        data = ciphertext,
    ).requireNativeCryptoOutputSize(
        XCHACHA20_POLY1305_OPERATION,
        ciphertext.size - CHACHA20_POLY1305_TAG_BYTES,
    )

    /** Returns the 32-byte RFC 8032 Ed25519 public key of a private key, the 32-byte seed. */
    public fun ed25519PublicKey(privateKey: ByteArray): ByteArray {
        val payload = NativeCrypto.call(
            operationName = ED25519_PUBLIC_KEY_OPERATION,
            operation = Ed25519PublicKeyOperationProto(Ed25519PublicKeyRequestProto(privateKey)),
        ).requireBytes(ED25519_PUBLIC_KEY_OPERATION)
        return decodeNativeCryptoPayload<Ed25519PublicKeyResultProto>(ED25519_PUBLIC_KEY_OPERATION, payload)
            .publicKey
            .requireNativeCryptoOutputSize(ED25519_PUBLIC_KEY_OPERATION, ED25519_PUBLIC_KEY_BYTES)
    }

    /**
     * Derives the ML-KEM-1024 key pair of a 64-byte [seed] by FIPS 203 `KeyGen_internal(d, z)`:
     * its first 32 bytes are `d`, its last 32 are `z`.
     */
    public fun mlKemKeyPairFromSeed(seed: ByteArray): NativeMlKemKeyPair {
        val payload = NativeCrypto.call(
            operationName = ML_KEM_KEY_FROM_SEED_OPERATION,
            operation = MlKemKeyFromSeedOperationProto(MlKemKeyFromSeedRequestProto(seed)),
        ).requireBytes(ML_KEM_KEY_FROM_SEED_OPERATION)
        val result = decodeNativeCryptoPayload<MlKemKeyGenerateResultProto>(
            operation = ML_KEM_KEY_FROM_SEED_OPERATION,
            payload = payload,
        )
        requireNativeCryptoKeyPairSizes(
            operation = ML_KEM_KEY_FROM_SEED_OPERATION,
            privateKey = result.privateKey,
            privateKeySize = ML_KEM_PRIVATE_KEY_BYTES,
            publicKey = result.publicKey,
            publicKeySize = ML_KEM_PUBLIC_KEY_BYTES,
        )
        return NativeMlKemKeyPair(
            privateKey = result.privateKey,
            publicKey = result.publicKey,
        )
    }

    /**
     * The ML-DSA-87 public key that FIPS 204 `KeyGen_internal(xi)` makes of a 32-byte [seed],
     * `xi`. The private key never leaves the native library.
     */
    public fun mlDsa87PublicKeyFromSeed(seed: ByteArray): ByteArray {
        val payload = NativeCrypto.call(
            operationName = ML_DSA_PUBLIC_KEY_FROM_SEED_OPERATION,
            operation = MlDsaPublicKeyFromSeedOperationProto(MlDsaPublicKeyFromSeedRequestProto(seed)),
        ).requireBytes(ML_DSA_PUBLIC_KEY_FROM_SEED_OPERATION)
        return decodeNativeCryptoPayload<MlDsaPublicKeyFromSeedResultProto>(
            operation = ML_DSA_PUBLIC_KEY_FROM_SEED_OPERATION,
            payload = payload,
        ).publicKey
            .requireNativeCryptoOutputSize(ML_DSA_PUBLIC_KEY_FROM_SEED_OPERATION, ML_DSA_87_PUBLIC_KEY_BYTES)
    }

    /**
     * The ML-DSA-87 signature, 4,627 bytes, of [message] by the key pair FIPS 204
     * `KeyGen_internal(xi)` makes of a 32-byte [seed], `xi`: pure ML-DSA with an empty context,
     * hedged, so two signatures of one message differ. The private key never leaves the native
     * library.
     */
    public fun mlDsa87Sign(
        seed: ByteArray,
        message: ByteArray,
    ): ByteArray {
        val payload = NativeCrypto.call(
            operationName = ML_DSA_SIGN_OPERATION,
            operation = MlDsaSignOperationProto(MlDsaSignRequestProto(seed = seed, message = message)),
        ).requireBytes(ML_DSA_SIGN_OPERATION)
        return decodeNativeCryptoPayload<MlDsaSignResultProto>(ML_DSA_SIGN_OPERATION, payload)
            .signature
            .requireNativeCryptoOutputSize(ML_DSA_SIGN_OPERATION, ML_DSA_87_SIGNATURE_BYTES)
    }

    /**
     * `true` if [signature] is a valid ML-DSA-87 signature of [message], with an empty context,
     * under a 2,592-byte [publicKey]; `false` for one that does not verify, including a key or a
     * signature of another size, as [ed25519Verify] does.
     */
    public fun mlDsa87Verify(
        publicKey: ByteArray,
        message: ByteArray,
        signature: ByteArray,
    ): Boolean {
        // Answered here, so that bytes of any size never reach the native envelope's limit.
        if (publicKey.size != ML_DSA_87_PUBLIC_KEY_BYTES || signature.size != ML_DSA_87_SIGNATURE_BYTES) {
            return false
        }
        val payload = NativeCrypto.call(
            operationName = ML_DSA_VERIFY_OPERATION,
            operation = MlDsaVerifyOperationProto(
                MlDsaVerifyRequestProto(publicKey = publicKey, message = message, signature = signature),
            ),
        ).requireBytes(ML_DSA_VERIFY_OPERATION)
        return decodeNativeCryptoPayload<MlDsaVerifyResultProto>(ML_DSA_VERIFY_OPERATION, payload).valid
    }

    /** Whether [publicKey] is a usable key of the [kind]; a key of the wrong size is not. */
    public fun isUsablePublicKey(
        kind: NativePublicKeyKind,
        publicKey: ByteArray,
    ): Boolean {
        val size = when (kind) {
            NativePublicKeyKind.ED25519 -> ED25519_PUBLIC_KEY_BYTES
            NativePublicKeyKind.X25519 -> X25519_PUBLIC_KEY_BYTES
            NativePublicKeyKind.ML_KEM_1024 -> ML_KEM_PUBLIC_KEY_BYTES
        }
        // Answered here, so that bytes of any size never reach the native envelope's limit.
        if (publicKey.size != size) return false
        val payload = NativeCrypto.call(
            operationName = PUBLIC_KEY_CHECK_OPERATION,
            operation = PublicKeyCheckOperationProto(
                PublicKeyCheckRequestProto(
                    kind = when (kind) {
                        NativePublicKeyKind.ED25519 -> PublicKeyKindProto.ED25519
                        NativePublicKeyKind.X25519 -> PublicKeyKindProto.X25519
                        NativePublicKeyKind.ML_KEM_1024 -> PublicKeyKindProto.ML_KEM_1024
                    },
                    publicKey = publicKey,
                ),
            ),
        ).requireBytes(PUBLIC_KEY_CHECK_OPERATION)
        return decodeNativeCryptoPayload<PublicKeyCheckResultProto>(PUBLIC_KEY_CHECK_OPERATION, payload)
            .usable
    }

    /**
     * Seals [plaintext], at most 1 MiB, to the 1600-byte [publicKey]: an X25519 public key and
     * an ML-KEM-1024 encapsulation key. [label] is the full label of the use, and
     * [labelPrefix] the prefix of the library's own labels `seal` and `seal/keys`; both are
     * ASCII without a zero byte. The shared secrets stay in the native library.
     *
     * Throws [NativeCryptoException] with [NativeCryptoErrorCode.INVALID_ARGUMENT] for a
     * public key of the wrong size, an X25519 key that is not encoded canonically or is of small
     * order, or an ML-KEM key that fails the FIPS 203 check.
     */
    public fun x25519MlKemSeal(
        labelPrefix: String,
        label: String,
        context: ByteArray,
        publicKey: ByteArray,
        plaintext: ByteArray,
    ): ByteArray = NativeCrypto.call(
        operationName = X25519_ML_KEM_SEAL_OPERATION,
        operation = X25519MlKemSealOperationProto(
            X25519MlKemSealRequestProto(
                labelPrefix = labelPrefix.encodeToByteArray(),
                label = label.encodeToByteArray(),
                context = context,
                publicKey = publicKey,
                plaintext = plaintext,
            ),
        ),
    ).requireBytes(X25519_ML_KEM_SEAL_OPERATION)
        .requireNativeCryptoOutputSize(
            X25519_ML_KEM_SEAL_OPERATION,
            plaintext.size + X25519_ML_KEM_SEAL_OVERHEAD_BYTES,
        )

    /**
     * Opens what [x25519MlKemSeal] sealed, with the receiver's 32-byte X25519 private key and
     * 3168-byte ML-KEM-1024 decapsulation key, and returns the plaintext.
     *
     * Throws [NativeCryptoException] with [NativeCryptoErrorCode.AUTHENTICATION_FAILED] when
     * well-formed sealed bytes do not open under these keys, [label] and [context]. A key of the
     * wrong size or a malformed label is [NativeCryptoErrorCode.INVALID_ARGUMENT], and a context or
     * sealed bytes above their limit are [NativeCryptoErrorCode.RESOURCE_LIMIT].
     */
    @Suppress("LongParameterList") // The labels, the context and both private keys are distinct.
    public fun x25519MlKemOpen(
        labelPrefix: String,
        label: String,
        context: ByteArray,
        x25519PrivateKey: ByteArray,
        mlKemPrivateKey: ByteArray,
        sealed: ByteArray,
    ): ByteArray = NativeCrypto.call(
        operationName = X25519_ML_KEM_OPEN_OPERATION,
        operation = X25519MlKemOpenOperationProto(
            X25519MlKemOpenRequestProto(
                labelPrefix = labelPrefix.encodeToByteArray(),
                label = label.encodeToByteArray(),
                context = context,
                x25519PrivateKey = x25519PrivateKey,
                mlKemPrivateKey = mlKemPrivateKey,
                sealed = sealed,
            ),
        ),
    ).requireBytes(X25519_ML_KEM_OPEN_OPERATION)
        .requireNativeCryptoOutputSize(
            X25519_ML_KEM_OPEN_OPERATION,
            sealed.size - X25519_ML_KEM_SEAL_OVERHEAD_BYTES,
        )

    /**
     * Wraps [secret], at most 1 MiB, under the app [password]: Argon2id of the password at the
     * [cost] with a salt the native library draws, then HKDF-SHA256 of it joined with [hw], 32
     * bytes or empty, then XChaCha20-Poly1305 under a random nonce. The label `wrap` follows
     * [labelPrefix]; [context] binds the wrapping to its use. Returns the nonce, the ciphertext
     * and the tag, with the salt and the cost to store beside them. The keys stay in the native
     * library.
     *
     * Throws [NativeCryptoException] with [NativeCryptoErrorCode.INVALID_ARGUMENT] for a [cost]
     * below its floor, and [NativeCryptoErrorCode.RESOURCE_LIMIT] for one above its ceiling.
     */
    @Suppress("LongParameterList") // Each input of the wrapping is its own secret or binding.
    public fun passwordWrap(
        labelPrefix: String,
        password: ByteArray,
        hw: ByteArray,
        context: ByteArray,
        cost: NativePasswordWrapCost = NativePasswordWrapCost(),
        secret: ByteArray,
    ): NativePasswordWrapping {
        val payload = NativeCrypto.call(
            operationName = PASSWORD_WRAP_OPERATION,
            operation = PasswordWrapOperationProto(
                PasswordWrapRequestProto(
                    labelPrefix = labelPrefix.encodeToByteArray(),
                    password = password,
                    hw = hw,
                    context = context,
                    memoryKib = cost.memoryKib,
                    iterations = cost.iterations,
                    parallelism = cost.parallelism,
                    secret = secret,
                ),
            ),
        ).requireBytes(PASSWORD_WRAP_OPERATION)
        val result = decodeNativeCryptoPayload<PasswordWrapResultProto>(PASSWORD_WRAP_OPERATION, payload)
        return NativePasswordWrapping(
            parameters = NativePasswordWrapParameters(
                salt = result.salt.requireNativeCryptoOutputSize(
                    PASSWORD_WRAP_OPERATION,
                    NativePasswordWrapParameters.SALT_BYTES,
                ),
                cost = cost,
            ),
            wrapped = result.wrapped.requireNativeCryptoOutputSize(
                PASSWORD_WRAP_OPERATION,
                secret.size + PASSWORD_WRAP_OVERHEAD_BYTES,
            ),
        )
    }

    /**
     * Opens what [passwordWrap] wrapped, with the [parameters] stored beside it, and returns
     * the secret.
     *
     * Throws [NativeCryptoException] with [NativeCryptoErrorCode.AUTHENTICATION_FAILED] for a
     * wrong password, [hw], [context] or [parameters], or wrapped bytes that do not open,
     * [NativeCryptoErrorCode.INVALID_ARGUMENT] for a salt that is not 16 bytes or a cost Argon2id
     * refuses, such as memory below 8 KiB per lane, and [NativeCryptoErrorCode.RESOURCE_LIMIT]
     * for a cost above its ceiling.
     */
    @Suppress("LongParameterList") // Each input of the wrapping is its own secret or binding.
    public fun passwordUnwrap(
        labelPrefix: String,
        password: ByteArray,
        hw: ByteArray,
        context: ByteArray,
        parameters: NativePasswordWrapParameters,
        wrapped: ByteArray,
    ): ByteArray = NativeCrypto.call(
        operationName = PASSWORD_UNWRAP_OPERATION,
        operation = PasswordUnwrapOperationProto(
            PasswordUnwrapRequestProto(
                labelPrefix = labelPrefix.encodeToByteArray(),
                password = password,
                salt = parameters.salt,
                hw = hw,
                context = context,
                memoryKib = parameters.cost.memoryKib,
                iterations = parameters.cost.iterations,
                parallelism = parameters.cost.parallelism,
                wrapped = wrapped,
            ),
        ),
    ).requireBytes(PASSWORD_UNWRAP_OPERATION)
        .requireNativeCryptoOutputSize(PASSWORD_UNWRAP_OPERATION, wrapped.size - PASSWORD_WRAP_OVERHEAD_BYTES)

    public fun sshAgentTcpChaCha20Poly1305Encrypt(
        key: ByteArray,
        nonce: ByteArray,
        header: ByteArray,
        payload: ByteArray,
    ): ByteArray = sshAgentTcpChaCha20Poly1305(
        direction = CipherDirectionProto.ENCRYPT,
        key = key,
        nonce = nonce,
        header = header,
        payload = payload,
    )

    public fun sshAgentTcpChaCha20Poly1305Decrypt(
        key: ByteArray,
        nonce: ByteArray,
        header: ByteArray,
        payload: ByteArray,
    ): ByteArray = sshAgentTcpChaCha20Poly1305(
        direction = CipherDirectionProto.DECRYPT,
        key = key,
        nonce = nonce,
        header = header,
        payload = payload,
    )

    public fun streamCipherXorAtOffset(
        algorithm: NativeStreamCipherAlgorithm,
        key: ByteArray,
        nonce: ByteArray,
        offset: Long,
        data: ByteArray,
    ): ByteArray {
        require(key.size == STREAM_CIPHER_KEY_BYTES) { "Stream-cipher key must contain 32 bytes" }
        val expectedNonceSize = when (algorithm) {
            NativeStreamCipherAlgorithm.SALSA20 -> SALSA20_NONCE_BYTES
            NativeStreamCipherAlgorithm.CHACHA20 -> CHACHA20_NONCE_BYTES
        }
        require(nonce.size == expectedNonceSize) {
            "${algorithm.name} nonce must contain $expectedNonceSize bytes"
        }
        require(offset >= 0) { "Stream-cipher offset must not be negative" }
        require(offset <= Long.MAX_VALUE - data.size) { "Stream-cipher range is too large" }

        if (data.size <= NATIVE_CRYPTO_INLINE_DATA_BYTES) {
            return requestStreamCipherXorAtOffset(algorithm, key, nonce, offset, data)
        }

        val result = ByteArray(data.size)
        return try {
            var dataOffset = 0
            while (dataOffset < data.size) {
                val chunkLength = minOf(NATIVE_CRYPTO_INLINE_DATA_BYTES, data.size - dataOffset)
                val inputChunk = data.copyOfRange(dataOffset, dataOffset + chunkLength)
                val outputChunk = try {
                    requestStreamCipherXorAtOffset(
                        algorithm = algorithm,
                        key = key,
                        nonce = nonce,
                        offset = offset + dataOffset,
                        data = inputChunk,
                    )
                } finally {
                    inputChunk.fill(0)
                }
                try {
                    outputChunk.copyInto(result, destinationOffset = dataOffset)
                } finally {
                    outputChunk.fill(0)
                }
                dataOffset += chunkLength
            }
            result
        } catch (failure: Throwable) {
            result.fill(0)
            throw failure
        }
    }

    private fun digest(
        algorithm: NativeHashAlgorithm,
        data: ByteArray,
    ): ByteArray {
        val proto = algorithm.toProto()
        val expectedOutputSize = algorithm.outputSizeBytes()
        return if (data.size <= NATIVE_CRYPTO_INLINE_DATA_BYTES) {
            NativeCrypto.call(
                operationName = "digest",
                operation = DigestOperationProto(
                    DigestRequestProto(algorithm = proto, data = data),
                ),
            ).requireBytes("digest")
                .requireNativeCryptoOutputSize("digest", expectedOutputSize)
        } else {
            collectNativeStreamToExpectedSize(
                input = data,
                operation = "digest",
                destination = ByteArray(expectedOutputSize),
                openSession = { openDigestSession(proto) },
            )
        }
    }

    private fun requestStreamCipherXorAtOffset(
        algorithm: NativeStreamCipherAlgorithm,
        key: ByteArray,
        nonce: ByteArray,
        offset: Long,
        data: ByteArray,
    ): ByteArray {
        val output = NativeCrypto.call(
            operationName = STREAM_CIPHER_OPERATION,
            operation = StreamCipherXorAtOffsetOperationProto(
                StreamCipherXorAtOffsetRequestProto(
                    algorithm = when (algorithm) {
                        NativeStreamCipherAlgorithm.SALSA20 -> StreamCipherAlgorithmProto.SALSA20
                        NativeStreamCipherAlgorithm.CHACHA20 -> StreamCipherAlgorithmProto.CHACHA20
                    },
                    key = key,
                    nonce = nonce,
                    offset = offset,
                    data = data,
                ),
            ),
        ).requireBytes(STREAM_CIPHER_OPERATION)
        return output.requireNativeCryptoOutputSize(STREAM_CIPHER_OPERATION, data.size)
    }

    private fun xChaCha20Poly1305(
        direction: CipherDirectionProto,
        key: ByteArray,
        nonce: ByteArray,
        associatedData: ByteArray,
        data: ByteArray,
    ): ByteArray = NativeCrypto.call(
        operationName = XCHACHA20_POLY1305_OPERATION,
        operation = XChaCha20Poly1305OperationProto(
            XChaCha20Poly1305RequestProto(
                direction = direction,
                key = key,
                nonce = nonce,
                associatedData = associatedData,
                data = data,
            ),
        ),
    ).requireBytes(XCHACHA20_POLY1305_OPERATION)

    private fun sshAgentTcpChaCha20Poly1305(
        direction: CipherDirectionProto,
        key: ByteArray,
        nonce: ByteArray,
        header: ByteArray,
        payload: ByteArray,
    ): ByteArray {
        require(key.size == CHACHA20_POLY1305_KEY_BYTES) {
            "SSH agent transport key must contain $CHACHA20_POLY1305_KEY_BYTES bytes"
        }
        require(nonce.size == CHACHA20_POLY1305_NONCE_BYTES) {
            "SSH agent transport nonce must contain $CHACHA20_POLY1305_NONCE_BYTES bytes"
        }
        require(header.size == SSH_AGENT_TCP_HEADER_BYTES) {
            "SSH agent transport header must contain $SSH_AGENT_TCP_HEADER_BYTES bytes"
        }
        when (direction) {
            CipherDirectionProto.ENCRYPT -> {
                if (payload.size > SSH_AGENT_TCP_MAX_PLAINTEXT_BYTES) {
                    throw NativeCryptoException(
                        operation = SSH_AGENT_TCP_CHACHA20_POLY1305_OPERATION,
                        code = NativeCryptoErrorCode.RESOURCE_LIMIT,
                    )
                }
            }

            CipherDirectionProto.DECRYPT -> {
                if (payload.size > SSH_AGENT_TCP_MAX_CIPHERTEXT_BYTES) {
                    throw NativeCryptoException(
                        operation = SSH_AGENT_TCP_CHACHA20_POLY1305_OPERATION,
                        code = NativeCryptoErrorCode.RESOURCE_LIMIT,
                    )
                }
                require(payload.size >= CHACHA20_POLY1305_TAG_BYTES) {
                    "SSH agent transport ciphertext must contain a tag"
                }
            }

            CipherDirectionProto.UNSPECIFIED -> {
                error("Cipher direction must be specified")
            }
        }

        val output = NativeCrypto.call(
            operationName = SSH_AGENT_TCP_CHACHA20_POLY1305_OPERATION,
            operation = SshAgentTcpChaCha20Poly1305OperationProto(
                SshAgentTcpChaCha20Poly1305RequestProto(
                    direction = direction,
                    key = key,
                    nonce = nonce,
                    header = header,
                    payload = payload,
                ),
            ),
        ).requireBytes(SSH_AGENT_TCP_CHACHA20_POLY1305_OPERATION)
        val expectedOutputSize = when (direction) {
            CipherDirectionProto.ENCRYPT -> payload.size + CHACHA20_POLY1305_TAG_BYTES
            CipherDirectionProto.DECRYPT -> payload.size - CHACHA20_POLY1305_TAG_BYTES
            CipherDirectionProto.UNSPECIFIED -> error("Cipher direction must be specified")
        }
        return output.requireNativeCryptoOutputSize(
            SSH_AGENT_TCP_CHACHA20_POLY1305_OPERATION,
            expectedOutputSize,
        )
    }

    private fun aesCbcPkcs7(
        direction: CipherDirectionProto,
        key: ByteArray,
        iv: ByteArray,
        data: ByteArray,
    ): ByteArray {
        requireValidAesKey(key)
        require(iv.size == AES_BLOCK_BYTES) { "AES-CBC IV must be 16 bytes" }
        if (direction == CipherDirectionProto.DECRYPT) {
            require(data.isNotEmpty() && data.size % AES_BLOCK_BYTES == 0) {
                "AES-CBC ciphertext must contain complete blocks"
            }
        }
        val output = if (data.size <= NATIVE_CRYPTO_INLINE_DATA_BYTES) {
            NativeCrypto.call(
                operationName = AES_CBC_OPERATION,
                operation = AesCbcPkcs7OperationProto(
                    AesCbcPkcs7RequestProto(
                        direction = direction,
                        key = key,
                        iv = iv,
                        data = data,
                    ),
                ),
            ).requireBytes(AES_CBC_OPERATION)
        } else if (direction == CipherDirectionProto.ENCRYPT) {
            collectNativeStreamToExpectedSize(
                input = data,
                operation = AES_CBC_OPERATION,
                destination = ByteArray(aesCbcEncryptedSize(data.size)),
                openSession = { openAesCbcPkcs7(direction, key, iv) },
            )
        } else {
            collectNativeStream(
                input = data,
                openSession = { openAesCbcPkcs7(direction, key, iv) },
            )
        }
        return output.requireNativeCryptoCbcOutputShape(
            operation = AES_CBC_OPERATION,
            direction = direction,
            inputSize = data.size,
            blockSize = AES_BLOCK_BYTES,
        )
    }

    private fun openAesCbcPkcs7(
        direction: CipherDirectionProto,
        key: ByteArray,
        iv: ByteArray,
    ): NativeCryptoSession {
        requireValidAesKey(key)
        require(iv.size == AES_BLOCK_BYTES) { "AES-CBC IV must be 16 bytes" }
        return NativeCrypto.openSession(
            operationName = "aes_cbc_pkcs7.stream_open",
            operation = AesCbcPkcs7StreamOpenOperationProto(
                AesCbcPkcs7StreamOpenRequestProto(
                    direction = direction,
                    key = key,
                    iv = iv,
                ),
            ),
        )
    }

    private fun openTwofishCbcPkcs7(
        direction: CipherDirectionProto,
        key: ByteArray,
        iv: ByteArray,
    ): NativeCryptoSession {
        requireValidBlockCipherKey("Twofish", key)
        require(iv.size == AES_BLOCK_BYTES) { "Twofish-CBC IV must be 16 bytes" }
        return NativeCrypto.openSession(
            operationName = "twofish_cbc_pkcs7.stream_open",
            operation = TwofishCbcPkcs7StreamOpenOperationProto(
                TwofishCbcPkcs7StreamOpenRequestProto(
                    direction = direction,
                    key = key,
                    iv = iv,
                ),
            ),
        )
    }

    private fun openHmacSession(
        algorithm: HashAlgorithmProto,
        key: ByteArray,
    ): NativeCryptoSession = NativeCrypto.openSession(
        operationName = "hmac.stream_open",
        operation = HmacStreamOpenOperationProto(
            HmacStreamOpenRequestProto(algorithm = algorithm, key = key),
        ),
    )

    private fun openDigestSession(
        algorithm: HashAlgorithmProto,
    ): NativeCryptoSession = NativeCrypto.openSession(
        operationName = "digest.stream_open",
        operation = DigestStreamOpenOperationProto(
            DigestStreamOpenRequestProto(algorithm),
        ),
    )

    private fun NativeRsaOaepHash.toProto(): RsaOaepHashProto = when (this) {
        NativeRsaOaepHash.SHA_1 -> RsaOaepHashProto.SHA1
        NativeRsaOaepHash.SHA_256 -> RsaOaepHashProto.SHA256
    }

    private fun processAesEcbChunks(
        operationName: String,
        data: ByteArray,
        transform: (ByteArray) -> ByteArray,
    ): ByteArray {
        if (data.size <= NATIVE_CRYPTO_INLINE_DATA_BYTES) {
            return transform(data).requireNativeCryptoOutputSize(operationName, data.size)
        }

        val result = ByteArray(data.size)
        return try {
            var offset = 0
            while (offset < data.size) {
                val chunkLength = minOf(NATIVE_CRYPTO_INLINE_DATA_BYTES, data.size - offset)
                val inputChunk = data.copyOfRange(offset, offset + chunkLength)
                val outputChunk = try {
                    transform(inputChunk)
                } finally {
                    inputChunk.fill(0)
                }
                try {
                    outputChunk.requireNativeCryptoOutputSize(operationName, chunkLength)
                    outputChunk.copyInto(result, destinationOffset = offset)
                } finally {
                    outputChunk.fill(0)
                }
                offset += chunkLength
            }
            result
        } catch (failure: Throwable) {
            result.fill(0)
            throw failure
        }
    }

    private fun requireValidAesKey(key: ByteArray) {
        requireValidBlockCipherKey("AES", key)
    }

    private fun requireValidBlockCipherKey(algorithm: String, key: ByteArray) {
        require(
            key.size == BLOCK_CIPHER_128_KEY_BYTES ||
                key.size == BLOCK_CIPHER_192_KEY_BYTES ||
                key.size == BLOCK_CIPHER_256_KEY_BYTES,
        ) { "$algorithm key must contain 16, 24, or 32 bytes" }
    }

    internal fun aesCbcEncryptedSize(inputSize: Int): Int =
        cbcEncryptedSize(inputSize, AES_CBC_OPERATION)

    private fun aesCbcHmacEncryptedSize(inputSize: Int): Int =
        cbcEncryptedSize(inputSize, AES_CBC_HMAC_SHA256_ENCRYPT_OPERATION)

    private fun decodeFusedEncryptionResult(
        encoded: ByteArray,
    ): AesCbcPkcs7HmacSha256EncryptResultProto = try {
        ProtoBuf.decodeFromByteArray(encoded)
    } catch (_: SerializationException) {
        throw NativeCryptoException(
            operation = AES_CBC_HMAC_SHA256_ENCRYPT_OPERATION,
            code = NativeCryptoErrorCode.MALFORMED_RESPONSE,
        )
    } catch (_: IllegalArgumentException) {
        throw NativeCryptoException(
            operation = AES_CBC_HMAC_SHA256_ENCRYPT_OPERATION,
            code = NativeCryptoErrorCode.MALFORMED_RESPONSE,
        )
    }

    private fun cbcEncryptedSize(inputSize: Int, operation: String): Int {
        val outputSize = (inputSize.toLong() / AES_BLOCK_BYTES + 1L) * AES_BLOCK_BYTES
        if (outputSize > Int.MAX_VALUE) {
            throw NativeCryptoException(
                operation = operation,
                code = NativeCryptoErrorCode.RESOURCE_LIMIT,
            )
        }
        return outputSize.toInt()
    }

    private const val HKDF_SHA256_MAX_LENGTH: Int = 255 * 32
    private const val ARGON2_MIN_OUTPUT_LENGTH: Int = 4
    private const val DEFAULT_KDF_OUTPUT_BYTES: Int = 32
    private const val AES_BLOCK_BYTES: Int = 16
    private const val BLOCK_CIPHER_128_KEY_BYTES: Int = 16
    private const val BLOCK_CIPHER_192_KEY_BYTES: Int = 24
    private const val BLOCK_CIPHER_256_KEY_BYTES: Int = 32
    private const val STREAM_CIPHER_KEY_BYTES: Int = 32
    private const val SALSA20_NONCE_BYTES: Int = 8
    private const val CHACHA20_NONCE_BYTES: Int = 12
    private const val HMAC_SHA256_BYTES: Int = 32
    private const val ED25519_PRIVATE_KEY_BYTES: Int = 32
    private const val ED25519_PUBLIC_KEY_BYTES: Int = 32
    private const val ED25519_SIGNATURE_BYTES: Int = 64
    private const val X25519_SHARED_SECRET_BYTES: Int = 32
    private const val X25519_PUBLIC_KEY_BYTES: Int = 32
    private const val ML_KEM_PRIVATE_KEY_BYTES: Int = 3168
    private const val ML_KEM_PUBLIC_KEY_BYTES: Int = 1568
    private const val ML_DSA_87_PUBLIC_KEY_BYTES: Int = 2592
    private const val ML_DSA_87_SIGNATURE_BYTES: Int = 4627
    private const val ML_KEM_CIPHERTEXT_BYTES: Int = 1568
    private const val ML_KEM_SHARED_SECRET_BYTES: Int = 32
    private const val CHACHA20_POLY1305_KEY_BYTES: Int = 32
    private const val CHACHA20_POLY1305_NONCE_BYTES: Int = 12
    private const val CHACHA20_POLY1305_TAG_BYTES: Int = 16
    private const val SSH_AGENT_TCP_HEADER_BYTES: Int = 18
    private const val SSH_AGENT_TCP_MAX_PLAINTEXT_BYTES: Int = 1024 * 1024
    private const val SSH_AGENT_TCP_MAX_CIPHERTEXT_BYTES: Int =
        SSH_AGENT_TCP_MAX_PLAINTEXT_BYTES + CHACHA20_POLY1305_TAG_BYTES
    private const val MAX_AES_TRANSFORM_ROUNDS: Int = 100_000_000
    private const val MAX_AES_TRANSFORM_BLOCK_ROUNDS: Long = 200_000_000L
    private const val AES_CBC_OPERATION: String = "aes_cbc_pkcs7"
    private const val STREAM_CIPHER_OPERATION: String = "stream_cipher_xor_at_offset"
    private const val SSH_AGENT_TCP_CHACHA20_POLY1305_OPERATION: String =
        "ssh_agent_tcp_chacha20_poly1305"
    private const val AES_CBC_HMAC_SHA256_ENCRYPT_OPERATION: String =
        "aes_cbc_pkcs7_hmac_sha256_encrypt"
    private const val AES_CBC_HMAC_SHA256_DECRYPT_OPERATION: String =
        "aes_cbc_pkcs7_hmac_sha256_decrypt"
    private const val ED25519_KEY_GENERATE_OPERATION: String = "ed25519_key_generate"
    private const val ED25519_SIGN_OPERATION: String = "ed25519_sign"
    private const val ED25519_VERIFY_OPERATION: String = "ed25519_verify"
    private const val X25519_AGREE_OPERATION: String = "x25519_agree"
    private const val ML_KEM_KEY_GENERATE_OPERATION: String = "ml_kem_key_generate"
    private const val ML_KEM_ENCAPSULATE_OPERATION: String = "ml_kem_encapsulate"
    private const val ML_KEM_DECAPSULATE_OPERATION: String = "ml_kem_decapsulate"
    private const val XCHACHA20_POLY1305_OPERATION: String = "xchacha20_poly1305"
    private const val ED25519_PUBLIC_KEY_OPERATION: String = "ed25519_public_key"
    private const val ML_KEM_KEY_FROM_SEED_OPERATION: String = "ml_kem_key_from_seed"
    private const val ML_DSA_PUBLIC_KEY_FROM_SEED_OPERATION: String = "ml_dsa_public_key_from_seed"
    private const val ML_DSA_SIGN_OPERATION: String = "ml_dsa_sign"
    private const val ML_DSA_VERIFY_OPERATION: String = "ml_dsa_verify"
    private const val PUBLIC_KEY_CHECK_OPERATION: String = "public_key_check"
    private const val X25519_ML_KEM_SEAL_OPERATION: String = "x25519_ml_kem_seal"
    private const val X25519_ML_KEM_OPEN_OPERATION: String = "x25519_ml_kem_open"
    private const val PASSWORD_WRAP_OPERATION: String = "password_wrap"
    private const val PASSWORD_UNWRAP_OPERATION: String = "password_unwrap"

    /** E, C and the tag: 32 + 1568 + 16 bytes. */
    private const val X25519_ML_KEM_SEAL_OVERHEAD_BYTES: Int = 1616

    /** The 24-byte nonce and the 16-byte tag. */
    private const val PASSWORD_WRAP_OVERHEAD_BYTES: Int = 40

    private class NativeAesCbcPkcs7HmacSha256EncryptSessionImpl(
        private val delegate: NativeCryptoSession,
    ) : NativeAesCbcPkcs7HmacSha256EncryptSession {
        override fun update(
            data: ByteArray,
            offset: Int,
            length: Int,
        ): ByteArray = delegate.update(data, offset, length)

        override fun finish(): NativeAesCbcHmacSha256Result {
            val encodedResult = delegate.finish()
            return try {
                val result = NativeCryptoPrimitives.decodeFusedEncryptionResult(encodedResult)
                if (
                    result.ciphertext.size != NativeCryptoPrimitives.AES_BLOCK_BYTES ||
                    result.mac.size != NativeCryptoPrimitives.HMAC_SHA256_BYTES
                ) {
                    result.ciphertext.fill(0)
                    result.mac.fill(0)
                    throw NativeCryptoException(
                        operation = NativeCryptoPrimitives.AES_CBC_HMAC_SHA256_ENCRYPT_OPERATION,
                        code = NativeCryptoErrorCode.MALFORMED_RESPONSE,
                    )
                }
                NativeAesCbcHmacSha256Result(
                    ciphertext = result.ciphertext,
                    mac = result.mac,
                )
            } finally {
                encodedResult.fill(0)
            }
        }

        override fun close() {
            delegate.close()
        }
    }

    private class NativeAesCbcPkcs7HmacSha256DecryptSessionImpl(
        private val delegate: NativeCryptoSession,
    ) : NativeAesCbcPkcs7HmacSha256DecryptSession {
        override fun updateProvisional(
            data: ByteArray,
            offset: Int,
            length: Int,
        ): ByteArray = delegate.update(data, offset, length)

        override fun authenticateAndFinish(): ByteArray = delegate.finish()

        override fun close() {
            delegate.close()
        }
    }
}

internal fun ByteArray.requireNativeCryptoCbcOutputShape(
    operation: String,
    direction: CipherDirectionProto,
    inputSize: Int,
    blockSize: Int,
): ByteArray {
    require(inputSize >= 0) { "CBC input size must not be negative" }
    require(blockSize > 0) { "CBC block size must be positive" }
    val valid = when (direction) {
        CipherDirectionProto.ENCRYPT -> {
            val expectedSize = (inputSize.toLong() / blockSize + 1L) * blockSize
            size.toLong() == expectedSize
        }

        CipherDirectionProto.DECRYPT -> size < inputSize
        CipherDirectionProto.UNSPECIFIED -> false
    }
    if (!valid) {
        fill(0)
        throw NativeCryptoException(
            operation = operation,
            code = NativeCryptoErrorCode.MALFORMED_RESPONSE,
        )
    }
    return this
}

internal fun shouldUseOneShotHmac(
    keySize: Int,
    dataSize: Int,
): Boolean = keySize.toLong() + dataSize <= NATIVE_CRYPTO_HMAC_ONE_SHOT_MAX_BYTES

private fun NativeHashAlgorithm.toProto(): HashAlgorithmProto = when (this) {
    NativeHashAlgorithm.SHA_1 -> HashAlgorithmProto.SHA1
    NativeHashAlgorithm.SHA_256 -> HashAlgorithmProto.SHA256
    NativeHashAlgorithm.SHA_512 -> HashAlgorithmProto.SHA512
    NativeHashAlgorithm.MD5 -> HashAlgorithmProto.MD5
}

private const val SHA1_DIGEST_BYTES: Int = 20
private const val SHA256_DIGEST_BYTES: Int = 32
private const val SHA512_DIGEST_BYTES: Int = 64
private const val MD5_DIGEST_BYTES: Int = 16

private fun NativeHashAlgorithm.outputSizeBytes(): Int = when (this) {
    NativeHashAlgorithm.SHA_1 -> SHA1_DIGEST_BYTES
    NativeHashAlgorithm.SHA_256 -> SHA256_DIGEST_BYTES
    NativeHashAlgorithm.SHA_512 -> SHA512_DIGEST_BYTES
    NativeHashAlgorithm.MD5 -> MD5_DIGEST_BYTES
}
