package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.test.testFieldCrypto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlinx.coroutines.CancellationException

class DownloadAttachmentMetadataImplTest {
    @Test
    fun `cancelled decryption does not try the next key`() {
        val cancelled = CancellationException("Stopped decrypting")
        val thrown = assertFailsWith<CancellationException> {
            BitwardenCipher.Attachment.decryptMetadata(
                attachment = attachment("global:file.pdf", "global:file-key"),
                cryptoCandidates = listOf(
                    testFieldCrypto { throw cancelled },
                    prefixDecryptor("global"),
                ),
            )
        }

        assertSame(cancelled, thrown)
    }

    @Test
    fun `cipher-key attachment metadata decrypts with first candidate`() {
        val attachment = attachment(
            fileName = "item:file.pdf",
            keyBase64 = "item:file-key",
        )

        val decrypted = BitwardenCipher.Attachment.decryptMetadata(
            attachment = attachment,
            cryptoCandidates = listOf(
                prefixDecryptor("item"),
                prefixDecryptor("global"),
            ),
        )

        assertEquals("file.pdf", decrypted.fileName)
        assertEquals("file-key", decrypted.keyBase64)
    }

    @Test
    fun `legacy attachment metadata decrypts with fallback candidate`() {
        val attachment = attachment(
            fileName = "global:file.pdf",
            keyBase64 = "global:file-key",
        )

        val decrypted = BitwardenCipher.Attachment.decryptMetadata(
            attachment = attachment,
            cryptoCandidates = listOf(
                prefixDecryptor("item"),
                prefixDecryptor("global"),
            ),
        )

        assertEquals("file.pdf", decrypted.fileName)
        assertEquals("file-key", decrypted.keyBase64)
    }
}

private fun attachment(
    fileName: String,
    keyBase64: String,
) = BitwardenCipher.Attachment.Remote(
    id = "attachment-1",
    url = "https://example.com/attachment",
    fileName = fileName,
    keyBase64 = keyBase64,
    size = 1L,
)

private fun prefixDecryptor(
    prefix: String,
) = testFieldCrypto { cipher ->
    val cipherPrefix = "$prefix:"
    check(cipher.startsWith(cipherPrefix)) {
        "Expected cipher text to start with '$cipherPrefix'."
    }
    cipher.removePrefix(cipherPrefix)
}
