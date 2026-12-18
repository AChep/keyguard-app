package com.artemchep.keyguard.crypto

import com.artemchep.keyguard.common.model.KeyPair
import com.artemchep.keyguard.common.model.KeyPairRaw
import com.artemchep.keyguard.common.service.crypto.KeyPairGenerator
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NativeKeyPairGeneratorTest {
    private val base64: Base64Service = Base64ServiceImpl()
    private val generator = NativeKeyPairGenerator(base64)

    @Test
    fun fixedEd25519MaterialKeepsOpenSshBytesAndFingerprint() {
        val raw = KeyPairRaw(
            type = KeyPair.Type.ED25519,
            privateKey = KeyPairRaw.KeyParameter(base64.decode(ED_PRIV_BLOB_B64)),
            publicKey = KeyPairRaw.KeyParameter(base64.decode(ED_PUB_TOKEN)),
        )

        val populated = generator.populate(raw)

        assertEquals("ssh-ed25519 $ED_PUB_TOKEN", populated.publicKey.ssh)
        assertEquals(ED_FINGERPRINT, populated.publicKey.fingerprint)
        assertEquals(
            "-----BEGIN OPENSSH PRIVATE KEY-----\n" +
                ED_PRIV_BLOB_B64.chunked(70).joinToString("\n") +
                "\n-----END OPENSSH PRIVATE KEY-----\n",
            populated.privateKey.ssh,
        )
    }

    @Test
    fun ed25519GenerationRoundTripsThroughPersistedRepresentation() {
        val generated = generator.populate(generator.ed25519())

        assertEquals(KeyPair.Type.ED25519, generated.type)
        assertTrue(generated.publicKey.ssh.startsWith("ssh-ed25519 "))
        assertTrue(generated.publicKey.fingerprint.startsWith("SHA256:"))
        assertFalse(generated.publicKey.fingerprint.endsWith("="))
        assertTrue(generated.privateKey.ssh.startsWith("-----BEGIN OPENSSH PRIVATE KEY-----\n"))
        assertNull(generator.getPrivateKeyLengthOrNull(generated))

        val parsed = generator.parse(generated.privateKey.ssh, generated.publicKey.ssh)
        assertEquals(KeyPair.Type.ED25519, parsed.type)
        assertContentEquals(generated.privateKey.encoded, parsed.privateKey.encoded)
        assertContentEquals(generated.publicKey.encoded, parsed.publicKey.encoded)
    }

    @Test
    fun mldsa44Ed25519GenerationRoundTripsThroughPersistedRepresentation() {
        val generated = generator.populate(generator.mldsa44Ed25519())

        assertEquals(KeyPair.Type.MLDSA44_ED25519, generated.type)
        assertTrue(generated.publicKey.ssh.startsWith("ssh-mldsa44-ed25519 "))
        assertTrue(generated.publicKey.fingerprint.startsWith("SHA256:"))
        assertTrue(generated.privateKey.ssh.startsWith("-----BEGIN OPENSSH PRIVATE KEY-----\n"))
        assertNull(generator.getPrivateKeyLengthOrNull(generated))
        assertNull(generator.getPrivateKeyLengthOrNull(generated.privateKey.ssh))

        val parsed = generator.parse(generated.privateKey.ssh, generated.publicKey.ssh)
        assertEquals(KeyPair.Type.MLDSA44_ED25519, parsed.type)
        assertContentEquals(generated.privateKey.encoded, parsed.privateKey.encoded)
        assertContentEquals(generated.publicKey.encoded, parsed.publicKey.encoded)
    }

    @Test
    fun ecdsaGenerationRoundTripsThroughPersistedRepresentationOnEveryCurve() {
        listOf(
            KeyPairGenerator.EcdsaCurve.P256 to "ecdsa-sha2-nistp256 ",
            KeyPairGenerator.EcdsaCurve.P384 to "ecdsa-sha2-nistp384 ",
            KeyPairGenerator.EcdsaCurve.P521 to "ecdsa-sha2-nistp521 ",
        ).forEach { (curve, prefix) ->
            val generated = generator.populate(generator.ecdsa(curve))

            assertEquals(curve.type, generated.type)
            assertTrue(generated.publicKey.ssh.startsWith(prefix))
            assertTrue(generated.publicKey.fingerprint.startsWith("SHA256:"))
            assertFalse(generated.publicKey.fingerprint.endsWith("="))
            assertTrue(generated.privateKey.ssh.startsWith("-----BEGIN OPENSSH PRIVATE KEY-----\n"))
            assertNull(generator.getPrivateKeyLengthOrNull(generated))
            assertNull(generator.getPrivateKeyLengthOrNull(generated.privateKey.ssh))

            val parsed = generator.parse(generated.privateKey.ssh, generated.publicKey.ssh)
            assertEquals(curve.type, parsed.type)
            assertContentEquals(generated.privateKey.encoded, parsed.privateKey.encoded)
            assertContentEquals(generated.publicKey.encoded, parsed.publicKey.encoded)
        }
    }

    @Test
    fun storedSec1EcdsaKeyKeepsItsLabelAndFingerprint() {
        val parsed = generator.parse(EC_P256_SEC1_PEM, "$EC_P256_PUBLIC_KEY keyguard-ecdsa-p256")
        assertEquals(KeyPair.Type.ECDSA_P256, parsed.type)

        val populated = generator.populate(parsed)
        assertEquals(EC_P256_PUBLIC_KEY, populated.publicKey.ssh)
        assertEquals(EC_P256_FINGERPRINT, populated.publicKey.fingerprint)
        assertTrue(populated.privateKey.ssh.startsWith("-----BEGIN EC PRIVATE KEY-----\n"))
        assertNull(generator.getPrivateKeyLengthOrNull(parsed))
        assertNull(generator.getPrivateKeyLengthOrNull(EC_P256_SEC1_PEM))
    }

    @Test
    fun rsaGenerationRoundTripsThroughPersistedRepresentation() {
        val generated = generator.populate(
            generator.rsa(KeyPairGenerator.RsaLength.B2048),
        )

        assertEquals(KeyPair.Type.RSA, generated.type)
        assertEquals(2048, generator.getPrivateKeyLengthOrNull(generated))
        assertEquals(2048, generator.getPrivateKeyLengthOrNull(generated.privateKey.ssh))
        assertTrue(generated.publicKey.ssh.startsWith("ssh-rsa "))
        assertTrue(generated.privateKey.ssh.startsWith("-----BEGIN RSA PRIVATE KEY-----\n"))

        val parsed = generator.parse(generated.privateKey.ssh, generated.publicKey.ssh)
        assertEquals(KeyPair.Type.RSA, parsed.type)
        assertContentEquals(generated.privateKey.encoded, parsed.privateKey.encoded)
        assertContentEquals(generated.publicKey.encoded, parsed.publicKey.encoded)
    }

    @Test
    fun malformedPrivateKeyReportsNoRsaLength() {
        assertNull(generator.getPrivateKeyLengthOrNull("not a private key"))
    }

    private companion object {
        const val ED_PUB_TOKEN = "AAAAC3NzaC1lZDI1NTE5AAAAILjiuaZ9B/nxuYP/fFCp59nJP3S0Rxxjk1VYA18FLXU/"
        const val ED_PRIV_BLOB_B64 =
            "b3BlbnNzaC1rZXktdjEAAAAABG5vbmUAAAAEbm9uZQAAAAAAAAABAAAAMwAAAAtzc2gtZWQyNTUxOQ" +
                "AAACC44rmmfQf58bmD/3xQqefZyT90tEccY5NVWANfBS11PwAAAIgDtbT+A7W0/gAAAAtzc2gtZWQ" +
                "yNTUxOQAAACC44rmmfQf58bmD/3xQqefZyT90tEccY5NVWANfBS11PwAAAEBmyVSflzmdIePYrjty" +
                "XgOu37oThPVL/WQ8cy6sP5Tk/LjiuaZ9B/nxuYP/fFCp59nJP3S0Rxxjk1VYA18FLXU/AAAAAAECAwQF"
        // From `ssh-keygen -l -E sha256`.
        const val ED_FINGERPRINT = "SHA256:VMsjBVFrX4BnedkIhA3m9moiqwP6x2OcTGScAhS1TDw"

        // util/crypto/rust/crates/keyguard-crypto-core/tests/fixtures/ssh-ecdsa/:
        // sec1-p256-none.pem, id_ecdsa_p256.pub and its `ssh-keygen -l -E sha256`.
        const val EC_P256_SEC1_PEM =
            "-----BEGIN EC PRIVATE KEY-----\n" +
                "MHcCAQEEIE8ZazlVn+nibUoP7k5zhkbUYtso190IDVpeWH8aGUQroAoGCCqGSM49\n" +
                "AwEHoUQDQgAEDL6Vl8REYGgiJ8B9O+EVgiipXpnKaOHNme5kj9q+KqFf0rb2sL7K\n" +
                "sKhwbV6TpQyA/8l+P8HdvRBfYYjr9zeW9Q==\n" +
                "-----END EC PRIVATE KEY-----\n"
        const val EC_P256_PUBLIC_KEY =
            "ecdsa-sha2-nistp256 " +
                "AAAAE2VjZHNhLXNoYTItbmlzdHAyNTYAAAAIbmlzdHAyNTYAAABBBAy+lZfERGBoIifAfTvhFYIoqV6Z" +
                "ymjhzZnuZI/aviqhX9K29rC+yrCocG1ek6UMgP/Jfj/B3b0QX2GI6/c3lvU="
        const val EC_P256_FINGERPRINT = "SHA256:RWyb9/2Gn8keUA/CVnL4vQiCRsZ8+QiVL4e/oW9OpsU"
    }
}
