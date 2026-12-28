package com.artemchep.keyguard.common.service.watchtower

import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.feature.p2psync.crypto.P2pEncoding
import com.artemchep.keyguard.provider.keyguard.crypto.NativeP2pCrypto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class WatchtowerSyncTokenTest {
    private val tokens =
        WatchtowerSyncToken(P2pEncoding.base64Url(ByteArray(32)), NativeP2pCrypto(NativeCryptoGenerator()))

    private fun token(
        remoteId: String = "8b2f1c3e-0d4a-4f6b-9e7c-5a1d2b3c4d5e",
        type: Long = 3L,
        value: String? = "password",
    ) = tokens.of(remoteId, type, value)

    // The tokens travel between builds: a change breaks them all.
    @Test
    fun `a token never changes`() {
        assertEquals("ef050215ba14eba6", token())
    }

    @Test
    fun `another value, type or item is another token`() {
        assertNotEquals(tokens.of("a", 3, null), tokens.of("a", 3, ""))
        val token = token()
        assertNotEquals(token, token(value = "other"))
        assertNotEquals(token, token(type = 4L))
        assertNotEquals(token, token(remoteId = "another"))
    }
}
