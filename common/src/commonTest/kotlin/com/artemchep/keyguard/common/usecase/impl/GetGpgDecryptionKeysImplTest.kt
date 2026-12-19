package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpPrivateKey
import com.artemchep.keyguard.common.service.gpgagent.GpgAgentFields
import com.artemchep.keyguard.common.service.gpgagent.GpgAgentKeyMetadataKey
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.test.createSecret
import com.artemchep.keyguard.test.gpgMetadata
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest

class GetGpgDecryptionKeysImplTest {
    @Test
    fun `returns the private keys of active GPG keys and GPG secure notes`() = runTest {
        val date = Instant.parse("2024-02-01T00:00:00Z")
        val primary = createGpgCipher("primary", FINGERPRINT_1, privateKey = "private-1")
        val ciphers = listOf(
            primary,
            createGpgCipher("trashed", FINGERPRINT_2, privateKey = "private-2")
                .copy(deletedDate = date),
            createGpgCipher("archived", FINGERPRINT_2, privateKey = "private-2")
                .copy(archivedDate = date),
            createGpgCipher("public", FINGERPRINT_2, privateKey = null),
            createSecret(
                id = "note",
                type = DSecret.Type.SecureNote,
                fields = listOf(
                    textField(GpgAgentFields.PRIVATE_KEY_ARMORED, "private-3"),
                    textField(GpgAgentFields.FINGERPRINT, FINGERPRINT_3),
                ),
                gpgKey = DSecret.GpgKey(metadata = metadata(FINGERPRINT_3)),
            ),
            // The same key saved twice is returned once.
            primary.copy(id = "backup"),
        )

        val keys = GetGpgDecryptionKeysImpl(getCiphers = FakeGetCiphers(ciphers))
            .invoke()
            .bind()

        assertEquals(
            listOf(
                GpgOpenPgpPrivateKey("private-1", preferredFingerprint = FINGERPRINT_1),
                GpgOpenPgpPrivateKey("private-3", preferredFingerprint = FINGERPRINT_3),
            ),
            keys,
        )
    }

    @Test
    fun `returns nothing without a GPG private key`() = runTest {
        val ciphers = listOf(
            createSecret(id = "login"),
            createGpgCipher("public", FINGERPRINT_1, privateKey = null),
        )

        val keys = GetGpgDecryptionKeysImpl(getCiphers = FakeGetCiphers(ciphers))
            .invoke()
            .bind()

        assertEquals(emptyList<GpgOpenPgpPrivateKey>(), keys)
    }

    private class FakeGetCiphers(
        private val ciphers: List<DSecret>,
    ) : GetCiphers {
        override fun invoke(): Flow<List<DSecret>> = flowOf(ciphers)
    }

    private fun createGpgCipher(
        id: String,
        fingerprint: String,
        privateKey: String?,
    ): DSecret = createSecret(
        id = id,
        type = DSecret.Type.GpgKey,
        gpgKey = DSecret.GpgKey(
            privateKeyArmored = privateKey,
            publicKeyArmored = "public-key",
            fingerprint = fingerprint,
            metadata = metadata(fingerprint),
        ),
    )

    private fun metadata(fingerprint: String) = gpgMetadata(
        GpgAgentKeyMetadataKey(
            keygrip = "0123456789ABCDEF0123456789ABCDEF01234567",
            fingerprint = fingerprint,
            algorithm = "ED25519",
            capabilities = setOf("sign", "decrypt"),
        ),
    )

    private fun textField(name: String, value: String) = DSecret.Field(
        name = name,
        value = value,
        type = DSecret.Field.Type.Text,
    )

    private companion object {
        const val FINGERPRINT_1 = "ABCDEF0123456789ABCDEF0123456789ABCDEF01"
        const val FINGERPRINT_2 = "ABCDEF0123456789ABCDEF0123456789ABCDEF02"
        const val FINGERPRINT_3 = "ABCDEF0123456789ABCDEF0123456789ABCDEF03"
    }
}
