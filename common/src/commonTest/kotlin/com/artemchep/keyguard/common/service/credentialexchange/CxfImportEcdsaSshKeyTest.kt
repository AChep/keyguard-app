package com.artemchep.keyguard.common.service.credentialexchange

import com.artemchep.keyguard.common.model.KeyPair
import com.artemchep.keyguard.common.service.credentialexchange.impl.mapImportSshKey
import com.artemchep.keyguard.common.service.credentialexchange.model.CxfCredential
import com.artemchep.keyguard.common.service.crypto.SshKeyImportResult
import com.artemchep.keyguard.test.FakeSshKeyImportService
import com.artemchep.keyguard.test.fakeSshKeyPair
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class CxfImportEcdsaSshKeyTest {
    @Test
    fun `ssh key accepts an ecdsa key on the declared curve`() {
        listOf(
            "ecdsa-sha2-nistp256" to KeyPair.Type.ECDSA_P256,
            "ecdsa-sha2-nistp384" to KeyPair.Type.ECDSA_P384,
            "ecdsa-sha2-nistp521" to KeyPair.Type.ECDSA_P521,
        ).forEach { (keyType, type) ->
            val service = FakeSshKeyImportService(
                result = SshKeyImportResult.Success(
                    fakeSshKeyPair(
                        type = type,
                        publicKeyOpenSsh = "$keyType AAAAE2VjZHNh",
                    ),
                ),
            )

            val imported = mapImportSshKey(
                credential = CxfCredential.SshKey(
                    keyType = keyType,
                    privateKey = "AAECAwQFBg",
                ),
                sshKeyImportService = service,
            )
            assertNotNull(imported, keyType)
            assertEquals("$keyType AAAAE2VjZHNh", imported.sshKey.publicKey, keyType)
        }
    }

    @Test
    fun `ssh key rejects an ecdsa key on another curve than the declared one`() {
        val service = FakeSshKeyImportService(
            result = SshKeyImportResult.Success(
                fakeSshKeyPair(
                    type = KeyPair.Type.ECDSA_P384,
                    publicKeyOpenSsh = "ecdsa-sha2-nistp384 AAAAE2VjZHNh",
                ),
            ),
        )

        assertNull(
            mapImportSshKey(
                credential = CxfCredential.SshKey(
                    keyType = "ecdsa-sha2-nistp256",
                    privateKey = "AAECAwQFBg",
                ),
                sshKeyImportService = service,
            ),
        )
        assertEquals(1, service.callCount)
    }

    @Test
    fun `ssh key rejects a security key ecdsa algorithm before decoding the private key`() {
        val service = FakeSshKeyImportService()

        assertNull(
            mapImportSshKey(
                credential = CxfCredential.SshKey(
                    keyType = "sk-ecdsa-sha2-nistp256@openssh.com",
                    privateKey = "AAECAwQFBg",
                ),
                sshKeyImportService = service,
            ),
        )
        assertEquals(0, service.callCount)
    }
}
