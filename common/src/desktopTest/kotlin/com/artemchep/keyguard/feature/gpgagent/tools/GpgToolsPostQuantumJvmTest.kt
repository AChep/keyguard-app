package com.artemchep.keyguard.feature.gpgagent.tools

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.GeneratedGpgKey
import com.artemchep.keyguard.common.model.GetPasswordResult
import com.artemchep.keyguard.common.model.GpgKeyConfig
import com.artemchep.keyguard.common.model.GpgKeyVersion
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpDecryptTextRequest
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpEncryptTextRequest
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpPublicKey
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpSignTextRequest
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpVerificationStatus
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpVerifyDetachedTextRequest
import com.artemchep.keyguard.common.service.gpgagent.authorizedSigningFingerprints
import com.artemchep.keyguard.common.service.gpgagent.isEligibleForGpgAgent
import com.artemchep.keyguard.common.service.gpgagent.isEligibleForGpgTools
import com.artemchep.keyguard.common.service.gpgagent.resolveAuthorizationOrClear
import com.artemchep.keyguard.common.service.gpgagent.toGpgAgentSecretOrNull
import com.artemchep.keyguard.common.service.gpgagent.toGpgOpenPgpSecretOrNull
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.impl.GetGpgDecryptionKeysImpl
import com.artemchep.keyguard.crypto.NativeGpgKeyGenerator
import com.artemchep.keyguard.crypto.NativeGpgKeyMetadataResolver
import com.artemchep.keyguard.crypto.NativeGpgOpenPgpService
import com.artemchep.keyguard.test.createSecret
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * RFC 9980 keys have no keygrip, so the gpg-agent cannot route them, but
 * Keyguard's own OpenPGP features must still use them.
 */
class GpgToolsPostQuantumJvmTest {
    private val service = NativeGpgOpenPgpService()

    @Test
    fun `post-quantum key reaches the tools but not the agent`() {
        val cipher = postQuantum.toCipher()
        assertNull(cipher.toGpgAgentSecretOrNull())
        assertFalse(cipher.isEligibleForGpgAgent())
        assertNotNull(cipher.toGpgOpenPgpSecretOrNull())
        assertTrue(cipher.isEligibleForGpgTools())
    }

    @Test
    fun `the tools list post-quantum and classical vault keys`() = runTest {
        val keys = listOf(postQuantum.toCipher(), classical.toCipher())
            .toGpgToolsKeys(NativeGpgKeyMetadataResolver)
        assertEquals(
            setOf(postQuantum.fingerprint, classical.fingerprint),
            keys.map { it.fingerprint }.toSet(),
        )
        assertTrue(keys.all { it.canSign && it.canDecrypt })
    }

    @Test
    fun `tools sign and decrypt with a post-quantum key`() = runTest {
        val key = postQuantum.toResolvedKey()
        assertSignsAndDecrypts(key)
    }

    @Test
    fun `tools sign with a key that has no stored fingerprint`() = runTest {
        val key = postQuantum.toResolvedKey(storedFingerprint = null)
        assertEquals(postQuantum.fingerprint, key.fingerprint)
        assertSignsAndDecrypts(key)
    }

    @Test
    fun `tools still sign with a classical key`() = runTest {
        assertTrue(classical.toResolvedKey().canSign)
    }

    @Test
    fun `a public-only key cannot sign`() = runTest {
        val publicOnly = postQuantum.toCipher(privateKeyArmored = null)
        val secret = assertNotNull(publicOnly.toGpgOpenPgpSecretOrNull())
            .resolveAuthorizationOrClear(
                resolver = NativeGpgKeyMetadataResolver,
                candidateRevocationKeys = emptyList(),
            )
        assertTrue(secret.authorizedSigningFingerprints.isEmpty())
        assertFalse(secret.toResolvedGpgKey().canSign)
    }

    @Test
    fun `generated post-quantum key is valid for the generator history`() {
        assertTrue(GetPasswordResult.AsyncGpgKey(postQuantum).isValid())
    }

    @Test
    fun `vault post-quantum key is a decryption key for imports`() = runTest {
        val getCiphers = object : GetCiphers {
            override fun invoke() = flowOf(listOf(postQuantum.toCipher()))
        }
        val keys = GetGpgDecryptionKeysImpl(getCiphers)()()
        assertEquals(listOf(postQuantum.privateKeyArmored), keys.map { it.armored })
    }

    /** Signs and decrypts the way the GPG Tools screen does. */
    private fun assertSignsAndDecrypts(key: ResolvedGpgKey) {
        assertTrue(key.canSign)
        assertTrue(key.canDecrypt)
        val publicKey = GpgOpenPgpPublicKey(assertNotNull(key.publicKeyArmored))

        val text = "RFC 9980 tools round trip"
        val signature = service.signTextDetached(GpgOpenPgpSignTextRequest(
            text = text,
            privateKey = key.toPrivateKey(),
            candidateRevocationKeys = emptyList(),
        ))
        val verification = service.verifyDetachedText(GpgOpenPgpVerifyDetachedTextRequest(
            text = text,
            signature = signature,
            publicKeys = listOf(publicKey),
        ))
        assertEquals(GpgOpenPgpVerificationStatus.VALID, verification.status)

        val encrypted = service.encryptText(GpgOpenPgpEncryptTextRequest(
            text = text,
            publicKeys = listOf(publicKey),
            candidateRevocationKeys = emptyList(),
        ))
        val decrypted = service.decryptText(GpgOpenPgpDecryptTextRequest(
            encryptedText = encrypted,
            privateKeys = listOf(key).resolveDecryptKeys(),
        ))
        assertEquals(text, decrypted.text)
    }

    private fun GeneratedGpgKey.toCipher(
        privateKeyArmored: String? = this.privateKeyArmored,
        storedFingerprint: String? = fingerprint,
    ): DSecret = createSecret(
        id = fingerprint,
        type = DSecret.Type.GpgKey,
        gpgKey = DSecret.GpgKey(
            privateKeyArmored = privateKeyArmored,
            publicKeyArmored = publicKeyArmored,
            fingerprint = storedFingerprint,
            metadata = assertNotNull(metadata),
        ),
    )

    /** The key as the GPG Tools screen lists it. */
    private suspend fun GeneratedGpgKey.toResolvedKey(
        storedFingerprint: String? = fingerprint,
    ): ResolvedGpgKey = listOf(toCipher(storedFingerprint = storedFingerprint))
        .toGpgToolsKeys(NativeGpgKeyMetadataResolver)
        .single()

    companion object {
        private val postQuantum by lazy {
            NativeGpgKeyGenerator.generate(
                GpgKeyConfig.MlDsa65MlKem768(userId = "PQ tools <pq@test.invalid>"),
            )
        }
        private val classical by lazy {
            NativeGpgKeyGenerator.generate(
                GpgKeyConfig.Modern(
                    userId = "Classical tools <classical@test.invalid>",
                    version = GpgKeyVersion.V6,
                ),
            )
        }
    }
}
