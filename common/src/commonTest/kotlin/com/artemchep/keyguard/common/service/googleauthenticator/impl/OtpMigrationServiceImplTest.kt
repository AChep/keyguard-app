package com.artemchep.keyguard.common.service.googleauthenticator.impl

import com.artemchep.keyguard.common.model.TotpToken
import com.artemchep.keyguard.common.service.googleauthenticator.model.OtpAuthMigrationData
import com.artemchep.keyguard.common.service.googleauthenticator.model.OtpAuthMigrationData.OtpParameters
import com.artemchep.keyguard.common.service.googleauthenticator.util.OtpMigrationParser
import com.artemchep.keyguard.common.service.text.impl.Base32ServiceImpl
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import io.ktor.http.encodeURLParameter
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OtpMigrationServiceImplTest {
    private val base64Service = Base64ServiceImpl()

    private val service = OtpMigrationServiceImpl(
        base32Service = Base32ServiceImpl(),
        otpMigrationParser = OtpMigrationParser(base64Service),
    )

    @Test
    fun `parse returns every account of the code`() {
        val uri = migrationUri(
            OtpAuthMigrationData(
                otpParameters = listOf(
                    params(secret = ByteArray(10) { 1 }, issuer = "Example", name = "alice"),
                    params(secret = ByteArray(10) { 2 }, issuer = null, name = "bob"),
                ),
            ),
        )

        val batch = service.parse(uri).getOrNull()

        assertNotNull(batch)
        assertEquals(listOf("Example", null), batch.entries.map { it.issuer })
        assertEquals(listOf("alice", "bob"), batch.entries.map { it.name })
        assertEquals(0, batch.unsupportedCount)
        batch.entries.forEach { entry ->
            val token = TotpToken.parse(entry.uri).getOrNull()
            assertIs<TotpToken.TotpAuth>(token)
            assertEquals(entry.secret, token.keyBase32)
        }
    }

    @Test
    fun `parse normalizes the secret`() {
        // Ten bytes of 0x01 are "AEAQCAIBAEAQCAIB" in Base32, no padding.
        val uri = migrationUri(
            OtpAuthMigrationData(
                otpParameters = listOf(
                    params(secret = ByteArray(10) { 1 }),
                ),
            ),
        )

        val entry = service.parse(uri).getOrNull()?.entries?.single()

        assertEquals("AEAQCAIBAEAQCAIB", entry?.secret)
    }

    @Test
    fun `parse keeps the batch position`() {
        val uri = migrationUri(
            OtpAuthMigrationData(
                otpParameters = listOf(params()),
                batchSize = 3,
                batchIndex = 1,
                batchId = 42,
            ),
        )

        val batch = service.parse(uri).getOrNull()

        assertEquals(3, batch?.batchSize)
        assertEquals(1, batch?.batchIndex)
        assertEquals(42, batch?.batchId)
    }

    @Test
    fun `parse counts the accounts of an unknown type`() {
        val uri = migrationUri(
            OtpAuthMigrationData(
                otpParameters = listOf(
                    params(secret = ByteArray(10) { 1 }),
                    params(secret = ByteArray(10) { 2 }, type = OtpParameters.Type.OTP_TYPE_UNSPECIFIED),
                ),
            ),
        )

        val batch = service.parse(uri).getOrNull()

        assertEquals(1, batch?.entries?.size)
        assertEquals(1, batch?.unsupportedCount)
    }

    @Test
    fun `parse counts the accounts Keyguard cannot generate codes for`() {
        val uri = migrationUri(
            OtpAuthMigrationData(
                otpParameters = listOf(
                    params(secret = ByteArray(10) { 1 }),
                    params(secret = ByteArray(10) { 2 }, algorithm = OtpParameters.Algorithm.ALGORITHM_MD5),
                ),
            ),
        )

        val batch = service.parse(uri).getOrNull()

        assertEquals(1, batch?.entries?.size)
        assertEquals(1, batch?.unsupportedCount)
    }

    @Test
    fun `parse fails on a link without data`() {
        assertTrue(service.parse("otpauth-migration://offline").isLeft())
    }

    @Test
    fun `handler accepts only migration links`() {
        assertNotNull(service.handler("otpauth-migration://offline?data=AA"))
        assertNotNull(service.handler("OTPAUTH-MIGRATION://offline?data=AA"))
        assertNull(service.handler("otpauth://totp/x?secret=AAAA"))
    }

    @Test
    fun `entry never prints its secret`() {
        val uri = migrationUri(
            OtpAuthMigrationData(
                otpParameters = listOf(params(secret = ByteArray(10) { 1 })),
            ),
        )

        val entry = service.parse(uri).getOrNull()!!.entries.single()

        assertTrue(entry.secret !in entry.toString())
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun migrationUri(data: OtpAuthMigrationData): String {
        val bytes = ProtoBuf.encodeToByteArray(data)
        val base64 = base64Service.encodeToString(bytes)
        return "otpauth-migration://offline?data=" + base64.encodeURLParameter()
    }

    private fun params(
        secret: ByteArray = ByteArray(10) { 7 },
        issuer: String? = "Issuer",
        name: String? = "name",
        type: OtpParameters.Type = OtpParameters.Type.OTP_TYPE_TOTP,
        algorithm: OtpParameters.Algorithm = OtpParameters.Algorithm.ALGORITHM_SHA1,
    ) = OtpParameters(
        secret = secret,
        name = name,
        issuer = issuer,
        algorithm = algorithm,
        digits = OtpParameters.DigitCount.DIGIT_COUNT_SIX,
        type = type,
    )
}
