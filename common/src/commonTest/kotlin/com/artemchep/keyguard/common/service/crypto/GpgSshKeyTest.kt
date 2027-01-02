package com.artemchep.keyguard.common.service.crypto

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.KeyPair
import com.artemchep.keyguard.common.service.gpgagent.GpgAgentCertificateMetadata
import com.artemchep.keyguard.common.service.gpgagent.GpgAgentKeyComponentMetadata
import com.artemchep.keyguard.common.service.gpgagent.GpgAgentKeyComponentRole
import com.artemchep.keyguard.common.service.gpgagent.GpgAgentKeyMetadata
import com.artemchep.keyguard.test.gpgPublicKeyInfo
import com.artemchep.keyguard.test.gpgPublicSubKeyInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GpgSshKeyTest {
    private val gpgKey = DSecret.GpgKey(privateKeyArmored = "private")

    @Test
    fun `the newest subkey comes first and the primary key last`() {
        val key = gpgPublicKeyInfo(
            fingerprint = PRIMARY_FINGERPRINT,
            subKeys = listOf(
                gpgPublicSubKeyInfo("AA01", createdAt = 1L),
                gpgPublicSubKeyInfo("AA02", createdAt = 3L),
                gpgPublicSubKeyInfo("AA03", createdAt = 2L),
            ),
            primarySshKeyType = KeyPair.Type.RSA,
        )

        val keys = key.findAuthenticationKeysForSsh(gpgKey)
        assertEquals(listOf("AA02", "AA03", "AA01", PRIMARY_FINGERPRINT), keys.map { it.fingerprint })
        assertEquals(listOf(false, false, false, true), keys.map { it.primary })
    }

    @Test
    fun `only keys that SSH can use are listed`() {
        val key = gpgPublicKeyInfo(
            fingerprint = PRIMARY_FINGERPRINT,
            subKeys = listOf(
                gpgPublicSubKeyInfo("AA01", sshKeyType = null),
                gpgPublicSubKeyInfo("AA02"),
            ),
        )

        val keys = key.findAuthenticationKeysForSsh(gpgKey)
        assertEquals(listOf("AA02"), keys.map { it.fingerprint })
    }

    @Test
    fun `a key whose private part is not stored is left out`() {
        val key = gpgPublicKeyInfo(
            fingerprint = PRIMARY_FINGERPRINT,
            subKeys = listOf("AA01", "AA02", "AA03").map { gpgPublicSubKeyInfo(it) },
        )

        // The metadata does not list the last key, for which
        // the native export has the final word.
        val metadata = metadata("aa01" to true, "aa02" to false)
        val keys = key.findAuthenticationKeysForSsh(gpgKey.copy(metadata = metadata))
        assertEquals(listOf("AA01", "AA03"), keys.map { it.fingerprint })

        assertTrue(key.findAuthenticationKeysForSsh(gpgKey.copy(privateKeyArmored = null)).isEmpty())
    }

    private fun metadata(vararg stored: Pair<String, Boolean>) = GpgAgentKeyMetadata(
        certificates = listOf(
            GpgAgentCertificateMetadata(
                primaryFingerprint = PRIMARY_FINGERPRINT,
                components = stored.map { (fingerprint, storedSecretMaterial) ->
                    GpgAgentKeyComponentMetadata(
                        fingerprint = fingerprint,
                        role = GpgAgentKeyComponentRole.SUBKEY,
                        publicKeyAlgorithmId = 22,
                        storedSecretMaterial = storedSecretMaterial,
                    )
                },
            ),
        ),
    )

    private companion object {
        const val PRIMARY_FINGERPRINT = "AA00"
    }
}
