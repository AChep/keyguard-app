package com.artemchep.keyguard.provider.bitwarden.mapper

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.PasswordStrength
import com.artemchep.keyguard.common.usecase.GetPasswordStrength
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.feature.environments.EnvironmentDefinition
import com.artemchep.keyguard.feature.environments.EnvironmentPayload
import com.artemchep.keyguard.feature.environments.editableDefinition
import com.artemchep.keyguard.feature.environments.runnableDefinition
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadFile
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadRef
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest

class CipherMappingTest {
    @Test
    fun `an environment with nothing stored is an empty environment that can be edited`() {
        val payload = BitwardenCipher.Environment().toDomain()
        assertEquals(EnvironmentDefinition(), payload.editableDefinition())
        assertEquals(EnvironmentDefinition(), payload.runnableDefinition())

        // A document this version does not read stays read-only.
        val document = """{"version":2}"""
        assertEquals(EnvironmentPayload.Unsupported(document), BitwardenCipher.Environment(document).toDomain())
    }

    @Test
    fun `a one-time password that does not parse is kept as unsupported`() = runTest {
        val login = BitwardenCipher.Login(uris = emptyList(), totp = UNSUPPORTED_TOTP)
            .toDomain(getPasswordStrength = fakeGetPasswordStrength)

        assertNull(login.totp)
        assertEquals(UNSUPPORTED_TOTP, login.totpUnsupported)
        assertEquals(UNSUPPORTED_TOTP, login.totpRaw)
    }

    @Test
    fun `a one-time password that parses is not unsupported`() = runTest {
        val login = BitwardenCipher.Login(uris = emptyList(), totp = SUPPORTED_TOTP)
            .toDomain(getPasswordStrength = fakeGetPasswordStrength)

        assertEquals(SUPPORTED_TOTP, login.totp?.raw)
        assertNull(login.totpUnsupported)
        assertEquals(SUPPORTED_TOTP, login.totpRaw)
    }

    @Test
    fun `a blank one-time password is not unsupported`() = runTest {
        val login = BitwardenCipher.Login(uris = emptyList(), totp = " ")
            .toDomain(getPasswordStrength = fakeGetPasswordStrength)

        assertNull(login.totp)
        assertNull(login.totpUnsupported)
    }

    @Test
    fun `cipher links map as canonical distinct domain links`() = runTest {
        val cipher = BitwardenCipher(
            accountId = "account-1",
            cipherId = "cipher-1",
            revisionDate = TEST_INSTANT,
            createdDate = TEST_INSTANT,
            service = BitwardenService(),
            name = "Linked item",
            notes = "",
            favorite = false,
            links = listOf(
                BitwardenCipher.Link(TARGET_REMOTE_ID.uppercase()),
                BitwardenCipher.Link(TARGET_REMOTE_ID),
                BitwardenCipher.Link(OTHER_REMOTE_ID),
            ),
            reprompt = BitwardenCipher.RepromptType.None,
            type = BitwardenCipher.Type.SecureNote,
            secureNote = BitwardenCipher.SecureNote(),
        )

        val domain = cipher.toDomain(
            getPasswordStrength = fakeGetPasswordStrength,
        )

        assertEquals(
            listOf(
                DSecret.Link(TARGET_REMOTE_ID),
                DSecret.Link(OTHER_REMOTE_ID),
            ),
            domain.links,
        )
    }

    @Test
    fun `login uri signatures map to domain model`() = runTest {
        val fingerprint = "00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF"
        val cipher = BitwardenCipher(
            accountId = "account-1",
            cipherId = "cipher-1",
            revisionDate = TEST_INSTANT,
            createdDate = TEST_INSTANT,
            service = BitwardenService(
                remote = BitwardenService.Remote(
                    id = "remote-cipher-1",
                    revisionDate = TEST_INSTANT,
                    deletedDate = null,
                ),
            ),
            keyBase64 = "cipher-key",
            name = "Android Login",
            notes = "",
            favorite = false,
            reprompt = BitwardenCipher.RepromptType.None,
            type = BitwardenCipher.Type.Login,
            login = BitwardenCipher.Login(
                uris = listOf(
                    BitwardenCipher.Login.Uri(
                        uri = "androidapp://com.example.app",
                        signatures = listOf(
                            BitwardenCipher.Login.Uri.Signature(
                                certFingerprintSha256 = fingerprint,
                            ),
                        ),
                    ),
                ),
            ),
        )

        val domain = cipher.toDomain(
            getPasswordStrength = fakeGetPasswordStrength,
        )

        assertEquals(fingerprint, domain.uris.single().signatures.single().certFingerprintSha256)
    }

    @Test
    fun `pending local attachment makes cipher unsynced without exposing staged upload metadata`() = runTest {
        val pendingUpload = PendingUploadFile(
            ref = PendingUploadRef("/tmp/cipher-1.attachment-1.bin"),
            plainSize = 123L,
            encryptedSize = 321L,
        )
        val cipher = BitwardenCipher(
            accountId = "account-1",
            cipherId = "cipher-1",
            revisionDate = TEST_INSTANT,
            createdDate = TEST_INSTANT,
            service = BitwardenService(
                remote = BitwardenService.Remote(
                    id = "remote-cipher-1",
                    revisionDate = TEST_INSTANT,
                    deletedDate = null,
                ),
            ),
            keyBase64 = "cipher-key",
            name = "Quarterly report",
            notes = "",
            favorite = false,
            attachments = listOf(
                BitwardenCipher.Attachment.Local(
                    id = "attachment-1",
                    url = "file:///tmp/invoice.pdf",
                    fileName = "invoice.pdf",
                    size = 123L,
                    keyBase64 = "attachment-key",
                    pendingUpload = pendingUpload,
                ),
            ),
            reprompt = BitwardenCipher.RepromptType.None,
            type = BitwardenCipher.Type.SecureNote,
            secureNote = BitwardenCipher.SecureNote(),
        )

        val domain = cipher.toDomain(
            getPasswordStrength = fakeGetPasswordStrength,
        )

        assertFalse(domain.synced)
        val attachment = assertIs<com.artemchep.keyguard.common.model.DSecret.Attachment.Local>(
            domain.attachments.single(),
        )
        assertEquals("file:///tmp/invoice.pdf", attachment.url)
        assertEquals("invoice.pdf", attachment.fileName)
        assertEquals("attachment-key", attachment.keyBase64)
        assertEquals(123L, attachment.size)
    }
}

private val TEST_INSTANT = Instant.parse("2024-01-01T00:00:00Z")
private const val SUPPORTED_TOTP = "otpauth://totp/Example?secret=JBSWY3DPEHPK3PXP"
private const val UNSUPPORTED_TOTP = "otpauth://totp/Example?secret=JBSWY3DPEHPK3PXP&digits=10"
private const val TARGET_REMOTE_ID = "b0eebc99-9c0b-4ef8-bb6d-6bb9bd380a12"
private const val OTHER_REMOTE_ID = "c0eebc99-9c0b-4ef8-bb6d-6bb9bd380a13"

private val fakeGetPasswordStrength = object : GetPasswordStrength {
    override fun invoke(password: String): IO<PasswordStrength> = ioEffect {
        error("unused in cipher mapping tests")
    }
}
