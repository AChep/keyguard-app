package com.artemchep.keyguard.feature.gpgkey.expiration

import com.artemchep.keyguard.common.service.crypto.GpgKeyExpirationError
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A renewal failure the user can act on must not read like one they cannot, and
 * the reverse: a key with no verifiable self-signature is unrepairable, and the
 * generic "the original key was left unchanged" wording invites a pointless retry.
 */
class GpgKeyExpirationMessagesTest {
    @Test
    fun `a key with no verifiable self-signature says so instead of failing generically`() {
        listOf(
            GpgKeyExpirationError.MissingSelfSignature,
            GpgKeyExpirationError.SignatureVerificationFailed,
        ).forEach { reason ->
            assertEquals(
                Res.string.gpg_key_expiry_missing_self_signature_message,
                gpgKeyExpirationFailureMessage(reason),
                "$reason must report an unrepairable key",
            )
        }
    }
}
