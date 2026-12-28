package com.artemchep.keyguard.feature.auth.keyguard

import com.artemchep.keyguard.feature.auth.keyguard.pairing.pairingCodeError
import com.artemchep.keyguard.feature.p2psync.crypto.P2pEncoding
import com.artemchep.keyguard.feature.p2psync.model.PairingCode
import com.artemchep.keyguard.feature.p2psync.model.SyncScope
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_link_pairing_error_invalid_code
import com.artemchep.keyguard.res.app_link_pairing_error_wrong_kind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What the code field of a pairing of linked devices says of the text pasted into it. */
class PairingCodeErrorTest {
    private val code = PairingCode(
        psk = ByteArray(32) { 1 },
        pub = ByteArray(32) { 2 },
        member = true,
        expiresAt = 1_800_000_000,
        scope = SyncScope.APP,
    )

    @Test
    fun `a code of linked devices is handed over`() {
        assertNull(pairingCodeError(code.encode()))
    }

    @Test
    fun `a code of another kind of pairing says so`() {
        val bytes = code.toByteArray()
        // The flags: a scope, in bits 1 to 3, of a kind this build does not know.
        bytes[2] = (bytes[2].toInt() or (0b111 shl 1)).toByte()
        val text = PairingCode.PREFIX + P2pEncoding.base32UpperCase(bytes)
        assertEquals(Res.string.app_link_pairing_error_wrong_kind, pairingCodeError(text))
    }

    @Test
    fun `text that is no code is not a pairing code`() {
        assertEquals(Res.string.app_link_pairing_error_invalid_code, pairingCodeError("hello"))
        assertEquals(Res.string.app_link_pairing_error_invalid_code, pairingCodeError("KGP:AAAA"))
    }
}
