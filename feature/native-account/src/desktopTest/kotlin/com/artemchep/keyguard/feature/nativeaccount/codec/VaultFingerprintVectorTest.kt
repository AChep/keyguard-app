package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.Id
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The fingerprint over real SHA-256, against a value worked out on its own: the digits two
 * builds show must not change.
 */
class VaultFingerprintVectorTest {
    @Test
    fun `the fingerprint of a known account and host key`() {
        val primitives = Primitives(NativeCryptoAdapter)
        val acct = Id.parseHex("0102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20")
        val hostKey = PublicBytes("a0a1a2a3a4a5a6a7a8a9aaabacadaeafa0a1a2a3a4a5a6a7a8a9aaabacadaeaf".hexToByteArray())
        val fingerprint = VaultFingerprint.of(primitives, acct, hostKey)
        // SHA-256("kg-native/v1/display/vault-fingerprint" ‖ 0x00 ‖ acct ‖ hostKey).
        assertEquals("64ce73e6a56e922ae785d728937e1bfcd837d22257f8bad15e2340074f8bb9e5", fingerprint.hash.toString())
        assertEquals(listOf("31781", "87877", "23355", "95522", "47614", "76299"), fingerprint.groups)
    }
}
