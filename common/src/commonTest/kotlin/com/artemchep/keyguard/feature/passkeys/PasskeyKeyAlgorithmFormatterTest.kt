package com.artemchep.keyguard.feature.passkeys

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PasskeyKeyAlgorithmFormatterTest {
    @Test
    fun `known key profile shows its COSE algorithm`() {
        assertEquals(
            "ES256 (ECDSA P-256)",
            formatPasskeyKeyAlgorithm(keyAlgorithm = "ECDSA", keyCurve = "P-256"),
        )
        assertEquals(
            "ES384 (ECDSA P-384)",
            formatPasskeyKeyAlgorithm(keyAlgorithm = "ECDSA", keyCurve = "P-384"),
        )
        assertEquals("ES512 (ECDSA P-521)", formatPasskeyKeyAlgorithm("ECDSA", "P-521"))
        assertEquals("ML-DSA-44", formatPasskeyKeyAlgorithm("ML-DSA-44", ""))
        assertEquals("ML-DSA-65", formatPasskeyKeyAlgorithm("ML-DSA-65", ""))
        assertEquals("ML-DSA-87", formatPasskeyKeyAlgorithm("ML-DSA-87", ""))
        assertEquals("EdDSA Ed25519", formatPasskeyKeyAlgorithm("EdDSA", "Ed25519"))
        assertEquals("RS256 (RSASSA-PKCS1-v1_5)", formatPasskeyKeyAlgorithm("RSASSA-PKCS1-v1_5", ""))
    }

    @Test
    fun `padded key profile is not signable so it shows the stored parts`() {
        assertEquals(
            "ECDSA P-256",
            formatPasskeyKeyAlgorithm(keyAlgorithm = " ECDSA ", keyCurve = "P-256\n"),
        )
    }

    @Test
    fun `unknown key profile shows the stored parts`() {
        assertEquals(
            "EdDSA Ed448",
            formatPasskeyKeyAlgorithm(keyAlgorithm = "EdDSA", keyCurve = "Ed448"),
        )
        assertEquals(
            "ECDSA secp256k1",
            formatPasskeyKeyAlgorithm(keyAlgorithm = "ECDSA", keyCurve = "secp256k1"),
        )
        assertEquals(
            "ecdsa p-256",
            formatPasskeyKeyAlgorithm(keyAlgorithm = "ecdsa", keyCurve = "p-256"),
        )
    }

    @Test
    fun `blank parts are skipped`() {
        assertEquals(
            "ECDSA",
            formatPasskeyKeyAlgorithm(keyAlgorithm = "ECDSA", keyCurve = " "),
        )
        assertEquals(
            "P-256",
            formatPasskeyKeyAlgorithm(keyAlgorithm = "", keyCurve = "P-256"),
        )
        assertNull(formatPasskeyKeyAlgorithm(keyAlgorithm = "", keyCurve = ""))
        assertNull(formatPasskeyKeyAlgorithm(keyAlgorithm = " ", keyCurve = "\t"))
    }
}
