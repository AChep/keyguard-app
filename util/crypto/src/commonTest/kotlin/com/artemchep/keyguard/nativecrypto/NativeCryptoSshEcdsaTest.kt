package com.artemchep.keyguard.nativecrypto

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIsNot
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** ECDSA SSH keys through the real native library, on every curve. */
class NativeCryptoSshEcdsaTest {
    @Test
    fun generationRejectsAnRsaKeySize() {
        cases.forEach { case ->
            val error = assertFailsWith<IllegalArgumentException> {
                NativeCrypto.ssh.generate(case.type, rsaBits = 2048)
            }
            // The failure of the native library is an IllegalArgumentException too.
            assertIsNot<NativeCryptoException>(error)
        }
    }

    @Test
    fun aGeneratedKeyIsDescribedAndParsedBack() {
        cases.forEach { case ->
            withGeneratedKey(case) { material, description ->
                assertEquals(case.type, material.type)
                assertNull(NativeCrypto.ssh.privateKeyRsaBits(material.privateKey))
                assertTrue(description.privateKeyPem.startsWith("-----BEGIN OPENSSH PRIVATE KEY-----\n"))
                assertTrue(description.publicKeyOpenSsh.startsWith("${case.algorithm} "))
                assertTrue(description.publicFingerprint.startsWith("SHA256:"))

                val parsed = NativeCrypto.ssh.parse(
                    privateKeyPem = description.privateKeyPem,
                    publicKeyOpenSsh = description.publicKeyOpenSsh,
                )
                try {
                    assertEquals(case.type, parsed.type)
                    assertContentEquals(material.publicKey, parsed.publicKey)
                } finally {
                    parsed.privateKey.fill(0)
                }
            }
        }
    }

    @Test
    fun aSignatureIsAMinimalMpintPairWhateverTheRsaFlags() {
        val message = "native-crypto-ecdsa-smoke".encodeToByteArray()
        cases.forEach { case ->
            withGeneratedKey(case) { _, description ->
                // The curve fixes the hash, so the RSA flags change nothing.
                listOf(0, NativeCryptoSsh.AGENT_FLAG_RSA_SHA2_512).forEach { flags ->
                    val signed = NativeCrypto.ssh.sign(
                        privateKeyPem = description.privateKeyPem,
                        publicKeyOpenSsh = description.publicKeyOpenSsh,
                        data = message,
                        flags = flags,
                    )
                    try {
                        assertEquals(case.algorithm, signed.algorithm)
                        assertTrue(signed.signature.size in 10..case.maxSignatureBytes)
                        assertMpintPair(signed.signature)
                    } finally {
                        signed.signature.fill(0)
                    }
                }
            }
        }
    }

    @Test
    fun aGeneratedKeyIsDecodedToSpkiAndExportedToPkcs8() {
        cases.forEach { case ->
            withGeneratedKey(case) { _, description ->
                val decoded = NativeCrypto.ssh.decodePublicKey(description.publicKeyOpenSsh)
                assertEquals(case.type, decoded.type)
                assertEquals(case.algorithm, decoded.algorithmName)
                assertEquals(case.spkiBytes, decoded.spkiDer.size)

                val exported = NativeCrypto.ssh.exportCxf(
                    privateKeyPem = description.privateKeyPem,
                    publicKeyOpenSsh = description.publicKeyOpenSsh,
                )
                try {
                    assertEquals(case.type, exported.type)
                    assertEquals(0x30.toByte(), exported.privateKeyPkcs8.first())
                } finally {
                    exported.privateKeyPkcs8.fill(0)
                }
            }
        }
    }

    private inline fun withGeneratedKey(
        case: EcdsaCase,
        block: (NativeSshKeyMaterial, NativeSshKeyDescription) -> Unit,
    ) {
        val material = NativeCrypto.ssh.generate(case.type)
        try {
            val description = NativeCrypto.ssh.describe(
                type = material.type,
                privateKey = material.privateKey,
                publicKey = material.publicKey,
            )
            block(material, description)
        } finally {
            material.privateKey.fill(0)
        }
    }

    /** Fails unless [signature] is exactly two positive, minimal SSH mpints. */
    private fun assertMpintPair(signature: ByteArray) {
        var offset = 0
        repeat(2) {
            assertTrue(signature.size - offset >= Int.SIZE_BYTES)
            var length = 0
            repeat(Int.SIZE_BYTES) { index ->
                length = (length shl 8) or (signature[offset + index].toInt() and 0xff)
            }
            offset += Int.SIZE_BYTES
            assertTrue(length in 1..signature.size - offset)
            val first = signature[offset].toInt() and 0xff
            assertTrue(first < 0x80, "negative mpint")
            if (first == 0) {
                assertTrue(length > 1 && signature[offset + 1].toInt() and 0x80 != 0, "padded mpint")
            }
            offset += length
        }
        assertEquals(signature.size, offset)
    }

    private class EcdsaCase(
        val type: NativeSshKeyType,
        val algorithm: String,
        val maxSignatureBytes: Int,
        val spkiBytes: Int,
    )

    private val cases = listOf(
        EcdsaCase(NativeSshKeyType.ECDSA_P256, "ecdsa-sha2-nistp256", 74, 91),
        EcdsaCase(NativeSshKeyType.ECDSA_P384, "ecdsa-sha2-nistp384", 106, 120),
        EcdsaCase(NativeSshKeyType.ECDSA_P521, "ecdsa-sha2-nistp521", 140, 158),
    )
}
