package com.artemchep.keyguard.feature.attachmentpreview

import com.artemchep.keyguard.crypto.NativePemParser
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.test.testCopyText
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * Runs the PEM attachment preview end-to-end against [NativePemParser].
 */
class AttachmentPreviewPemDecoderJvmTest {
    private val decoder = testPemDecoder(
        parser = NativePemParser,
        now = Instant.fromEpochSeconds(1_800_000_000L),
        translator = FormattingTestTranslator,
    )

    @Test
    fun `ec certificate chain previews both leaf and ca`() = runTest {
        val content = decoder.decode("fullchain.pem", EC_CERT_CHAIN_PEM.encodeToByteArray(), testCopyText())

        val pem = assertIs<AttachmentPreviewContent.Pem>(content)
        assertEquals(EC_CERT_CHAIN_PEM, pem.source?.text)
        assertNotNull(pem.onCopy)
        val tables = pem.items.filterIsInstance<VaultViewItem.Table>()
        assertEquals(listOf("pem.0.details", "pem.1.details"), tables.map { it.id })
        assertTrue(tables[0].rows.any { it.value == "CN=Keyguard Test EC Client" })
        assertTrue(tables[0].rows.any { it.value == "EC P-256" })
        assertTrue(tables[1].rows.any { it.value == "CN=Keyguard Test CA" })
    }

    @Test
    fun `legacy encrypted private key and plain text fallback`() = runTest {
        val encrypted = """
            -----BEGIN RSA PRIVATE KEY-----
            Proc-Type: 4,ENCRYPTED
            DEK-Info: AES-256-CBC,0123456789ABCDEF0123456789ABCDEF

            AQIDBAUGBwgJCgsMDQ4PEA==
            -----END RSA PRIVATE KEY-----
        """.trimIndent()
        val pem = assertIs<AttachmentPreviewContent.Pem>(
            decoder.decode("key.pem", encrypted.encodeToByteArray(), testCopyText()),
        )
        val rows = pem.items.filterIsInstance<VaultViewItem.Table>().single().rows
        assertTrue(rows.any { it.value == "PKCS#1" })
        assertTrue(rows.any { "AES-256-CBC" in it.value })

        val plain = "just some notes"
        val fallback = decoder.decode("notes.pem", plain.encodeToByteArray(), testCopyText())
        assertEquals(plain, assertIs<AttachmentPreviewContent.Text>(fallback).text)
    }

    private companion object {
        val EC_CERT_CHAIN_PEM = """
            -----BEGIN CERTIFICATE-----
            MIIBgjCCASegAwIBAgIUHbab0FIC/Odi9WhMO7ijIau+yyYwCgYIKoZIzj0EAwIw
            GzEZMBcGA1UEAwwQS2V5Z3VhcmQgVGVzdCBDQTAeFw0yNjExMDIwNTU4MjVaFw0z
            NjEwMzAwNTU4MjVaMCIxIDAeBgNVBAMMF0tleWd1YXJkIFRlc3QgRUMgQ2xpZW50
            MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAENgitAZTP1YgfLO8/eJ5+UaKaJ2nN
            GPqjEQeJ5Qfz7s2bhiNkZzri3vw/4m7B8OtO0QiEZ6ZZQY1PH1kT0ki2EaNCMEAw
            HQYDVR0OBBYEFNBrtftKoqSfB6bix29HWLMKGWNKMB8GA1UdIwQYMBaAFEXm9JqV
            Jk0ePHj+REeDVlZyZyBdMAoGCCqGSM49BAMCA0kAMEYCIQCuoR1Z0Ilpj1ocV1J9
            E7zxsfLLvB47TlvomVHCK88eCAIhAMKTfW4PNAjE+RnheRYdcrmKvRHifHbMyJ+r
            5WhnhNy9
            -----END CERTIFICATE-----
            -----BEGIN CERTIFICATE-----
            MIIBazCCARCgAwIBAgIUJpkF94hikdfzld2p+oAd5GEacnEwCgYIKoZIzj0EAwIw
            GzEZMBcGA1UEAwwQS2V5Z3VhcmQgVGVzdCBDQTAeFw0yNjExMDIwNTU4MjVaFw0z
            NjEwMzAwNTU4MjVaMBsxGTAXBgNVBAMMEEtleWd1YXJkIFRlc3QgQ0EwWTATBgcq
            hkjOPQIBBggqhkjOPQMBBwNCAAQYs5LDJ9lPOeINn8PVxWws7PqOTf1K6YkeV4Nf
            2WtRujA43cwrEB+5viOjLa84sKQwrxZCJRy21WIAZhJFOBowozIwMDAdBgNVHQ4E
            FgQUReb0mpUmTR48eP5ER4NWVnJnIF0wDwYDVR0TAQH/BAUwAwEB/zAKBggqhkjO
            PQQDAgNJADBGAiEAtpU2o0x44ToLBh8jWU6BJM+UPl+oSQDx/jO0u+zSRG0CIQDa
            qQPVV24us6+jmRcoY7e+FCZLXJhcDkz2zvpP+9/Fmw==
            -----END CERTIFICATE-----
        """.trimIndent()
    }
}
