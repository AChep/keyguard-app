package com.artemchep.keyguard.common.service.gpgagent

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.test.gpgMetadata
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Suppress("TooManyFunctions")
class GpgPublicKeyModelsTest {
    @Test
    fun `entry falls back to the first component key fingerprint`() = createSecret(
        fingerprint = " ",
        keys = listOf(
            createMetadataKey(
                keygrip = KEYGRIP_1,
                fingerprint = "",
            ),
            createMetadataKey(
                keygrip = KEYGRIP_2,
                fingerprint = FINGERPRINT_1,
            ),
        ),
    ).toGpgPublicKeyEntry(name = null).let { entry ->
        assertEquals(FINGERPRINT_1, entry.primaryFingerprint)
    }

    @Test
    fun `blank armored key maps to a null column`() = createSecret(
        publicKeyArmored = "  ",
    ).toGpgPublicKeyEntry(name = null).let { entry ->
        assertNull(entry.publicKeyArmored)
    }

    @Test
    fun `unusable component keys are excluded from key info`() = createSecret(
        keys = listOf(
            createMetadataKey(
                keygrip = KEYGRIP_1,
            ),
            // No capabilities and no keygrip make a key
            // unusable for the agent.
            createMetadataKey(
                keygrip = KEYGRIP_2,
                capabilities = emptySet(),
            ),
            createMetadataKey(
                keygrip = "",
            ),
        ),
    ).toGpgPublicKeyEntry(name = null).let { entry ->
        assertEquals(listOf(KEYGRIP_1), entry.keyInfo.map { it.keygrip })
    }

    @Test
    fun `capabilities are masked without private key material`() = createSecret(
        privateKeyArmored = null,
    ).toGpgPublicKeyEntry(name = null).let { entry ->
        assertTrue(!entry.canSign && !entry.canDecrypt)
        assertTrue(entry.keyInfo.none { it.canSign || it.canDecrypt })
    }

    @Test
    fun `keygrips are normalized and component fingerprints fall back to the secret`() =
        createSecret(
            keys = listOf(
                createMetadataKey(
                    keygrip = KEYGRIP_1.lowercase(),
                    fingerprint = "",
                ),
            ),
        ).toGpgPublicKeyEntry(name = null).let { entry ->
            val key = entry.keyInfo.single()
            assertEquals(KEYGRIP_1, key.keygrip)
            assertEquals(FINGERPRINT_1, key.fingerprint)
        }

    @Test
    fun `structural operations cannot widen the authorized policy snapshot`() = createSecret(
        keys = listOf(
            createMetadataKey(
                keygrip = KEYGRIP_2,
                capabilities = setOf("decrypt"),
            ),
        ),
        certificates = listOf(
            GpgAgentCertificateMetadata(
                primaryFingerprint = FINGERPRINT_1,
                components = listOf(
                    GpgAgentKeyComponentMetadata(
                        fingerprint = FINGERPRINT_1,
                        role = GpgAgentKeyComponentRole.PRIMARY,
                        publicKeyAlgorithmId = 22,
                        algorithm = "EDDSA",
                        keygrips = listOf(KEYGRIP_1),
                        storedSecretMaterial = true,
                        agentOperations = setOf(GpgAgentOperation.SIGN),
                    ),
                    GpgAgentKeyComponentMetadata(
                        fingerprint = FINGERPRINT_2,
                        role = GpgAgentKeyComponentRole.SUBKEY,
                        publicKeyAlgorithmId = 18,
                        algorithm = "ECDH",
                        keygrips = listOf(KEYGRIP_2),
                        storedSecretMaterial = false,
                        agentOperations = setOf(GpgAgentOperation.DECRYPT),
                    ),
                ),
            ),
            GpgAgentCertificateMetadata(
                primaryFingerprint = FINGERPRINT_3,
                components = listOf(
                    GpgAgentKeyComponentMetadata(
                        fingerprint = FINGERPRINT_3,
                        role = GpgAgentKeyComponentRole.PRIMARY,
                        publicKeyAlgorithmId = 1,
                        algorithm = "RSA",
                        keygrips = listOf(KEYGRIP_3),
                        storedSecretMaterial = false,
                        agentOperations = setOf(
                            GpgAgentOperation.SIGN,
                            GpgAgentOperation.DECRYPT,
                        ),
                    ),
                ),
            ),
        ),
    ).toGpgPublicKeyEntry(name = null).let { entry ->
        // Secret-material filtering is per certificate: the first certificate stores secret material
        // so only its secret component is routable, while the second certificate is
        // public-only and keeps its primary.
        assertEquals(
            listOf(KEYGRIP_1, KEYGRIP_3),
            entry.keyInfo.map { key -> key.keygrip },
        )
        // The authorization snapshot grants nothing, so no structural row may claim
        // signing regardless of the inventory's key flags.
        assertTrue(entry.keyInfo.none { key -> key.canSign })
        assertTrue(!entry.canSign)
    }

    @Test
    fun `live policy snapshot overlays signing authorization onto structural inventory`() = createSecret(
        certificates = listOf(
            GpgAgentCertificateMetadata(
                primaryFingerprint = FINGERPRINT_1,
                components = listOf(
                    GpgAgentKeyComponentMetadata(
                        fingerprint = FINGERPRINT_1,
                        role = GpgAgentKeyComponentRole.PRIMARY,
                        publicKeyAlgorithmId = 22,
                        algorithm = "EDDSA",
                        keygrips = listOf(KEYGRIP_1),
                        storedSecretMaterial = true,
                        agentOperations = setOf(GpgAgentOperation.SIGN),
                    ),
                ),
            ),
        ),
        authorization = GpgAgentAuthorizationSnapshot(
            evaluatedAtEpochSeconds = 1,
            policyRevision = GpgAgentAuthorizationSnapshot.SUPPORTED_POLICY_REVISION,
            keys = listOf(
                createMetadataKey(
                    keygrip = KEYGRIP_1,
                    capabilities = setOf("sign"),
                ),
            ),
            revocations = mapOf(FINGERPRINT_1 to GpgRevocationStatus.NOT_REVOKED),
        ),
    ).toGpgPublicKeyEntry(name = null).let { entry ->
        assertTrue(entry.canSign)
        assertTrue(entry.keyInfo.single().canSign)
    }

    @Test
    fun `signing needs a current authorization while decryption survives revocation`() {
        val secret = createSecret()
        val revoked = createSecret(
            authorization = GpgAgentAuthorizationSnapshot(
                evaluatedAtEpochSeconds = 1,
                policyRevision = GpgAgentAuthorizationSnapshot.SUPPORTED_POLICY_REVISION,
                keys = listOf(createMetadataKey(keygrip = KEYGRIP_1)),
                revocations = mapOf(FINGERPRINT_1.normalizeGpgFingerprint() to GpgRevocationStatus.REVOKED),
            ),
        )
        assertEquals(listOf(KEYGRIP_1), secret.agentKeygrips(GpgAgentOperation.SIGN))
        assertEquals(listOf(KEYGRIP_1), secret.agentKeygrips(GpgAgentOperation.DECRYPT))
        for (unauthorized in listOf(revoked, secret.copy(authorization = null))) {
            assertEquals(emptyList(), unauthorized.agentKeygrips(GpgAgentOperation.SIGN))
            assertEquals(listOf(KEYGRIP_1), unauthorized.agentKeygrips(GpgAgentOperation.DECRYPT))
        }
        for (privateKeyArmored in listOf(null, " ")) {
            val publicOnly = createSecret(privateKeyArmored = privateKeyArmored)
            GpgAgentOperation.entries.forEach { operation ->
                assertEquals(emptyList(), publicOnly.agentKeygrips(operation))
            }
        }
    }

    @Test
    fun `catalog rows support exactly the operations their components serve`() {
        val secrets = listOf(
            createSecret(),
            createSecret().copy(authorization = null),
            createSecret(privateKeyArmored = null),
            createSecret(
                keys = listOf(
                    createMetadataKey(keygrip = KEYGRIP_1.lowercase(), capabilities = setOf("sign")),
                    createMetadataKey(
                        keygrip = KEYGRIP_2,
                        fingerprint = FINGERPRINT_2,
                        capabilities = setOf("decrypt"),
                    ),
                ),
            ),
        )
        for (secret in secrets) {
            val rows = secret.toGpgPublicKeyEntry(name = null).toGpgAgentKeyInfoRows()
            assertTrue(rows.isNotEmpty())
            GpgAgentOperation.entries.forEach { operation ->
                val keygrips = secret.agentKeygrips(operation)
                rows.forEach { row ->
                    assertEquals(row.keygrip in keygrips, row.supports(operation), "$operation ${row.keygrip}")
                }
            }
        }
    }

    @Test
    fun `OpenPGP uses the selected primary and its own secret components`() {
        val own = gpgMetadata(
            createMetadataKey("", FINGERPRINT_1),
            createMetadataKey(KEYGRIP_2, FINGERPRINT_2),
        ).certificates.single()
        val other = gpgMetadata(
            createMetadataKey(KEYGRIP_3, FINGERPRINT_3),
            storedSecretMaterial = false,
        ).certificates.single()
        val policy = GpgAgentAuthorizationSnapshot(
            evaluatedAtEpochSeconds = 1,
            policyRevision = GpgAgentAuthorizationSnapshot.SUPPORTED_POLICY_REVISION,
            keys = emptyList(),
            signingFingerprints = setOf(FINGERPRINT_1),
            decryptionFingerprints = setOf(FINGERPRINT_2),
        )
        val secret = createSecret(
            fingerprint = " ",
            certificates = listOf(own),
            authorization = policy,
        )
        val active = GpgOpenPgpKeyCapabilities(FINGERPRINT_1, canSign = true, canDecrypt = true)
        assertEquals(active, secret.openPgpCapabilities())
        val multiple = secret.copy(metadata = GpgAgentKeyMetadata(listOf(other, own)))
        assertNull(multiple.openPgpCapabilities())
        assertNull(multiple.copy(fingerprint = FINGERPRINT_2).openPgpCapabilities())
        assertEquals(active, multiple.copy(fingerprint = FINGERPRINT_1.lowercase()).openPgpCapabilities())
        assertEquals(
            GpgOpenPgpKeyCapabilities(FINGERPRINT_3, canSign = false, canDecrypt = false),
            multiple.copy(fingerprint = FINGERPRINT_3).openPgpCapabilities(),
        )

        val publicOnly = active.copy(canSign = false, canDecrypt = false)
        assertEquals(publicOnly, secret.copy(privateKeyArmored = null).openPgpCapabilities())
        assertEquals(publicOnly, secret.copy(authorization = null).openPgpCapabilities())
        assertEquals(publicOnly, secret.copy(authorization = policy.copy(policyRevision = -1)).openPgpCapabilities())
    }

    @Test
    fun `private lookup matches the indexed primary without a live policy snapshot`() {
        val own = gpgMetadata(
            createMetadataKey("", FINGERPRINT_1),
            createMetadataKey("", FINGERPRINT_2),
        ).certificates.single()
        val other = gpgMetadata(
            createMetadataKey("", FINGERPRINT_3),
            storedSecretMaterial = false,
        ).certificates.single()
        val secret = createSecret(fingerprint = null, certificates = listOf(own)).copy(authorization = null)
        assertEquals("private-key", secret.openPgpPrivateKeyArmoredOrNull(FINGERPRINT_1.lowercase()))
        assertNull(secret.openPgpPrivateKeyArmoredOrNull(FINGERPRINT_2))
        assertNull(secret.copy(privateKeyArmored = null).openPgpPrivateKeyArmoredOrNull(FINGERPRINT_1))
        assertNull(secret.copy(privateKeyArmored = " ").openPgpPrivateKeyArmoredOrNull(FINGERPRINT_1))

        val multiple = secret.copy(metadata = GpgAgentKeyMetadata(listOf(other, own)))
        assertNull(multiple.openPgpPrivateKeyArmoredOrNull(FINGERPRINT_1))
        val selected = multiple.copy(fingerprint = FINGERPRINT_1)
        assertEquals("private-key", selected.openPgpPrivateKeyArmoredOrNull(FINGERPRINT_1))
        assertNull(selected.openPgpPrivateKeyArmoredOrNull(FINGERPRINT_3))
        assertNull(multiple.copy(fingerprint = FINGERPRINT_3).openPgpPrivateKeyArmoredOrNull(FINGERPRINT_3))
    }

    private fun GpgAgentSecret.agentKeygrips(operation: GpgAgentOperation) =
        agentKeysFor(operation).map { it.keygrip.normalizeGpgKeygrip() }

    private fun createSecret(
        privateKeyArmored: String? = "private-key",
        publicKeyArmored: String? = "public-key",
        fingerprint: String? = FINGERPRINT_1,
        keys: List<GpgAgentKeyMetadataKey> = listOf(
            createMetadataKey(
                keygrip = KEYGRIP_1,
            ),
        ),
        certificates: List<GpgAgentCertificateMetadata> = emptyList(),
        authorization: GpgAgentAuthorizationSnapshot? = null,
    ) = GpgAgentSecret(
        cipher = createCipher(),
        privateKeyArmored = privateKeyArmored,
        publicKeyArmored = publicKeyArmored,
        fingerprint = fingerprint,
        metadata = certificates
            .takeIf { it.isNotEmpty() }
            ?.let(::GpgAgentKeyMetadata)
            ?: gpgMetadata(*keys.toTypedArray()),
        authorization = authorization ?: GpgAgentAuthorizationSnapshot(
            evaluatedAtEpochSeconds = 1,
            policyRevision = GpgAgentAuthorizationSnapshot.SUPPORTED_POLICY_REVISION,
            keys = keys,
            revocations = keys.associate {
                it.fingerprint.normalizeGpgFingerprint() to GpgRevocationStatus.NOT_REVOKED
            },
        ),
    )

    private fun createMetadataKey(
        keygrip: String,
        fingerprint: String = FINGERPRINT_1,
        capabilities: Set<String> = setOf("sign", "decrypt"),
    ) = GpgAgentKeyMetadataKey(
        keygrip = keygrip,
        fingerprint = fingerprint,
        algorithm = "ED25519",
        capabilities = capabilities,
    )

    private fun createCipher(): DSecret = com.artemchep.keyguard.test.createSecret(
        id = "cipher",
        name = "Cipher",
        accountId = "account",
        type = DSecret.Type.GpgKey,
    )

    private companion object {
        const val KEYGRIP_1 = "0123456789ABCDEF0123456789ABCDEF01234567"
        const val KEYGRIP_2 = "1123456789ABCDEF0123456789ABCDEF01234567"
        const val KEYGRIP_3 = "2123456789ABCDEF0123456789ABCDEF01234567"
        const val FINGERPRINT_1 = "ABCDEF0123456789ABCDEF0123456789ABCDEF01"
        const val FINGERPRINT_2 = "BBCDEF0123456789ABCDEF0123456789ABCDEF02"
        const val FINGERPRINT_3 = "CBCDEF0123456789ABCDEF0123456789ABCDEF03"
    }
}
