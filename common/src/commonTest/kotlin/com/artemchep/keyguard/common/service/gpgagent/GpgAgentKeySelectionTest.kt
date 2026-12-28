package com.artemchep.keyguard.common.service.gpgagent

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GpgAgentKeySelectionTest {
    @Test
    fun `discovery combines capabilities and keeps stable display metadata across copies`() {
        val candidates = listOf(
            key("0-public"),
            key("signer", canSign = true),
            key("decryptor", canDecrypt = true).copy(keygrip = KEYGRIP.lowercase()),
        )

        val keys = candidates.toGpgAgentKeys()
        assertEquals(keys, candidates.reversed().toGpgAgentKeys())
        val combined = keys.single()
        assertEquals(KEYGRIP, combined.keygrip)
        assertEquals("decryptor", combined.name)
        assertTrue(combined.canSign)
        assertTrue(combined.canDecrypt)
    }

    @Test
    fun `component keygrips remain separate even when fingerprints match`() {
        val keys = listOf(
            key("a", canSign = true),
            key("b", canDecrypt = true).copy(keygrip = OTHER_KEYGRIP),
        ).toGpgAgentKeys()

        assertEquals(listOf(KEYGRIP, OTHER_KEYGRIP), keys.map { it.keygrip })
        assertTrue(keys.first().canSign)
        assertFalse(keys.first().canDecrypt)
        assertFalse(keys.last().canSign)
        assertTrue(keys.last().canDecrypt)
    }

    private fun key(
        id: String,
        canSign: Boolean = false,
        canDecrypt: Boolean = false,
    ) = GpgAgentKeyInfoRow(
        accountId = "account",
        cipherId = id,
        keygrip = KEYGRIP,
        fingerprint = FINGERPRINT,
        algorithm = "RSA",
        canSign = canSign,
        canDecrypt = canDecrypt,
        name = id,
    )

    private companion object {
        const val KEYGRIP = "ABCDEF0123456789ABCDEF0123456789ABCDEF01"
        const val OTHER_KEYGRIP = "ABCDEF0123456789ABCDEF0123456789ABCDEF02"
        const val FINGERPRINT = "0123456789ABCDEF0123456789ABCDEF01234567"
    }
}
