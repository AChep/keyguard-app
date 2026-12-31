package com.artemchep.keyguard.nativecrypto

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class NativeCryptoPasskeysTest {
    @Test
    fun `private key inputs are capped at eight KiB before inspection and signing`() {
        for ((size, reason) in listOf(
            8_192 to NativePasskeyKeyError.MALFORMED,
            8_193 to NativePasskeyKeyError.RESOURCE_LIMIT,
        )) {
            val bytes = ByteArray(size)
            val inspected = NativeCrypto.passkeys.inspect(bytes)
            assertEquals(NativePasskeyKeyInspectionResult.Error(reason), inspected)
            val signed = NativeCrypto.passkeys.sign(NativePasskeyAlgorithm.ML_DSA_65, bytes, byteArrayOf(1))
            assertEquals(NativePasskeySignResult.Error(reason), signed)
        }
    }

    @Test
    fun `generated ECDSA keys inspect and sign through the native boundary`() {
        checkKey(NativePasskeyAlgorithm.ES256, NativePasskeyKeyProfile.EC_P256, 32)
        checkKey(NativePasskeyAlgorithm.ES384, NativePasskeyKeyProfile.EC_P384, 48)
        checkKey(NativePasskeyAlgorithm.ES512, NativePasskeyKeyProfile.EC_P521, 66)
    }

    @Test
    fun `ML-DSA uses seed-only PKCS8 and fixed-width raw keys and signatures`() {
        for ((algorithm, publicSize, signatureSize) in listOf(
            Triple(NativePasskeyAlgorithm.ML_DSA_44, 1312, 2420),
            Triple(NativePasskeyAlgorithm.ML_DSA_65, 1952, 3309),
            Triple(NativePasskeyAlgorithm.ML_DSA_87, 2592, 4627),
        )) {
            val key = NativeCrypto.passkeys.generate(algorithm)
            try {
                assertEquals(54, key.privateKeyPkcs8.size)
                assertTrue(key.publicKeySpki.isNotEmpty())
                assertEquals(publicSize, key.publicKeyRaw.size)
                assertTrue(key.publicKeyX.isEmpty() && key.publicKeyY.isEmpty())
                val inspected = assertIs<NativePasskeyKeyInspectionResult.Success>(
                    NativeCrypto.passkeys.inspect(key.privateKeyPkcs8),
                ).keyMaterial
                try {
                    assertEquals(algorithm.profile, inspected.profile)
                    assertContentEquals(key.privateKeyPkcs8, inspected.privateKeyPkcs8)
                    assertContentEquals(key.publicKeyRaw, inspected.publicKeyRaw)
                    assertContentEquals(key.publicKeySpki, inspected.publicKeySpki)
                } finally {
                    inspected.clear()
                }
                val signature = assertIs<NativePasskeySignResult.Success>(
                    NativeCrypto.passkeys.sign(algorithm, key.privateKeyPkcs8, byteArrayOf(1)),
                ).signature
                assertEquals(signatureSize, signature.size)
            } finally {
                key.clear()
            }
            assertTrue(key.publicKeyRaw.all { it == 0.toByte() })
        }
    }

    @Test
    fun `EdDSA signs with the RFC 8032 key`() {
        // RFC 8032 section 7.1, TEST 2.
        val pkcs8 = "302e020100300506032b6570042204204ccd089b28ff96da9db6c346ec114e0f5b8a319f35aba624da8cf6ed4fb8a6fb"
            .hexToByteArray()
        val key = inspect(pkcs8)
        assertEquals(NativePasskeyKeyProfile.ED25519, key.profile)
        assertContentEquals(pkcs8, key.privateKeyPkcs8)
        assertContentEquals(
            "302a300506032b65700321003d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c"
                .hexToByteArray(),
            key.publicKeySpki,
        )
        assertContentEquals(key.publicKeySpki.copyOfRange(12, 44), key.publicKeyRaw)
        assertTrue(key.publicKeyX.isEmpty() && key.publicKeyY.isEmpty())
        assertTrue(key.publicKeyN.isEmpty() && key.publicKeyE.isEmpty())
        assertEquals(
            "92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da" +
                "085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00",
            sign(NativePasskeyAlgorithm.EDDSA, pkcs8).toHexString(),
        )
    }

    @Test
    fun `RS256 signs with 2048 and 3072 bit keys`() {
        for (bits in listOf(2048, 3072)) {
            val pkcs8 = rsaPkcs8(bits)
            val key = inspect(pkcs8)
            assertEquals(NativePasskeyKeyProfile.RSA, key.profile)
            assertContentEquals(pkcs8, key.privateKeyPkcs8)
            // The SPKI ends with the modulus and the exponent, each an ASN.1 INTEGER.
            val components = key.publicKeyN + "0203".hexToByteArray() + key.publicKeyE
            assertContentEquals(components, key.publicKeySpki.takeLast(components.size).toByteArray())
            assertEquals(bits / 8, key.publicKeyN.size)
            assertTrue(key.publicKeyX.isEmpty() && key.publicKeyY.isEmpty() && key.publicKeyRaw.isEmpty())
            assertEquals(bits / 8, sign(NativePasskeyAlgorithm.RS256, pkcs8).size)
            assertEquals(
                NativePasskeySignResult.Error(NativePasskeyKeyError.UNSUPPORTED),
                NativeCrypto.passkeys.sign(NativePasskeyAlgorithm.EDDSA, pkcs8, byteArrayOf(0x72)),
            )
        }
    }

    @Test
    fun `X25519 keys are unsupported`() {
        val x25519 = "302e020100300506032b656e04220420".hexToByteArray() + ByteArray(32) { 1 }
        assertEquals(
            NativePasskeyKeyInspectionResult.Error(NativePasskeyKeyError.UNSUPPORTED),
            NativeCrypto.passkeys.inspect(x25519),
        )
    }

    @Test
    fun `generated EdDSA and RS256 keys inspect and sign through the native boundary`() {
        for ((algorithm, signatureSize) in listOf(
            NativePasskeyAlgorithm.EDDSA to 64,
            NativePasskeyAlgorithm.RS256 to 256,
        )) {
            val key = NativeCrypto.passkeys.generate(algorithm)
            assertEquals(algorithm.profile, key.profile)
            val inspected = inspect(key.privateKeyPkcs8)
            assertContentEquals(key.privateKeyPkcs8, inspected.privateKeyPkcs8)
            assertContentEquals(key.publicKeySpki, inspected.publicKeySpki)
            assertEquals(signatureSize, sign(algorithm, key.privateKeyPkcs8).size)
            key.clear()
            val public = key.publicKeyRaw + key.publicKeyN + key.publicKeyE + key.publicKeySpki
            assertTrue((key.privateKeyPkcs8 + public).all { it == 0.toByte() })
        }
    }

    private fun inspect(pkcs8: ByteArray): NativePasskeyKeyMaterial =
        assertIs<NativePasskeyKeyInspectionResult.Success>(NativeCrypto.passkeys.inspect(pkcs8)).keyMaterial

    private fun sign(algorithm: NativePasskeyAlgorithm, pkcs8: ByteArray): ByteArray =
        assertIs<NativePasskeySignResult.Success>(
            NativeCrypto.passkeys.sign(algorithm, pkcs8, byteArrayOf(0x72)),
        ).signature

    private fun rsaPkcs8(bits: Int): ByteArray {
        val key = NativeCrypto.ssh.generate(NativeSshKeyType.RSA, bits)
        val text = NativeCrypto.ssh.describe(NativeSshKeyType.RSA, key.privateKey, key.publicKey)
        return NativeCrypto.ssh.exportCxf(text.privateKeyPem, text.publicKeyOpenSsh).privateKeyPkcs8
    }

    private fun checkKey(algorithm: NativePasskeyAlgorithm, profile: NativePasskeyKeyProfile, size: Int) {
        val generated = NativeCrypto.passkeys.generate(algorithm)
        try {
            assertEquals(profile, generated.profile)
            assertEquals(size, generated.publicKeyX.size)
            assertEquals(size, generated.publicKeyY.size)
            assertTrue(generated.publicKeySpki.isNotEmpty())

            val inspected = assertIs<NativePasskeyKeyInspectionResult.Success>(
                NativeCrypto.passkeys.inspect(generated.privateKeyPkcs8),
            ).keyMaterial
            try {
                assertEquals(profile, inspected.profile)
                assertContentEquals(generated.privateKeyPkcs8, inspected.privateKeyPkcs8)
                assertContentEquals(generated.publicKeyX, inspected.publicKeyX)
                assertContentEquals(generated.publicKeyY, inspected.publicKeyY)
                assertContentEquals(generated.publicKeySpki, inspected.publicKeySpki)
            } finally {
                inspected.clear()
            }

            val signature = assertIs<NativePasskeySignResult.Success>(
                NativeCrypto.passkeys.sign(
                    algorithm = algorithm,
                    privateKeyPkcs8 = generated.privateKeyPkcs8,
                    data = "authenticator-data".encodeToByteArray(),
                ),
            ).signature
            try {
                assertTrue(signature.size in 8..(8 + 2 * size))
                assertEquals(0x30.toByte(), signature.first())
            } finally {
                signature.fill(0)
            }
        } finally {
            generated.clear()
        }
    }

    @Test
    fun `contradictory inspection response scrubs unclaimed key material`() {
        val material = validMaterialProto()
        val error = assertFailsWith<NativeCryptoException> {
            NativeCryptoPasskeys.decodeInspectionResult(
                operation = "test_inspect",
                result = PasskeyKeyInspectionProto(
                    keyMaterial = material,
                    error = PasskeyKeyErrorProto.MALFORMED,
                ),
            )
        }

        assertEquals(NativeCryptoErrorCode.MALFORMED_RESPONSE, error.code)
        assertScrubbed(material)
    }

    @Test
    fun `P-384 inspection rejects and scrubs P-256 sized coordinates`() {
        val material = validMaterialProto().copy(profile = PasskeyKeyProfileProto.EC_P384)
        val error = assertFailsWith<NativeCryptoException> {
            NativeCryptoPasskeys.decodeInspectionResult(
                operation = "test_inspect",
                result = PasskeyKeyInspectionProto(keyMaterial = material),
            )
        }
        assertEquals(NativeCryptoErrorCode.MALFORMED_RESPONSE, error.code)
        assertScrubbed(material)
    }

    @Test
    fun `inspection rejects and scrubs mixed public key representations`() {
        val mixed = PasskeyKeyProfileProto.entries.map { profile ->
            validMaterialProto().copy(profile = profile, publicKeyRaw = ByteArray(1312) { 1 })
        } + validMaterialProto().copy(publicKeyN = ByteArray(256) { 1 }, publicKeyE = byteArrayOf(1, 0, 1))
        for (key in mixed) {
            assertFailsWith<NativeCryptoException> {
                NativeCryptoPasskeys.decodeInspectionResult("inspect", PasskeyKeyInspectionProto(keyMaterial = key))
            }
            assertScrubbed(key)
        }
    }

    @Test
    fun `the longest ES512 signature is accepted`() {
        // Two 66-byte integers. Their highest bit is clear, so they need no sign byte.
        val integer = "024201".hexToByteArray() + ByteArray(65) { -1 }
        val signature = "308188".hexToByteArray() + integer + integer
        val result = NativeCryptoPasskeys.decodeSignResult(
            "sign",
            NativePasskeyAlgorithm.ES512,
            PasskeySignResultProto(signature = PasskeySignatureProto(PasskeyAlgorithmProto.ES512, signature)),
        )
        assertEquals(139, assertIs<NativePasskeySignResult.Success>(result).signature.size)
    }

    @Test
    fun `raw signatures of another size are rejected and scrubbed`() {
        for ((algorithm, proto, size) in listOf(
            Triple(NativePasskeyAlgorithm.ML_DSA_65, PasskeyAlgorithmProto.ML_DSA_65, 3308),
            Triple(NativePasskeyAlgorithm.EDDSA, PasskeyAlgorithmProto.EDDSA, 63),
            Triple(NativePasskeyAlgorithm.RS256, PasskeyAlgorithmProto.RS256, 255),
            Triple(NativePasskeyAlgorithm.RS256, PasskeyAlgorithmProto.RS256, 512),
        )) {
            val signature = ByteArray(size) { 1 }
            assertFailsWith<NativeCryptoException> {
                NativeCryptoPasskeys.decodeSignResult(
                    "sign",
                    algorithm,
                    PasskeySignResultProto(signature = PasskeySignatureProto(proto, signature)),
                )
            }
            assertTrue(signature.all { it == 0.toByte() }, "$algorithm, $size")
        }
    }

    @Test
    fun `successful inspection transfers key material ownership`() {
        val material = validMaterialProto()
        val result = assertIs<NativePasskeyKeyInspectionResult.Success>(
            NativeCryptoPasskeys.decodeInspectionResult(
                operation = "test_inspect",
                result = PasskeyKeyInspectionProto(keyMaterial = material),
            ),
        )

        try {
            assertContentEquals(byteArrayOf(1, 2, 3), result.keyMaterial.privateKeyPkcs8)
            assertTrue(result.keyMaterial.publicKeyX.any { it != 0.toByte() })
            assertTrue(result.keyMaterial.publicKeyY.any { it != 0.toByte() })
            assertContentEquals(byteArrayOf(4, 5, 6), result.keyMaterial.publicKeySpki)
        } finally {
            result.keyMaterial.clear()
        }
    }

    @Test
    fun `contradictory sign response scrubs unclaimed signature`() {
        val signature = byteArrayOf(0x30, 6, 2, 1, 1, 2, 1, 1)
        val error = assertFailsWith<NativeCryptoException> {
            NativeCryptoPasskeys.decodeSignResult(
                operation = "test_sign",
                algorithm = NativePasskeyAlgorithm.ES256,
                result = PasskeySignResultProto(
                    signature = PasskeySignatureProto(
                        algorithm = PasskeyAlgorithmProto.ES256,
                        signature = signature,
                    ),
                    error = PasskeyKeyErrorProto.MALFORMED,
                ),
            )
        }

        assertEquals(NativeCryptoErrorCode.MALFORMED_RESPONSE, error.code)
        assertTrue(signature.all { it == 0.toByte() })
    }

    private fun validMaterialProto(): PasskeyKeyMaterialProto = PasskeyKeyMaterialProto(
        profile = PasskeyKeyProfileProto.EC_P256,
        privateKeyPkcs8 = byteArrayOf(1, 2, 3),
        publicKeyX = ByteArray(32) { 0x11.toByte() },
        publicKeyY = ByteArray(32) { 0x22.toByte() },
        publicKeySpki = byteArrayOf(4, 5, 6),
    )

    private fun assertScrubbed(material: PasskeyKeyMaterialProto) {
        assertTrue(material.privateKeyPkcs8.all { it == 0.toByte() })
        assertTrue(material.publicKeyX.all { it == 0.toByte() })
        assertTrue(material.publicKeyY.all { it == 0.toByte() })
        assertTrue(material.publicKeySpki.all { it == 0.toByte() })
        assertTrue(material.publicKeyRaw.all { it == 0.toByte() })
        assertTrue((material.publicKeyN + material.publicKeyE).all { it == 0.toByte() })
    }
}
