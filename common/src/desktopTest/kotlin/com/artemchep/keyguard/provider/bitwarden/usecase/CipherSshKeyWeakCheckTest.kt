package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.model.DFilter
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DWatchtowerAlertType
import com.artemchep.keyguard.common.model.KeyPair
import com.artemchep.keyguard.common.model.testCipherFilterContext
import com.artemchep.keyguard.common.service.crypto.KeyPairGenerator
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.common.usecase.impl.WatchtowerSshKeyStrength
import com.artemchep.keyguard.crypto.NativeKeyPairGenerator
import com.artemchep.keyguard.test.TEST_INSTANT
import com.artemchep.keyguard.test.createSecret
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest

class CipherSshKeyWeakCheckTest {
    private val keyPairGenerator = NativeKeyPairGenerator(Base64ServiceImpl())
    private val check = CipherSshKeyWeakCheckImpl(
        keyPairGenerator = keyPairGenerator,
    )

    // The generator no longer makes RSA-1024 keys, so this one comes from
    // the SSH import corpus.
    private val rsa1024 by lazy {
        val publicKey = readCorpus("public-key-goldens.tsv")
            .lineSequence()
            .map { it.split('\t') }
            .single { it.first() == "pem-pkcs1-rsa-1024" }[2]
        keyPairGenerator.populate(
            keyPairGenerator.parse(
                privateKey = readCorpus("pem/pkcs1-rsa-none.pem"),
                publicKey = publicKey,
            ),
        )
    }
    private val rsa2048 by lazy {
        keyPairGenerator.populate(
            keyPairGenerator.rsa(length = KeyPairGenerator.RsaLength.B2048),
        )
    }
    private val ed25519 by lazy {
        keyPairGenerator.populate(keyPairGenerator.ed25519())
    }

    @Test
    fun `rsa key below 2048 bits is weak`() {
        val secret = createSshSecret("rsa-1024", rsa1024)

        assertTrue(check(secret))
    }

    @Test
    fun `rsa key at 2048 bits is not weak`() {
        val secret = createSshSecret("rsa-2048", rsa2048)

        assertFalse(check(secret))
    }

    @Test
    fun `rsa key above 2048 bits is not weak`() {
        // From the corpus, because a key of this size is slow to generate.
        val privateKey = readCorpus("openssh/id_rsa_3072")
        assertEquals(3072, keyPairGenerator.getPrivateKeyLengthOrNull(privateKey))
        val secret = createSshSecret(
            id = "rsa-3072",
            privateKey = privateKey,
            publicKey = null,
            fingerprint = null,
        )

        assertFalse(check(secret))
    }

    @Test
    fun `ed25519 key is not weak`() {
        val secret = createSshSecret("ed25519", ed25519)

        assertFalse(check(secret))
    }

    @Test
    fun `ssh item with missing private key is not weak`() {
        val secret = createSshSecret(
            id = "missing-private-key",
            privateKey = null,
            publicKey = rsa1024.publicKey.ssh,
            fingerprint = rsa1024.publicKey.fingerprint,
        )

        assertFalse(check(secret))
    }

    @Test
    fun `ssh item with a missing public key or fingerprint still reports weak key material`() {
        val withoutPublicKey = createSshSecret(
            id = "missing-public-key",
            privateKey = rsa1024.privateKey.ssh,
            publicKey = null,
            fingerprint = rsa1024.publicKey.fingerprint,
        )
        val withoutFingerprint = createSshSecret(
            id = "missing-fingerprint",
            privateKey = rsa1024.privateKey.ssh,
            publicKey = rsa1024.publicKey.ssh,
            fingerprint = null,
        )

        assertTrue(check(withoutPublicKey))
        assertTrue(check(withoutFingerprint))
    }

    @Test
    fun `mismatched public key does not hide weak rsa private key`() {
        val secret = createSshSecret(
            id = "mismatched-public-key",
            privateKey = rsa1024.privateKey.ssh,
            publicKey = ed25519.publicKey.ssh,
            fingerprint = ed25519.publicKey.fingerprint,
        )

        assertTrue(check(secret))
    }

    @Test
    fun `ssh item with unparsable private key is not weak`() {
        val secret = createSshSecret(
            id = "unparsable",
            privateKey = "not a private key",
            publicKey = "not a public key",
            fingerprint = "SHA256:invalid",
        )

        assertFalse(check(secret))
    }

    @Test
    fun `watchtower processor reports weak ssh key threat with private key value`() = runTest {
        val weak = createSshSecret("weak", rsa1024)
        val strong = createSshSecret("strong", rsa2048)
        val processor = WatchtowerSshKeyStrength(check)

        val results = processor.process(listOf(weak, strong))

        val weakResult = results.single { it.cipher.id == weak.id }
        val strongResult = results.single { it.cipher.id == strong.id }
        assertTrue(weakResult.threat)
        assertEquals(rsa1024.privateKey.ssh, weakResult.value)
        assertFalse(strongResult.threat)
        assertEquals(rsa2048.privateKey.ssh, strongResult.value)
    }

    @Test
    fun `watchtower processor suppresses threat for ignored weak ssh key`() = runTest {
        val ignored = createSshSecret(
            id = "ignored",
            keyPair = rsa1024,
            ignoredAlerts = mapOf(DWatchtowerAlertType.WEAK_SSH_KEY to TEST_INSTANT),
        )
        val processor = WatchtowerSshKeyStrength(check)

        val result = processor.process(listOf(ignored)).single()

        assertFalse(result.threat)
        assertEquals(rsa1024.privateKey.ssh, result.value)
    }

    @Test
    fun `weak ssh key filter matches only weak ssh keys`() = runTest {
        val weak = createSshSecret("weak", rsa1024)
        val strong = createSshSecret("strong", rsa2048)
        val ignored = createSshSecret(
            id = "ignored",
            keyPair = rsa1024,
            ignoredAlerts = mapOf(DWatchtowerAlertType.WEAK_SSH_KEY to TEST_INSTANT),
        )
        val ciphers = listOf(weak, strong, ignored)
        val filterContext = testCipherFilterContext(cipherSshKeyWeakCheck = check)

        val predicate = DFilter.ByWeakSshKeys.prepare(
            context = filterContext,
            ciphers = ciphers,
        )

        assertTrue(predicate(weak))
        assertFalse(predicate(strong))
        assertFalse(predicate(ignored))
        assertEquals(1, DFilter.ByWeakSshKeys.count(filterContext, ciphers))
    }

    private fun readCorpus(path: String): String = checkNotNull(
        javaClass.classLoader.getResourceAsStream("ssh-import-corpus/$path"),
    ) { "Missing SSH import corpus resource: $path" }.use { it.readBytes().decodeToString() }

    private fun createSshSecret(
        id: String,
        keyPair: KeyPair,
        ignoredAlerts: Map<DWatchtowerAlertType, Instant> = emptyMap(),
    ): DSecret = createSshSecret(
        id = id,
        privateKey = keyPair.privateKey.ssh,
        publicKey = keyPair.publicKey.ssh,
        fingerprint = keyPair.publicKey.fingerprint,
        ignoredAlerts = ignoredAlerts,
    )

    private fun createSshSecret(
        id: String,
        privateKey: String?,
        publicKey: String?,
        fingerprint: String?,
        ignoredAlerts: Map<DWatchtowerAlertType, Instant> = emptyMap(),
    ): DSecret = createSecret(
        id = id,
        type = DSecret.Type.SshKey,
        sshKey = DSecret.SshKey(
            privateKey = privateKey,
            publicKey = publicKey,
            fingerprint = fingerprint,
        ),
        ignoredAlerts = ignoredAlerts,
    )
}
