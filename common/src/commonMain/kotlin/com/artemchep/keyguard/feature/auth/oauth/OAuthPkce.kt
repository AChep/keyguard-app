package com.artemchep.keyguard.feature.auth.oauth

import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.common.service.text.url

/**
 * The secrets of one authorization code attempt with PKCE: a random state,
 * a random verifier and its S256 challenge, each base64url encoded.
 */
class OAuthPkce(
    val state: String,
    val verifier: String,
    val challenge: String,
) {
    override fun toString(): String = "OAuthPkce"

    companion object {
        private const val RANDOM_BYTES = 32

        fun create(
            crypto: CryptoGenerator,
            base64: Base64Service,
        ): OAuthPkce {
            fun encode(bytes: ByteArray) = base64.url(base64.encodeToString(bytes))
            val verifier = encode(crypto.seed(RANDOM_BYTES))
            return OAuthPkce(
                state = encode(crypto.seed(RANDOM_BYTES)),
                verifier = verifier,
                challenge = encode(crypto.hashSha256(verifier.encodeToByteArray())),
            )
        }
    }
}
