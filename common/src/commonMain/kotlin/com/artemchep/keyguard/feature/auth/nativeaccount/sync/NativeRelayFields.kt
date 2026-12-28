package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import com.artemchep.keyguard.common.usecase.GetAppLinkThisDevice
import com.artemchep.keyguard.core.store.bitwarden.P2pNetwork
import com.artemchep.keyguard.core.store.bitwarden.normalized
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.auth.common.Validated
import com.artemchep.keyguard.feature.auth.keyguard.KeyguardNetworkAdvanced
import com.artemchep.keyguard.feature.auth.keyguard.KeyguardNetworkState
import com.artemchep.keyguard.feature.auth.keyguard.keyguardNetworkFlow
import com.artemchep.keyguard.feature.nativeaccount.pair.NativePairingCode
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.provider.keyguard.isSelfHostedRelay
import com.artemchep.keyguard.provider.keyguard.relayHostOrNull
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.addnative_relay_token_requires_server
import com.artemchep.keyguard.res.error_invalid_url
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** Both addresses must fit in a pairing code. */
internal fun RememberStateFlowScope.nativeRelayFlow(initial: P2pNetwork): Flow<KeyguardNetworkAdvanced> =
    keyguardNetworkFlow(initial).map { fields ->
        val relay = pairingUrl(fields.relayUrl)
        val ice = pairingUrl(fields.iceUrl)
        val token = if (fields.accessToken.model.isNotEmpty() && !isSelfHostedRelay(relay.model)) {
            Validated.Failure(fields.accessToken.model, translate(Res.string.addnative_relay_token_requires_server))
        } else {
            fields.accessToken
        }
        val state = fields.state
        val url = state.relayUrl.withError(relay)
        KeyguardNetworkAdvanced(
            state = state.copy(
                relayUrl = url.copy(
                    onChange = { value ->
                        if (url.text.trim() != value.trim()) state.accessToken.onSetText?.invoke("")
                        url.onChange?.invoke(value)
                    },
                    onSetText = { value ->
                        state.accessToken.onSetText?.invoke("")
                        url.onSetText?.invoke(value)
                    },
                ),
                iceUrl = state.iceUrl.withError(ice),
                accessToken = state.accessToken.withError(token),
            ),
            relayUrl = relay,
            iceUrl = ice,
            accessToken = token,
        )
    }

private suspend fun TranslatorScope.pairingUrl(field: Validated<String>): Validated<String> {
    val url = field.model
    if (url.isEmpty() || field is Validated.Failure) return field
    val authority = url.substringAfter("://").substringBefore('/')
    val valid = url.encodeToByteArray().size <= NativePairingCode.MAX_URL_SIZE &&
        '@' !in authority && '?' !in url && '#' !in url && relayHostOrNull(url) != null
    return if (valid) field else Validated.Failure(url, translate(Res.string.error_invalid_url))
}

private fun TextFieldModel.withError(field: Validated<String>): TextFieldModel =
    if (field is Validated.Failure) copy(state = state.copy(error = field.error)) else this

/** A one-time copy. Write the token last because changing the relay clears its previous credential. */
internal suspend fun KeyguardNetworkState.copyRelayFrom(getDevice: GetAppLinkThisDevice) {
    val network = getDevice().first().network.normalized()
    relayUrl.onSetText?.invoke(network.relayUrl.orEmpty())
    iceUrl.onSetText?.invoke(network.iceUrl.orEmpty())
    relayStorage.onChange?.invoke(network.relayStorage)
    accessToken.onSetText?.invoke(network.accessToken.orEmpty())
}
