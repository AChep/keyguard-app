package com.artemchep.keyguard.common.service.gpgagent

import kotlin.test.Test
import kotlin.test.assertEquals

class CanEditGpgCertificateTest {
    @Test
    fun `needs the secret of the primary key`() {
        assertEquals(true, canEdit(metadata(primarySecret = true, subkeySecret = false)))
        // gpg --export-secret-subkeys, and keys on a smart card.
        assertEquals(false, canEdit(metadata(primarySecret = false, subkeySecret = true)))
        assertEquals(false, canEdit(metadata(primarySecret = false, subkeySecret = false)))
        assertEquals(false, canEdit(metadata(primarySecret = true, subkeySecret = true), privateKey = " "))
    }

    @Test
    fun `metadata that does not describe the key does not block it`() {
        assertEquals(true, canEdit(null))
        assertEquals(true, canEdit(GpgAgentKeyMetadata(listOf(GpgAgentCertificateMetadata(FINGERPRINT)))))
        val otherKey = metadata(primarySecret = false, subkeySecret = true, fingerprint = "B".repeat(40))
        assertEquals(true, canEdit(otherKey))
    }

    private fun canEdit(
        metadata: GpgAgentKeyMetadata?,
        privateKey: String = "private",
    ) = canEditGpgCertificate(
        privateKeyArmored = privateKey,
        fingerprint = FINGERPRINT.lowercase(),
        metadata = metadata,
    )

    private fun metadata(
        primarySecret: Boolean,
        subkeySecret: Boolean,
        fingerprint: String = FINGERPRINT,
    ) = GpgAgentKeyMetadata(
        listOf(
            GpgAgentCertificateMetadata(
                primaryFingerprint = fingerprint,
                components = listOf(
                    component(fingerprint, GpgAgentKeyComponentRole.PRIMARY, primarySecret),
                    component("C".repeat(40), GpgAgentKeyComponentRole.SUBKEY, subkeySecret),
                ),
            ),
        ),
    )

    private fun component(
        fingerprint: String,
        role: GpgAgentKeyComponentRole,
        secret: Boolean,
    ) = GpgAgentKeyComponentMetadata(fingerprint, role, publicKeyAlgorithmId = 22, storedSecretMaterial = secret)

    private companion object {
        val FINGERPRINT = "A".repeat(40)
    }
}
