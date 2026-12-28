package com.artemchep.keyguard.provider.bitwarden.codec

import com.artemchep.keyguard.copy.Base64ServiceJvm
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.crypto.CryptoGeneratorJvm
import com.artemchep.keyguard.provider.bitwarden.crypto.transformKey
import com.artemchep.keyguard.provider.bitwarden.crypto.transformString
import com.artemchep.keyguard.provider.bitwarden.sync.v2.createUploadTestCrypto
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadFile
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadRef
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.time.Instant

class CipherCodecAttachmentTest {
    private val cryptoGenerator = CryptoGeneratorJvm()

    private val base64Service = Base64ServiceJvm()

    private val crypto = createUploadTestCrypto(
        cryptoGenerator = cryptoGenerator,
        base64Service = base64Service,
        organizationKeys = mapOf(ORGANIZATION_ID to ByteArray(64) { index -> (index + 101).toByte() }),
    )

    private val codec = CipherCodec(crypto, cryptoGenerator)

    private val attachmentKeyBase64 = base64Service.encodeToString(ByteArray(64) { it.toByte() })

    @Test
    fun `personal attachment request encrypts the metadata with the user key`() {
        assertEncryptsMetadata(organizationId = null)
    }

    @Test
    fun `organization attachment request encrypts the metadata with the organization key`() {
        assertEncryptsMetadata(organizationId = ORGANIZATION_ID)
    }

    private fun assertEncryptsMetadata(organizationId: String?) {
        val request = codec.encodeAttachment(
            cipher = createCipher(organizationId),
            attachment = createAttachment(),
        )

        assertNotEquals(FILE_NAME, request.fileName)
        assertNotEquals(attachmentKeyBase64, request.key)
        val decryptor = crypto.decryptor(organizationId)
        assertEquals(FILE_NAME, decryptor.transformString(request.fileName))
        assertEquals(attachmentKeyBase64, decryptor.transformKey(request.key))
        assertEquals(321L, request.fileSize)
        assertEquals(false, request.adminRequest)
        assertEquals(TEST_INSTANT, request.lastKnownRevisionDate)
    }

    private fun createCipher(organizationId: String?) = BitwardenCipher(
        accountId = "account-1",
        cipherId = "cipher-1",
        organizationId = organizationId,
        revisionDate = TEST_INSTANT,
        createdDate = TEST_INSTANT,
        service = BitwardenService(
            remote = BitwardenService.Remote(
                id = "remote-cipher-1",
                revisionDate = TEST_INSTANT,
                deletedDate = null,
            ),
        ),
        // No key of its own: the owner key encrypts the metadata.
        keyBase64 = null,
        name = "Quarterly report",
        notes = "",
        favorite = false,
        reprompt = BitwardenCipher.RepromptType.None,
        type = BitwardenCipher.Type.SecureNote,
        secureNote = BitwardenCipher.SecureNote(),
    )

    private fun createAttachment() = BitwardenCipher.Attachment.Local(
        id = "attachment-1",
        url = "file:///tmp/$FILE_NAME",
        fileName = FILE_NAME,
        size = 123L,
        keyBase64 = attachmentKeyBase64,
        pendingUpload = PendingUploadFile(
            ref = PendingUploadRef("/tmp/cipher-1.attachment-1.bin"),
            plainSize = 123L,
            encryptedSize = 321L,
        ),
    )

    private companion object {
        const val ORGANIZATION_ID = "org-1"
        const val FILE_NAME = "AGENTS.pdf"
        val TEST_INSTANT: Instant = Instant.parse("2024-01-01T00:00:00Z")
    }
}
