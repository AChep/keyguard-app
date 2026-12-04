package com.artemchep.keyguard.provider.bitwarden.codec

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.test.testFieldCrypto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class CipherCryptoUriSignatureTest {
    @Test
    fun `login uri signatures are transformed with uri crypto`() {
        val transformed = cipher()
            .encrypt(
                item = prefixEncrypt,
                global = prefixEncrypt,
            )

        assertEquals(
            "enc($FINGERPRINT)",
            transformed.login?.uris?.single()?.signatures?.single()?.certFingerprintSha256,
        )
    }

    private fun cipher() = BitwardenCipher(
        accountId = "account-1",
        cipherId = "cipher-1",
        revisionDate = TEST_INSTANT,
        createdDate = TEST_INSTANT,
        service = BitwardenService(),
        name = "Cipher",
        notes = null,
        favorite = false,
        reprompt = BitwardenCipher.RepromptType.None,
        type = BitwardenCipher.Type.Login,
        login = BitwardenCipher.Login(
            uris = listOf(
                BitwardenCipher.Login.Uri(
                    uri = "androidapp://com.example.app",
                    signatures = listOf(
                        BitwardenCipher.Login.Uri.Signature(FINGERPRINT),
                    ),
                ),
            ),
        ),
    )

    private companion object {
        const val FINGERPRINT =
            "00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF"
        val TEST_INSTANT = Instant.parse("2024-01-01T00:00:00Z")
    }
}

private val prefixEncrypt = testFieldCrypto { value ->
    "enc($value)"
}
