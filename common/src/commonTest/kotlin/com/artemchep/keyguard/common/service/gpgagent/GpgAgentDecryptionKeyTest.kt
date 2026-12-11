package com.artemchep.keyguard.common.service.gpgagent

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.test.createSecret
import kotlin.test.Test
import kotlin.test.assertEquals

class GpgAgentDecryptionKeyTest {
    @Test
    fun `the stored fingerprint is preferred`() {
        val secret = secret(fingerprint = SUBKEY.lowercase().chunked(4).joinToString(" "))
        assertEquals(SUBKEY, secret.preferredGpgFingerprintOrNull())
    }

    @Test
    fun `without a stored fingerprint the primary is preferred over an agent subkey`() {
        // An RFC 9980 primary has no keygrip, while its RSA encryption subkey
        // does. Preferring that subkey would make signing fail.
        assertEquals(PRIMARY, secret(fingerprint = null).preferredGpgFingerprintOrNull())
    }

    private fun secret(fingerprint: String?) = GpgAgentSecret(
        cipher = createSecret(id = "pq", type = DSecret.Type.GpgKey),
        privateKeyArmored = "private",
        publicKeyArmored = "public",
        fingerprint = fingerprint,
        metadata = GpgAgentKeyMetadata(
            certificates = listOf(
                GpgAgentCertificateMetadata(
                    primaryFingerprint = PRIMARY,
                    components = listOf(
                        GpgAgentKeyComponentMetadata(
                            fingerprint = PRIMARY,
                            role = GpgAgentKeyComponentRole.PRIMARY,
                            publicKeyAlgorithmId = 30,
                            algorithm = "ML-DSA-65+Ed25519",
                            storedSecretMaterial = true,
                        ),
                        GpgAgentKeyComponentMetadata(
                            fingerprint = SUBKEY,
                            role = GpgAgentKeyComponentRole.SUBKEY,
                            publicKeyAlgorithmId = 1,
                            algorithm = "RSA",
                            keygrips = listOf("keygrip"),
                            storedSecretMaterial = true,
                            agentOperations = setOf(GpgAgentOperation.DECRYPT),
                        ),
                    ),
                ),
            ),
        ),
    )

    private companion object {
        const val PRIMARY = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
        const val SUBKEY = "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB"
    }
}
