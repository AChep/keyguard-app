package com.artemchep.keyguard.feature.attachmentpreview

import com.artemchep.keyguard.common.service.crypto.PemBlock
import com.artemchep.keyguard.common.service.crypto.PemKeyFormat
import com.artemchep.keyguard.common.service.crypto.PemParseResult
import com.artemchep.keyguard.common.service.crypto.PemParser
import com.artemchep.keyguard.common.service.crypto.PemParserUnsupported
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.attachment_preview_pem_public_key_fingerprint_sha256
import com.artemchep.keyguard.res.attachment_preview_pem_version_value
import com.artemchep.keyguard.test.TestTranslator
import com.artemchep.keyguard.test.testCopyText
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import org.jetbrains.compose.resources.PluralStringResource
import org.jetbrains.compose.resources.StringResource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

class AttachmentPreviewPemDecoderTest {
    @Test
    fun `certificate block shows details and source`() = runTest {
        val source = """
            -----BEGIN CERTIFICATE-----
            AQID
            -----END CERTIFICATE-----
        """.trimIndent() + "\n"
        val decoder = testPemDecoder(
            parser = successParser(certificate()),
            translator = FormattingTestTranslator,
        )

        val content = decoder.decode("cert.pem", source.encodeToByteArray(), testCopyText())

        val pem = assertIs<AttachmentPreviewContent.Pem>(content)
        assertEquals(source, pem.source?.text)
        assertNotNull(pem.onCopy)
        val section = pem.items.filterIsInstance<VaultViewItem.Section>().single()
        assertEquals("pem.0.section", section.id)
        assertTrue(section.text!!.contains("example.com"))
        val details = pem.items.filterIsInstance<VaultViewItem.Table>().single()
        assertEquals("pem.0.details", details.id)
        assertTrue(details.rows.any { it.value == "CN=example.com" })
        assertTrue(details.rows.any { it.value == "EC P-256" })
        assertTrue(
            details.rows.any {
                it.value == FormattingTestTranslator.translate(Res.string.attachment_preview_pem_version_value, 3)
            },
        )
        assertTrue(details.rows.any { it.value == "AA:BB:CC:DD EE:FF" })
    }

    @Test
    fun `expired and not-yet-valid certificates show status banners`() = runTest {
        val pemText = """
            -----BEGIN CERTIFICATE-----
            AQID
            -----END CERTIFICATE-----
        """.trimIndent() + "\n"
        val expiredDecoder = testPemDecoder(
            parser = successParser(certificate(notAfter = NOW - 1.days)),
        )
        val expiredItems = assertIs<AttachmentPreviewContent.Pem>(
            expiredDecoder.decode("expired.pem", pemText.encodeToByteArray(), testCopyText()),
        ).items
        assertTrue(expiredItems.any { it is VaultViewItem.Info && it.id == "pem.0.expired" })

        val futureDecoder = testPemDecoder(
            parser = successParser(certificate(notBefore = NOW + 1.days, notAfter = NOW + 30.days)),
        )
        val futureItems = assertIs<AttachmentPreviewContent.Pem>(
            futureDecoder.decode("future.pem", pemText.encodeToByteArray(), testCopyText()),
        ).items
        assertTrue(futureItems.any { it is VaultViewItem.Info && it.id == "pem.0.notYetValid" })
    }

    @Test
    fun `unencrypted private key shows warning banner and encrypted omits it`() = runTest {
        val pemText = """
            -----BEGIN PRIVATE KEY-----
            AQID
            -----END PRIVATE KEY-----
        """.trimIndent() + "\n"
        val unencrypted = assertIs<AttachmentPreviewContent.Pem>(
            testPemDecoder(
                parser = successParser(
                    PemBlock.PrivateKey(
                        label = "PRIVATE KEY",
                        byteLength = 32,
                        format = PemKeyFormat.PKCS8,
                        encrypted = false,
                        keyType = "Ed25519",
                        encryptionAlgorithm = null,
                        publicSha256FingerprintHex = null,
                        comment = null,
                    ),
                ),
            ).decode("id.pem", pemText.encodeToByteArray(), testCopyText()),
        )
        assertTrue(unencrypted.items.any { it is VaultViewItem.Info && it.id == "pem.0.unencrypted" })

        val encrypted = assertIs<AttachmentPreviewContent.Pem>(
            testPemDecoder(
                parser = successParser(
                    PemBlock.PrivateKey(
                        label = "ENCRYPTED PRIVATE KEY",
                        byteLength = 64,
                        format = PemKeyFormat.PKCS8,
                        encrypted = true,
                        keyType = null,
                        encryptionAlgorithm = "PBES2, AES-256-CBC",
                        publicSha256FingerprintHex = null,
                        comment = "deploy@prod",
                    ),
                ),
                translator = FormattingTestTranslator,
            ).decode("enc.pem", pemText.encodeToByteArray(), testCopyText()),
        )
        assertTrue(encrypted.items.none { it is VaultViewItem.Info })
        val rows = encrypted.items.filterIsInstance<VaultViewItem.Table>().single().rows
        assertTrue(rows.any { "PBES2, AES-256-CBC" in it.value })
        assertTrue(rows.any { it.value == "deploy@prod" })
    }

    @Test
    fun `public key and openssh fingerprints use their canonical formats`() = runTest {
        val pemText = """
            -----BEGIN PUBLIC KEY-----
            AQID
            -----END PUBLIC KEY-----
        """.trimIndent() + "\n"
        val decoder = testPemDecoder(
            parser = successParser(
                PemBlock.PublicKey(
                    label = "PUBLIC KEY",
                    byteLength = 44,
                    format = PemKeyFormat.SPKI,
                    keyType = "Ed25519",
                    sha256FingerprintHex = "01:02:03:04:05:06",
                ),
                PemBlock.PrivateKey(
                    label = "OPENSSH PRIVATE KEY",
                    byteLength = 128,
                    format = PemKeyFormat.OPENSSH,
                    encrypted = true,
                    keyType = "Ed25519",
                    encryptionAlgorithm = "aes256-ctr",
                    publicSha256FingerprintHex = "SHA256:AbCdEfGhIjKlMnOpQrStUvWxYz0123456789+/abcde",
                    comment = "alice@host",
                ),
            ),
            translator = FormattingTestTranslator,
        )

        val pem = assertIs<AttachmentPreviewContent.Pem>(
            decoder.decode("keys.pem", pemText.encodeToByteArray(), testCopyText()),
        )
        val tables = pem.items.filterIsInstance<VaultViewItem.Table>()
        assertEquals(2, tables.size)
        val fingerprintTitle = FormattingTestTranslator.translate(
            Res.string.attachment_preview_pem_public_key_fingerprint_sha256,
        )
        val pubRow = tables[0].rows.single { it.title == fingerprintTitle }
        assertEquals("01:02:03:04 05:06", pubRow.value)
        val sshRow = tables[1].rows.single { it.title == fingerprintTitle }
        assertEquals("SHA256:AbCdEfGhIjKlMnOpQrStUvWxYz0123456789+/abcde", sshRow.value)
    }

    @Test
    fun `opaque malformed and skipped blocks are reported`() = runTest {
        val pemText = """
            -----BEGIN DH PARAMETERS-----
            AQID
            -----END DH PARAMETERS-----
        """.trimIndent() + "\n"
        val decoder = testPemDecoder(
            parser = testPemParser(
                PemParseResult.Success(
                    blocks = listOf(
                        PemBlock.Opaque(label = "DH PARAMETERS", byteLength = 256),
                        PemBlock.Malformed(label = "CERTIFICATE", byteLength = 4),
                    ),
                    skippedBlocks = 3,
                ),
            ),
        )

        val pem = assertIs<AttachmentPreviewContent.Pem>(
            decoder.decode("bundle.pem", pemText.encodeToByteArray(), testCopyText()),
        )
        assertEquals("pem.skipped", pem.items.first().id)
        assertIs<VaultViewItem.Info>(pem.items.first())
        val opaqueTable = pem.items.filterIsInstance<VaultViewItem.Table>().single { it.id == "pem.0.details" }
        assertEquals(1, opaqueTable.rows.size)
        assertTrue(pem.items.any { it is VaultViewItem.Info && it.id == "pem.1.malformed" })
    }

    @Test
    fun `falls back to plain text when no pem blocks are found or parser is unsupported`() = runTest {
        val plain = "not a pem file"
        val emptyContent = testPemDecoder(
            parser = testPemParser(PemParseResult.Empty),
        ).decode("notes.pem", plain.encodeToByteArray(), testCopyText())
        assertEquals(plain, assertIs<AttachmentPreviewContent.Text>(emptyContent).text)

        val unsupportedContent = testPemDecoder(parser = PemParserUnsupported)
            .decode("notes.pem", plain.encodeToByteArray(), testCopyText())
        assertEquals(plain, assertIs<AttachmentPreviewContent.Text>(unsupportedContent).text)
    }

    @Test
    fun `binary non-pem file returns text decode error`() = runTest {
        val binary = byteArrayOf(0x00, 0x01, 0x02, 0x03)
        val content = testPemDecoder(
            parser = testPemParser(PemParseResult.Empty),
        ).decode("raw.pem", binary, testCopyText())
        assertEquals(
            AttachmentPreviewError.TextDecode,
            assertIs<AttachmentPreviewContent.Error>(content).type,
        )
    }

    private fun successParser(vararg blocks: PemBlock): PemParser =
        testPemParser(PemParseResult.Success(blocks = blocks.toList()))

    private fun certificate(
        notBefore: Instant = NOW - 10.days,
        notAfter: Instant = NOW + 30.days,
    ) = PemBlock.Certificate(
        label = "CERTIFICATE",
        byteLength = 512,
        subject = "CN=example.com",
        subjectCommonName = "example.com",
        issuer = "CN=Example CA",
        issuerCommonName = "Example CA",
        notBefore = notBefore,
        notAfter = notAfter,
        serialNumberHex = "01:02:03:04",
        sha256FingerprintHex = "AA:BB:CC:DD:EE:FF",
        keyType = "EC P-256",
        signatureAlgorithm = "ecdsa-with-SHA256",
        version = 3,
        isCa = false,
    )

    private companion object {
        val NOW: Instant = Instant.fromEpochSeconds(1_760_000_000L)
    }
}

internal fun testPemParser(result: PemParseResult): PemParser = object : PemParser {
    override fun parse(data: ByteArray, maxBlocks: Int): PemParseResult = result
}

internal fun testPemDecoder(
    parser: PemParser = PemParserUnsupported,
    now: Instant = Instant.fromEpochSeconds(1_760_000_000L),
    translator: TranslatorScope = TestTranslator,
): AttachmentPreviewPemDecoder = AttachmentPreviewPemDecoder(
    parser = parser,
    dateFormatter = object : DateFormatter {
        override fun formatDate(instant: Instant): String = instant.toString()
        override fun formatDateTime(instant: Instant): String = instant.toString()
        override suspend fun formatDateShort(date: LocalDate): String = date.toString()
        override fun formatDateMedium(date: LocalDate): String = date.toString()
        override fun formatTimeShort(time: LocalTime): String = time.toString()
    },
    translator = translator,
    clock = object : Clock {
        override fun now(): Instant = now
    },
)

internal object FormattingTestTranslator : TranslatorScope {
    override suspend fun translate(res: StringResource): String = res.toString()

    override suspend fun translate(res: StringResource, vararg args: Any): String =
        "$res(${args.joinToString(", ")})"

    override suspend fun translate(
        res: PluralStringResource,
        quantity: Int,
        vararg args: Any,
    ): String = "$res($quantity; ${args.joinToString(", ")})"
}
