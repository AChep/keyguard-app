package com.artemchep.keyguard.feature.auth.oauth

import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.common.service.text.url
import com.artemchep.keyguard.test.TestCryptoGenerator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals

class OAuthPkceTest {
    @Test
    fun `a new attempt has a random state and an S256 challenge`() {
        val base64 = Base64ServiceImpl()
        var next = 0
        val crypto = object : TestCryptoGenerator() {
            override fun seed(length: Int): ByteArray = ByteArray(length) { (next + it).toByte() }
                .also { next += 1 }

            override fun hashSha256(data: ByteArray): ByteArray = data.reversedArray()
        }

        val created = OAuthPkce.create(crypto, base64)

        assertNotEquals(created.state, created.verifier)
        assertFalse('=' in created.verifier || '+' in created.verifier || '/' in created.verifier)
        assertEquals(
            base64.url(base64.encodeToString(created.verifier.encodeToByteArray().reversedArray())),
            created.challenge,
        )
    }
}
