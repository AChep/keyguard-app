package com.artemchep.keyguard.provider.nativeaccount.pairing

import com.artemchep.keyguard.core.store.bitwarden.P2pNetwork
import com.artemchep.keyguard.core.store.bitwarden.normalized
import com.artemchep.keyguard.provider.keyguard.relayHostOrNull
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardRelayDefaults
import com.artemchep.keyguard.provider.keyguard.transport.RelayEndpoint
import com.artemchep.keyguard.provider.nativeaccount.link.supportsAccessToken

/**
 * The relay at [relayUrl] that a code or the other device names, with the access token of the
 * first of [saved] that was saved for that relay, if any
 * ([KeyguardRelayDefaults.endpointOfCode]); null where an address is unusable.
 */
internal fun namedRelay(
    relayUrl: String?,
    iceUrl: String?,
    vararg saved: P2pNetwork,
): RelayEndpoint? {
    // Validate what the other device supplied before the endpoint strips a default port.
    val url = relayUrl?.trim().orEmpty()
    if (url.isNotEmpty() && relayHostOrNull(url) == null) return null
    return try {
        saved.asSequence()
            .map { KeyguardRelayDefaults.endpointOfCode(relayUrl, iceUrl, it.normalized()) }
            .firstOrNull { it.token != null }
            ?: KeyguardRelayDefaults.endpoint(relayUrl, iceUrl)
    } catch (_: IllegalArgumentException) {
        null
    }
}

/**
 * Asks [prompt] for the access token of this relay after it refused this device; null where the
 * person cancels. Any other [failure], or one no token can help with, is thrown again.
 */
internal suspend fun RelayEndpoint.requestTokenAfter(
    failure: NativePairingException,
    prompt: NativeRelayTokenPrompt?,
): String? {
    if (failure.reason != NativePairingException.Reason.RELAY_TOKEN || prompt == null || !supportsAccessToken) {
        throw failure
    }
    val reason = if (token == null) NativeRelayTokenReason.MISSING else NativeRelayTokenReason.REJECTED
    return prompt(webSocketUrl, reason)
}
