package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Key
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.awaitConfirmation
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.provider.keyguard.transport.RelayEndpoint
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_link_connection_relay_token_error_invalid
import com.artemchep.keyguard.res.app_link_connection_relay_token_label
import com.artemchep.keyguard.res.app_link_connection_title
import com.artemchep.keyguard.res.linked_vault_receive_relay_token_hint
import com.artemchep.keyguard.res.native_relay_token_prompt
import com.artemchep.keyguard.res.native_relay_token_rejected
import com.artemchep.keyguard.ui.icons.icon

/** A different invitation relay may need its own token before the first sync. */
internal suspend fun RememberStateFlowScope.requestNativeRelayToken(
    factory: ConfirmationRouteFactory,
    relayUrl: String,
    retry: Boolean = false,
    optional: Boolean = false,
): String? {
    val field = ConfirmationRoute.Args.Item.StringItem(
        key = "relay_token",
        title = translate(Res.string.app_link_connection_relay_token_label),
        type = ConfirmationRoute.Args.Item.StringItem.Type.Password,
        canBeEmpty = optional,
        ephemeral = true,
    )
    val explanation = when {
        optional -> Res.string.linked_vault_receive_relay_token_hint
        retry -> Res.string.native_relay_token_rejected
        else -> Res.string.native_relay_token_prompt
    }
    val args = ConfirmationRoute.Args(
        title = translate(Res.string.app_link_connection_title),
        icon = icon(Icons.Outlined.Key),
        message = relayUrl + "\n\n" + translate(explanation),
        items = listOf(field),
        validate = { values ->
            val token = (values[field.key] as? String).orEmpty().trim()
            if (token.isEmpty() || RelayEndpoint.isValidToken(token)) {
                emptyMap()
            } else {
                mapOf(field.key to TextHolder.Res(Res.string.app_link_connection_relay_token_error_invalid))
            }
        },
    )
    val answer = awaitConfirmation(factory, args) as? ConfirmationResult.Confirm ?: return null
    return (answer.data[field.key] as? String)?.trim()
}
