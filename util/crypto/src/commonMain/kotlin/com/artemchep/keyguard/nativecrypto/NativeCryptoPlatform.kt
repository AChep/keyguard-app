package com.artemchep.keyguard.nativecrypto

internal interface NativeCryptoBridge {
    val requiredCapabilitiesMask: Long
        get() = nativeCryptoCapabilitiesMask

    fun abiVersion(): Int

    fun capabilities(): Long

    fun randomInt(exclusiveUpperBound: Int): Long

    fun call(request: ByteArray): ByteArray

    fun streamOpen(request: ByteArray): ByteArray

    fun streamUpdate(handle: Long, input: ByteArray): ByteArray

    fun streamFinish(handle: Long): ByteArray

    fun streamClose(handle: Long): ByteArray

    fun aesCbcPkcs7HmacSha256Encrypt(
        encryptionKey: ByteArray,
        macKey: ByteArray,
        iv: ByteArray,
        plaintext: ByteArray,
        ciphertextOutput: ByteArray,
        macOutput: ByteArray,
    ): Long

    fun aesCbcPkcs7HmacSha256Decrypt(
        encryptionKey: ByteArray,
        macKey: ByteArray,
        iv: ByteArray,
        ciphertext: ByteArray,
        expectedMac: ByteArray,
        plaintextOutput: ByteArray,
    ): Long

    /**
     * SHA-256 of `prefix ‖ data` into the 32 bytes of [digestOutput], without joining the
     * inputs or a protobuf envelope. A platform without this entry point answers
     * UNSUPPORTED_OPERATION, and the client hashes the joined input through the envelope.
     */
    fun sha256Prefixed(
        prefix: ByteArray,
        data: ByteArray,
        digestOutput: ByteArray,
    ): Long = packNativeCryptoFastResult(
        statusCode = checkNotNull(NativeCryptoErrorCode.UNSUPPORTED_OPERATION.wireValue),
        outputLength = 0,
    )
}

internal expect object NativeCryptoPlatform : NativeCryptoBridge {
    override val requiredCapabilitiesMask: Long

    override fun abiVersion(): Int

    override fun capabilities(): Long

    override fun randomInt(exclusiveUpperBound: Int): Long

    override fun call(request: ByteArray): ByteArray

    override fun streamOpen(request: ByteArray): ByteArray

    override fun streamUpdate(handle: Long, input: ByteArray): ByteArray

    override fun streamFinish(handle: Long): ByteArray

    override fun streamClose(handle: Long): ByteArray

    override fun aesCbcPkcs7HmacSha256Encrypt(
        encryptionKey: ByteArray,
        macKey: ByteArray,
        iv: ByteArray,
        plaintext: ByteArray,
        ciphertextOutput: ByteArray,
        macOutput: ByteArray,
    ): Long

    override fun aesCbcPkcs7HmacSha256Decrypt(
        encryptionKey: ByteArray,
        macKey: ByteArray,
        iv: ByteArray,
        ciphertext: ByteArray,
        expectedMac: ByteArray,
        plaintextOutput: ByteArray,
    ): Long
}

internal fun packNativeCryptoFastResult(
    statusCode: Int,
    outputLength: Int,
): Long =
    (statusCode.toLong() shl NATIVE_CRYPTO_FAST_RESULT_STATUS_SHIFT) or
        (outputLength.toLong() and NATIVE_CRYPTO_FAST_RESULT_LENGTH_MASK)

internal fun packNativeCryptoIntResult(
    statusCode: Int,
    value: Int,
): Long =
    (statusCode.toLong() shl NATIVE_CRYPTO_FAST_RESULT_STATUS_SHIFT) or
        (value.toLong() and NATIVE_CRYPTO_FAST_RESULT_LENGTH_MASK)

/**
 * A fast call's [status] and [outputLength] as a C bridge reports them, packed as the client
 * reads them. A status the fast calls do not answer, a length above [maximumOutputLength], or a
 * length beside a failure becomes INTERNAL with no length. [clearOutputs] runs on every failure.
 */
internal fun normalizeNativeCryptoFastResult(
    status: Int,
    outputLength: ULong,
    maximumOutputLength: Int,
    clearOutputs: () -> Unit,
): Long {
    val ok = status == NATIVE_CRYPTO_FAST_OK
    val length = outputLength.toLong()
    val wellFormed = status in NATIVE_CRYPTO_FAST_OK..NATIVE_CRYPTO_FAST_MAX_WIRE_STATUS &&
        length in 0L..maximumOutputLength.toLong() &&
        (ok || length == 0L)
    if (wellFormed && ok) return packNativeCryptoFastResult(status, length.toInt())
    clearOutputs()
    return packNativeCryptoFastResult(if (wellFormed) status else NATIVE_CRYPTO_FAST_INTERNAL, 0)
}

/**
 * [normalizeNativeCryptoFastResult] of the direct digest into [digestOutput]. UNSUPPORTED_OPERATION
 * with no length stays as it is, its output cleared: the client then hashes the joined input.
 */
internal fun normalizeNativeCryptoSha256PrefixedResult(
    status: Int,
    outputLength: ULong,
    digestOutput: ByteArray,
): Long {
    if (status == NATIVE_CRYPTO_FAST_UNSUPPORTED && outputLength == 0uL) {
        digestOutput.fill(0)
        return packNativeCryptoFastResult(status, 0)
    }
    return normalizeNativeCryptoFastResult(status, outputLength, digestOutput.size) {
        digestOutput.fill(0)
    }
}

internal fun Long.nativeCryptoFastStatusCode(): Int =
    (this ushr NATIVE_CRYPTO_FAST_RESULT_STATUS_SHIFT).toInt()

internal fun Long.nativeCryptoFastOutputLength(): Int = toInt()

internal fun Long.nativeCryptoIntValue(): Int = toInt()

private const val NATIVE_CRYPTO_FAST_OK: Int = 0
private const val NATIVE_CRYPTO_FAST_INTERNAL: Int = 9
private const val NATIVE_CRYPTO_FAST_MAX_WIRE_STATUS: Int = 10
private const val NATIVE_CRYPTO_FAST_UNSUPPORTED: Int = 12
private const val NATIVE_CRYPTO_FAST_RESULT_STATUS_SHIFT: Int = 32
private const val NATIVE_CRYPTO_FAST_RESULT_LENGTH_MASK: Long = 0xffff_ffffL
