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
    }

    @Test
    fun `ML-DSA uses seed-only PKCS8 and fixed-width raw keys and signatures`() {
        for ((algorithm, publicSize, signatureSize) in listOf(
            Triple(NativePasskeyAlgorithm.ML_DSA_44, 1312, 2420),
            Triple(NativePasskeyAlgorithm.ML_DSA_65, 1952, 3309),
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
    fun `arbitrary decoded bytes are a malformed passkey key`() {
        assertEquals(
            NativePasskeyKeyInspectionResult.Error(NativePasskeyKeyError.MALFORMED),
            NativeCrypto.passkeys.inspect(byteArrayOf(0, 1, 2, 3, 4, 5)),
        )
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
        for (profile in listOf(PasskeyKeyProfileProto.EC_P256, PasskeyKeyProfileProto.ML_DSA_44)) {
            val key = validMaterialProto().copy(profile = profile, publicKeyRaw = ByteArray(1312) { 1 })
            assertFailsWith<NativeCryptoException> {
                NativeCryptoPasskeys.decodeInspectionResult("inspect", PasskeyKeyInspectionProto(keyMaterial = key))
            }
            assertScrubbed(key)
        }
    }

    @Test
    fun `ML-DSA rejects and scrubs truncated signatures`() {
        val truncated = ByteArray(3308) { 1 }
        assertFailsWith<NativeCryptoException> {
            NativeCryptoPasskeys.decodeSignResult(
                "sign",
                NativePasskeyAlgorithm.ML_DSA_65,
                PasskeySignResultProto(signature = PasskeySignatureProto(PasskeyAlgorithmProto.ML_DSA_65, truncated)),
            )
        }
        assertTrue(truncated.all { it == 0.toByte() })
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
    }
}
