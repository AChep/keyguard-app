package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.exception.DecodeException
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.provider.bitwarden.codec.decryptMetadata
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
            attachment("global:file.pdf", "global:file-key").decryptMetadata(
                item = testFieldCrypto { throw cancelled },
                owner = prefixDecryptor("global"),
            )
        }

        assertSame(cancelled, thrown)
    }

    @Test
    fun `unrelated failures do not try the owner key`() {
        val failure = IllegalStateException("Unexpected failure")
        val thrown = assertFailsWith<IllegalStateException> {
            attachment("global:file.pdf", "global:file-key").decryptMetadata(
                item = testFieldCrypto { throw failure },
                owner = prefixDecryptor("global"),
            )
        }

        assertSame(failure, thrown)
    }

    @Test
    fun `cipher-key attachment metadata decrypts with first candidate`() {
        val attachment = attachment(
            fileName = "item:file.pdf",
            keyBase64 = "item:file-key",
        )

        val decrypted = attachment.decryptMetadata(
            item = prefixDecryptor("item"),
            owner = prefixDecryptor("global"),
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

        val decrypted = attachment.decryptMetadata(
            item = prefixDecryptor("item"),
            owner = prefixDecryptor("global"),
        )

        assertEquals("file.pdf", decrypted.fileName)
        assertEquals("file-key", decrypted.keyBase64)
    }

    @Test
    fun `name and file key must decrypt with the same key`() {
        assertFailsWith<DecodeException> {
            attachment("item:file.pdf", "global:file-key").decryptMetadata(
                item = prefixDecryptor("item"),
                owner = prefixDecryptor("global"),
            )
        }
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
    if (!cipher.startsWith(cipherPrefix)) {
        throw DecodeException("Unexpected key", IllegalArgumentException("Expected $cipherPrefix"))
    }
    cipher.removePrefix(cipherPrefix)
}
