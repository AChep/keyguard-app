package com.artemchep.keyguard.crypto

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.KeyPair
import com.artemchep.keyguard.common.service.crypto.findAuthenticationKeysForSsh
import com.artemchep.keyguard.common.service.crypto.parsePrimaryKeyInfo
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** From a stored GPG key to an SSH key pair, on keys made with GnuPG. */
class NativeGpgSshKeyJvmTest {
    private val keyPairGenerator = NativeKeyPairGenerator(Base64ServiceImpl())

    private val privateKeyArmored = fixture("ssh-auth-subkeys-secret.asc").readText()

    /** The `gpg --export-ssh-key` output by fingerprint. */
    private val gpgExports = fixture("ssh-auth-public-keys.txt").readLines()
        .associate { line -> line.substringBefore(' ') to line.substringAfter(' ') }

    @Test
    fun everyListedKeyIsTheKeyThatGnuPgExports() {
        val keys = assertNotNull(NativeGpgPublicKeyParser.parsePrimaryKeyInfo(privateKeyArmored))
            .findAuthenticationKeysForSsh(DSecret.GpgKey(privateKeyArmored = privateKeyArmored))
        assertEquals(
            setOf(
                KeyPair.Type.RSA,
                KeyPair.Type.ED25519,
                KeyPair.Type.ECDSA_P256,
                KeyPair.Type.ECDSA_P384,
                KeyPair.Type.ECDSA_P521,
            ),
            keys.map { it.type }.toSet(),
        )
        assertEquals(5, keys.size)

        keys.forEach { key ->
            val keyPair = keyPairGenerator.populate(
                keyPairGenerator.fromGpgKey(privateKeyArmored, key.fingerprint),
            )
            assertEquals(key.type, keyPair.type)
            assertEquals(gpgExports.getValue(key.fingerprint), keyPair.publicKey.ssh.trim())

            // The editor stores the text, so it has to read back as the same pair.
            val stored = keyPairGenerator.parse(keyPair.privateKey.ssh, keyPair.publicKey.ssh)
            assertEquals(keyPair, keyPairGenerator.populate(stored))
        }
    }

    private fun fixture(name: String): Path {
        val path = Path.of("util/crypto/rust/crates/keyguard-crypto-core/tests/fixtures/openpgp", name)
        return generateSequence(Path.of("").toAbsolutePath()) { it.parent }
            .map { it.resolve(path) }
            .first { it.exists() }
    }
}
