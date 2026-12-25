package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.Id
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The fingerprint of an account: the same for the same account and host key, another for
 * another of either or another build's prefix, and always six groups of five digits.
 */
class VaultFingerprintTest {
    private val primitives = Primitives(FakeCrypto())

    private val acct = Id.of(ByteArray(32) { (it + 1).toByte() })

    private val hostKey = PublicBytes(ByteArray(32) { (0xa0 + it % 16).toByte() })

    @Test
    fun `each group is five bytes as an unsigned big-endian integer modulo 100000 with five digits`() {
        val hash = byteArrayOf(
            // 2^40 - 1: unsigned, not -1.
            -1, -1, -1, -1, -1,
            0, 0, 0, 0, 0,
            0, 0, 0, 0x01, 0x86.toByte(),
            0, 0, 0, 0x01, 0x87.toByte(),
            0x12, 0x34, 0x56, 0x78, 0x9a.toByte(),
            // The top bit set: unsigned again.
            0x80.toByte(), 0, 0, 0, 0,
            // Not read.
            0xaa.toByte(), 0xbb.toByte(),
        )
        assertEquals(listOf("27775", "00000", "00390", "00391", "93530", "13888"), VaultFingerprint.groupsOf(hash))
    }

    @Test
    fun `the same account and host key give the same fingerprint of 30 digits in six groups`() {
        val one = VaultFingerprint.of(primitives, acct, hostKey)
        val two = VaultFingerprint.of(Primitives(FakeCrypto(seed = 2)), acct, hostKey)
        assertEquals(one, two)
        assertEquals(one.groups, two.groups)
        assertEquals(32, one.hash.size)
        assertEquals(6, one.groups.size)
        assertTrue(one.groups.all { it.length == 5 && it.all(Char::isDigit) }, "Groups: ${one.groups}")
        assertEquals(VaultFingerprint.groupsOf(one.hash.toByteArray()), one.groups)
    }

    @Test
    fun `another account another host key or another prefix gives another fingerprint`() {
        val fingerprint = VaultFingerprint.of(primitives, acct, hostKey)
        val otherAcct = Id.of(ByteArray(32) { (it + 2).toByte() })
        val otherKey = PublicBytes(ByteArray(32) { (0xb0 + it % 16).toByte() })
        val otherPrefix = Primitives(FakeCrypto(), TEST_PREFIX)
        listOf(
            VaultFingerprint.of(primitives, otherAcct, hostKey),
            VaultFingerprint.of(primitives, acct, otherKey),
            VaultFingerprint.of(otherPrefix, acct, hostKey),
        ).forEach { other ->
            assertNotEquals(fingerprint, other)
            assertNotEquals(fingerprint.groups, other.groups)
        }
    }

    @Test
    fun `a host key that is not 32 bytes is refused`() {
        assertFailsWith<IllegalArgumentException> {
            VaultFingerprint.of(primitives, acct, PublicBytes(ByteArray(31)))
        }
    }
}
