package com.artemchep.keyguard.common.service.totp.impl

import arrow.core.Either
import com.artemchep.keyguard.common.exception.OtpCodeGenerationException
import com.artemchep.keyguard.common.exception.OtpEmptySecretKeyException
import com.artemchep.keyguard.common.exception.OtpInvalidSecretKeyException
import com.artemchep.keyguard.common.model.Argon2Mode
import com.artemchep.keyguard.common.model.CryptoHashAlgorithm
import com.artemchep.keyguard.common.model.TotpCode
import com.artemchep.keyguard.common.model.TotpToken
import com.artemchep.keyguard.common.service.text.Base32Service
import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.test.TestCryptoGenerator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class TotpServiceImplTest {
    @Test
    fun `generate returns Right for valid totp token`() {
        // RFC 6238, appendix B: the last second of a period.
        val timestamp = Instant.fromEpochSeconds(1_111_111_109)
        val counter = TotpCode.TimeBasedCounter(
            timestamp = timestamp,
            expiration = Instant.fromEpochSeconds(1_111_111_110),
            duration = 30.seconds,
        )
        // The secret of a vector is as long as its hash.
        val vectors = listOf(
            Triple(CryptoHashAlgorithm.SHA_1, 20, "07081804"),
            Triple(CryptoHashAlgorithm.SHA_256, 32, "68084774"),
            Triple(CryptoHashAlgorithm.SHA_512, 64, "25091201"),
        )
        for ((algorithm, secretLength, code) in vectors) {
            val service = createRealService(RFC_SECRET.repeat(4).take(secretLength))
            val result = service.generate(
                token = createTotpToken("valid", digits = 8, algorithm = algorithm),
                timestamp = timestamp,
            )

            val right = assertIs<Either.Right<TotpCode>>(result)
            assertEquals(TotpCode(code, counter), right.value, "$algorithm")
        }
    }

    @Test
    fun `generate counts hotp codes from the counter and the offset`() {
        val service = createRealService(RFC_SECRET)
        // RFC 4226, appendix D.
        val codes = listOf("755224", "287082", "359152")
        fun generate(
            counter: Long,
            offset: Int,
        ): TotpCode {
            val result = service.generate(
                token = createHotpToken("valid", counter = counter),
                timestamp = TEST_INSTANT,
                offset = offset,
            )
            return assertIs<Either.Right<TotpCode>>(result).value
        }

        codes.forEachIndexed { index, code ->
            val expected = TotpCode(code, TotpCode.IncrementBasedCounter(index.toLong()))
            assertEquals(expected, generate(counter = index.toLong(), offset = 0))
            if (index > 0) {
                assertEquals(expected, generate(counter = index - 1L, offset = 1))
            }
        }
    }

    @Test
    fun `generate returns empty secret exception for blank secret`() {
        val service = TotpServiceImpl(
            base32Service = FakeBase32Service(),
            cryptoGenerator = FakeCryptoGenerator(),
        )

        val result = service.generate(
            token = createTotpToken(""),
            timestamp = TEST_INSTANT,
        )

        val left = assertIs<Either.Left<Throwable>>(result)
        assertIs<OtpEmptySecretKeyException>(left.value)
    }

    @Test
    fun `generate returns invalid secret exception when decoded key is empty`() {
        val service = TotpServiceImpl(
            base32Service = FakeBase32Service(
                decodedValues = mapOf(
                    "invalid" to byteArrayOf(),
                ),
            ),
            cryptoGenerator = FakeCryptoGenerator(),
        )

        val result = service.generate(
            token = createTotpToken("invalid"),
            timestamp = TEST_INSTANT,
        )

        val left = assertIs<Either.Left<Throwable>>(result)
        assertIs<OtpInvalidSecretKeyException>(left.value)
    }

    @Test
    fun `generate wraps unexpected crypto failures`() {
        val cause = IllegalStateException("boom")
        val service = TotpServiceImpl(
            base32Service = FakeBase32Service(
                decodedValues = mapOf(
                    "valid" to byteArrayOf(0x01),
                ),
            ),
            cryptoGenerator = FakeCryptoGenerator(
                hmacThrowable = cause,
            ),
        )

        val result = service.generate(
            token = createTotpToken("valid"),
            timestamp = TEST_INSTANT,
        )

        val left = assertIs<Either.Left<Throwable>>(result)
        val error = assertIs<OtpCodeGenerationException>(left.value)
        assertSame(cause, error.cause)
    }

    @Test
    fun `generate rejects md5 totp token`() {
        val service = createService()

        val result = service.generate(
            token = createTotpToken(
                keyBase32 = "valid",
                algorithm = CryptoHashAlgorithm.MD5,
            ),
            timestamp = TEST_INSTANT,
        )

        val left = assertIs<Either.Left<Throwable>>(result)
        val error = assertIs<OtpCodeGenerationException>(left.value)
        assertIs<IllegalArgumentException>(error.cause)
    }

    @Test
    fun `generate rejects short hmac output`() {
        val service = TotpServiceImpl(
            base32Service = FakeBase32Service(
                decodedValues = mapOf(
                    "valid" to byteArrayOf(0x01),
                ),
            ),
            cryptoGenerator = FakeCryptoGenerator(
                hmacResult = HOTP_SHORT_HASH_OFFSET_13,
            ),
        )

        val result = service.generate(
            token = createTotpToken("valid"),
            timestamp = TEST_INSTANT,
        )

        val left = assertIs<Either.Left<Throwable>>(result)
        val error = assertIs<OtpCodeGenerationException>(left.value)
        assertIs<IllegalArgumentException>(error.cause)
    }

    @Test
    fun `generate rejects ten digit totp token`() {
        val service = createService()

        val result = service.generate(
            token = createTotpToken("valid", digits = 10),
            timestamp = TEST_INSTANT,
        )

        val left = assertIs<Either.Left<Throwable>>(result)
        val error = assertIs<OtpCodeGenerationException>(left.value)
        assertIs<IllegalArgumentException>(error.cause)
    }

    @Test
    fun `generate rejects ten digit hotp token`() {
        val service = createService()

        val result = service.generate(
            token = createHotpToken("valid", digits = 10),
            timestamp = TEST_INSTANT,
        )

        val left = assertIs<Either.Left<Throwable>>(result)
        val error = assertIs<OtpCodeGenerationException>(left.value)
        assertIs<IllegalArgumentException>(error.cause)
    }
}

private fun createService() = TotpServiceImpl(
    base32Service = FakeBase32Service(
        decodedValues = mapOf(
            "valid" to byteArrayOf(0x01),
        ),
    ),
    cryptoGenerator = FakeCryptoGenerator(
        hmacResult = HOTP_HASH_123456,
    ),
)

/** Runs the real HMAC with the [secret] behind the "valid" key. */
private fun createRealService(secret: String) = TotpServiceImpl(
    base32Service = FakeBase32Service(
        decodedValues = mapOf(
            "valid" to secret.encodeToByteArray(),
        ),
    ),
    cryptoGenerator = NativeCryptoGenerator(),
)

private fun createTotpToken(
    keyBase32: String,
    digits: Int = 6,
    algorithm: CryptoHashAlgorithm = CryptoHashAlgorithm.SHA_1,
) = TotpToken.TotpAuth(
    algorithm = algorithm,
    keyBase32 = keyBase32,
    raw = keyBase32,
    digits = digits,
    period = 30L,
)

private fun createHotpToken(
    keyBase32: String,
    digits: Int = 6,
    counter: Long = 0L,
) = TotpToken.HotpAuth(
    algorithm = CryptoHashAlgorithm.SHA_1,
    keyBase32 = keyBase32,
    raw = keyBase32,
    digits = digits,
    counter = counter,
)

private class FakeBase32Service(
    private val decodedValues: Map<String, ByteArray> = emptyMap(),
) : Base32Service {
    override fun encode(bytes: ByteArray): ByteArray = bytes

    override fun decode(bytes: ByteArray): ByteArray = decodedValues[bytes.decodeToString()]
        ?: bytes
}

private class FakeCryptoGenerator(
    private val hmacResult: ByteArray = HOTP_HASH_123456,
    private val hmacThrowable: Throwable? = null,
) : TestCryptoGenerator() {
    override fun hkdf(
        seed: ByteArray,
        salt: ByteArray?,
        info: ByteArray?,
        length: Int,
    ): ByteArray = byteArrayOf()

    override fun pbkdf2(
        seed: ByteArray,
        salt: ByteArray,
        iterations: Int,
        length: Int,
    ): ByteArray = byteArrayOf()

    override fun argon2(
        mode: Argon2Mode,
        seed: ByteArray,
        salt: ByteArray,
        iterations: Int,
        memoryKb: Int,
        parallelism: Int,
    ): ByteArray = byteArrayOf()

    override fun seed(length: Int): ByteArray = byteArrayOf()

    override fun hmac(
        key: ByteArray,
        data: ByteArray,
        algorithm: CryptoHashAlgorithm,
    ): ByteArray {
        hmacThrowable?.let { throw it }
        return hmacResult
    }

    override fun hashSha1(data: ByteArray): ByteArray = byteArrayOf()

    override fun hashSha256(data: ByteArray): ByteArray = byteArrayOf()

    override fun hashMd5(data: ByteArray): ByteArray = byteArrayOf()

    override fun uuid(): String = "uuid"

    override fun random(): Int = 0

    override fun random(range: IntRange): Int = range.first
}

/** The secret of the test vectors in RFC 4226 and RFC 6238. */
private const val RFC_SECRET = "12345678901234567890"

private val HOTP_HASH_123456 = byteArrayOf(
    0x00,
    0x01,
    0xE2.toByte(),
    0x40,
    0x00,
    0x00,
    0x00,
    0x00,
    0x00,
    0x00,
    0x00,
    0x00,
    0x00,
    0x00,
    0x00,
    0x00,
    0x00,
    0x00,
    0x00,
    0x00,
)

private val HOTP_SHORT_HASH_OFFSET_13 = byteArrayOf(
    0x00,
    0x01,
    0xE2.toByte(),
    0x40,
    0x00,
    0x00,
    0x00,
    0x00,
    0x00,
    0x00,
    0x00,
    0x00,
    0x00,
    0x00,
    0x00,
    0x0D,
)

private val TEST_INSTANT = Instant.fromEpochSeconds(1_700_000_000)
