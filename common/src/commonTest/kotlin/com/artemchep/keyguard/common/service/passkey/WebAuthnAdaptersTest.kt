package com.artemchep.keyguard.common.service.passkey

import com.artemchep.keyguard.common.model.AddCredentialCipherRequestPasskeyData
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.test.createSecret
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class WebAuthnAdaptersTest {
    @Test
    fun `available passkeys exclude archived and deleted ciphers`() {
        val credential = credential("credential-id", "example.com")
        val visible = cipher(credential)
        val available = listOf(
            cipher(credential, archived = true),
            cipher(credential, deleted = true),
            visible,
        ).availablePasskeys()
        assertEquals(listOf(visible to credential), available)
        assertEquals(credential.credentialId, available.single().second.toWebAuthnCredential().credentialId)
    }

    // Like Apple's exclusion check: an archived passkey is still stored, the trash is not.
    @Test
    fun `stored passkeys keep archived ciphers and exclude deleted ones`() {
        val credential = credential("credential-id", "example.com")
        val archived = credential("archived-id", "example.com")
        val stored = listOf(
            cipher(archived, archived = true),
            cipher(credential, deleted = true),
            cipher(credential),
        ).storedPasskeyCredentials()
        assertEquals(listOf(archived, credential), stored)
    }

    @Test
    fun `registration storage mapping preserves credential fields`() {
        val source = credential("credential-id", "example.com").copy(
            counter = 7,
            prfSecret = "prf-secret",
        )
        val stored = source.toWebAuthnCredential().toAddCredentialCipherRequest()
        assertEquals(
            AddCredentialCipherRequestPasskeyData(
                credentialId = "credential-id",
                keyType = "public-key",
                keyAlgorithm = "ECDSA",
                keyCurve = "P-256",
                keyValue = "private-key",
                rpId = "example.com",
                rpName = "Example",
                counter = 7,
                userHandle = "dXNlcg",
                userName = "alice@example.com",
                userDisplayName = "Alice",
                discoverable = true,
                prfSecret = "prf-secret",
            ),
            stored,
        )
    }

    private fun cipher(
        credential: DSecret.Login.Fido2Credentials,
        archived: Boolean = false,
        deleted: Boolean = false,
    ) = createSecret(
        id = "cipher-1",
        name = "Cipher",
        accountId = "account-1",
        login = DSecret.Login(
            fido2Credentials = listOf(credential),
        ),
        revisionDate = TEST_INSTANT,
        createdDate = TEST_INSTANT,
        archivedDate = TEST_INSTANT.takeIf { archived },
        deletedDate = TEST_INSTANT.takeIf { deleted },
    )

    private fun credential(
        credentialId: String,
        rpId: String,
    ) = DSecret.Login.Fido2Credentials(
        credentialId = credentialId,
        keyType = "public-key",
        keyAlgorithm = "ECDSA",
        keyCurve = "P-256",
        keyValue = "private-key",
        rpId = rpId,
        rpName = "Example",
        counter = 0,
        userHandle = "dXNlcg",
        userName = "alice@example.com",
        userDisplayName = "Alice",
        discoverable = true,
        creationDate = TEST_INSTANT,
    )

    private companion object {
        val TEST_INSTANT = Instant.fromEpochMilliseconds(0)
    }
}
