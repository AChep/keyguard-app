package com.artemchep.keyguard.common.service.crypto

import com.artemchep.keyguard.common.model.canEditCertificate
import com.artemchep.keyguard.common.service.gpgagent.GpgAgentKeyMetadata
import com.artemchep.keyguard.crypto.NativeGpgCertificateMaterialReconciler
import com.artemchep.keyguard.crypto.NativeGpgKeyImportService
import com.artemchep.keyguard.crypto.NativeGpgKeyMetadataResolver
import com.artemchep.keyguard.crypto.NativeGpgPublicKeyParser
import com.artemchep.keyguard.crypto.parseGpgSecretKeyRingCollection
import com.artemchep.keyguard.provider.bitwarden.usecase.refreshRevocationCertificates
import com.artemchep.keyguard.test.generatedGpgKey
import org.bouncycastle.openpgp.PGPSignature
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class GpgKeyEditorImportReconcilerJvmTest {
    private val subject = GpgKeyEditorImportReconciler(
        materialReconciler = NativeGpgCertificateMaterialReconciler,
        metadataResolver = NativeGpgKeyMetadataResolver,
        publicKeyParser = NativeGpgPublicKeyParser,
    )

    @Test
    fun `same certificate import preserves secret material and adds revocation`() {
        val material = refreshRevocationCertificates()
        val existing = key(
            privateKey = material.privateKey,
            publicKey = material.original,
            fingerprint = material.fingerprint,
            metadata = GpgAgentKeyMetadata(),
        )
        val incoming = key(
            privateKey = "",
            publicKey = material.compromised,
            fingerprint = material.fingerprint,
            metadata = null,
        )

        val merged = assertIs<GpgKeyEditorImportResult.Success>(
            subject(existing = existing, incoming = incoming),
        ).key

        assertEquals(material.fingerprint, merged.fingerprint)
        assertTrue(merged.privateKeyArmored.isNotBlank())
        val parsedPublic = assertIs<GpgPublicKeyParseResult.Success>(
            NativeGpgPublicKeyParser.parse(merged.publicKeyArmored),
        ).keys.single()
        assertTrue(parsedPublic.revoked)
        val privateRing = parseGpgSecretKeyRingCollection(merged.privateKeyArmored)
            .keyRings
            .asSequence()
            .single()
        assertTrue(
            privateRing.publicKey
                .getSignaturesOfType(PGPSignature.KEY_REVOCATION)
                .hasNext(),
            "Reconciliation dropped the imported revocation from private material.",
        )
        val metadata = assertNotNull(merged.metadata)
        assertNotEquals(GpgAgentKeyMetadata(), metadata)
        assertTrue(metadata.certificates.single().components.size >= 2)
        assertTrue(
            metadata.certificates.single().components.all { it.storedSecretMaterial },
        )
        assertEquals(parsedPublic.userIds.firstOrNull().orEmpty(), merged.userId)
        assertEquals(parsedPublic.algorithm, merged.typeLabel)
        assertTrue(merged.canEditCertificate)

        val repeated = assertIs<GpgKeyEditorImportResult.Success>(
            subject(existing = merged, incoming = incoming),
        ).key
        assertEquals(merged.privateKeyArmored, repeated.privateKeyArmored)
        assertEquals(merged.publicKeyArmored, repeated.publicKeyArmored)
        assertEquals(merged.fingerprint, repeated.fingerprint)
        assertEquals(merged.userId, repeated.userId)
        assertEquals(merged.typeLabel, repeated.typeLabel)
    }

    @Test
    fun `imports secret subkeys exported without the primary secret`() {
        val incoming = assertIs<GpgKeyImportResult.Success>(
            NativeGpgKeyImportService.import(
                GpgKeyImportRequest(content = CV25519_SECRET_SUBKEYS.encodeToByteArray()),
            ),
        ).gpgKey
        val emptyDraft = key(privateKey = "", publicKey = "", fingerprint = "", metadata = null)

        val imported = assertIs<GpgKeyEditorImportResult.Success>(
            subject(existing = emptyDraft, incoming = incoming),
        ).key

        assertEquals("D0BBCFBB250D3BB0658E5384F83D947D29EFECF7", imported.fingerprint)
        assertEquals("Keyguard Test CV25519 <cv25519@test.invalid>", imported.userId)
        val secretKeys = parseGpgSecretKeyRingCollection(imported.privateKeyArmored)
            .keyRings
            .asSequence()
            .single()
            .secretKeys
            .asSequence()
            .toList()
        assertEquals(listOf(true, false), secretKeys.map { it.isPrivateKeyEmpty })
        assertEquals(
            listOf(false, true),
            assertNotNull(imported.metadata).certificates.single().components.map { it.storedSecretMaterial },
        )
        assertFalse(imported.canEditCertificate)
    }

    @Test
    fun `matching stored fingerprint cannot join different actual certificates`() {
        val existingMaterial = refreshRevocationCertificates()
        val incomingMaterial = refreshRevocationCertificates()
        assertNotEquals(existingMaterial.fingerprint, incomingMaterial.fingerprint)
        val forgedExisting = key(
            privateKey = existingMaterial.privateKey,
            publicKey = existingMaterial.original,
            fingerprint = incomingMaterial.fingerprint,
            metadata = GpgAgentKeyMetadata(),
        )
        val incoming = key(
            privateKey = "",
            publicKey = incomingMaterial.original,
            fingerprint = incomingMaterial.fingerprint,
            metadata = null,
        )

        val error = assertIs<GpgKeyEditorImportResult.Error>(
            subject(existing = forgedExisting, incoming = incoming),
        )

        assertEquals(GpgKeyEditorImportError.FingerprintMismatch, error.reason)
    }

    private fun key(
        privateKey: String,
        publicKey: String,
        fingerprint: String,
        metadata: GpgAgentKeyMetadata?,
    ) = generatedGpgKey(
        privateKey = privateKey,
        publicKey = publicKey,
        fingerprint = fingerprint,
        metadata = metadata,
        userId = "stale user ID",
        typeLabel = "stale algorithm",
    )

    private companion object {
        // GpgTestKeyFixtures.CV25519 after `gpg --armor --export-secret-subkeys`: gpg 2.5.24 left
        // a GNU dummy packet in place of the primary secret.
        val CV25519_SECRET_SUBKEYS = """
            -----BEGIN PGP PRIVATE KEY BLOCK-----

            lDsEaj9rzxYJKwYBBAHaRw8BAQdAbF/WEPrIP6KKXMDvdC38qJefWOzgPjl1oRjO
            Zq0b1Q7/AGUAR05VAbQsS2V5Z3VhcmQgVGVzdCBDVjI1NTE5IDxjdjI1NTE5QHRl
            c3QuaW52YWxpZD6IrwQTFgoAVxYhBNC7z7slDTuwZY5ThPg9lH0p7+z3BQJqP2vP
            GxSAAAAAAAQADm1hbnUyLDIuNSsxLjEyLDAsMwIbAwULCQgHAgIiAgYVCgkICwIE
            FgIDAQIeBwIXgAAKCRD4PZR9Ke/s97M5AP4kys7sEP2t9zVyIhmhJbk0LD037y2R
            Tx87Eqx0VD7QMQD+Jnt7dbYJFQa23xRMfDMEtk6WCfk7Hg7/j3/r8Kf3aAScXQRq
            P2vsEgorBgEEAZdVAQUBAQdAXNMVlbc8dO/yqy3JjwJ3EwftNkmeSki62eFFzvG6
            fXYDAQgHAAD/d+DfiQ/c9BpJtWUlbS3U8fICKw64sHp9r5EiS1My/lAQqoiUBBgW
            CgA8FiEE0LvPuyUNO7BljlOE+D2UfSnv7PcFAmo/a+wbFIAAAAAABAAObWFudTIs
            Mi41KzEuMTIsMCwzAhsMAAoJEPg9lH0p7+z3LpQA/09tlKbt7+j26p+QwbCsbu8o
            ruCxbNY45226eyy6QxS9AQC6cwXPn1NewS7XjGGKea14CgjpvqstWe9PiyfJY7c+
            CA==
            =4rNq
            -----END PGP PRIVATE KEY BLOCK-----
        """.trimIndent()
    }
}
