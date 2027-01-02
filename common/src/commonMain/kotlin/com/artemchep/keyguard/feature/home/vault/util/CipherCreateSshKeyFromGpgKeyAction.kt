package com.artemchep.keyguard.feature.home.vault.util

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.KeyPair
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.service.crypto.GpgSshKey
import com.artemchep.keyguard.common.service.crypto.KeyPairGenerator
import com.artemchep.keyguard.common.service.crypto.gpgShortKeyId
import com.artemchep.keyguard.common.service.gpgagent.getGpgAgentPrivateKeyArmored
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.awaitConfirmation
import com.artemchep.keyguard.feature.gpgkey.formatGpgAlgorithm
import com.artemchep.keyguard.feature.home.vault.add.AddRoute
import com.artemchep.keyguard.feature.home.vault.add.LeAddRoute
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.navigation.state.translate
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.ciphers_action_create_ssh_key_from_gpg_key_failed_title
import com.artemchep.keyguard.res.ciphers_action_create_ssh_key_from_gpg_key_message
import com.artemchep.keyguard.res.generator_create_item_with_ssh_key_title
import com.artemchep.keyguard.res.gpg_key_expiry_primary
import com.artemchep.keyguard.res.gpg_key_expiry_subkey
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.icons.icon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val ITEM_KEY = "key"

/**
 * Copies one of the authentication [keys] of a GPG Key item into the editor
 * of a new SSH Key item. Nothing is stored until the user saves that item.
 */
fun RememberStateFlowScope.cipherCreateSshKeyFromGpgKeyAction(
    confirmationRouteFactory: ConfirmationRouteFactory,
    keyPairGenerator: KeyPairGenerator,
    cipher: DSecret,
    keys: List<GpgSshKey>,
) = FlatItemAction(
    id = "cipher.createSshKeyFromGpgKey",
    leading = icon(Icons.Outlined.Add),
    title = Res.string.generator_create_item_with_ssh_key_title.wrap(),
    onClick = onClick {
        val key = awaitGpgSshKey(confirmationRouteFactory, keys)
            ?: return@onClick
        val keyPair = withContext(Dispatchers.Default) {
            keyPairGenerator.fromGpgKeyOrNull(cipher, key)
        }
        if (keyPair == null) {
            message(
                ToastMessage(
                    type = ToastMessage.Type.ERROR,
                    title = translate(Res.string.ciphers_action_create_ssh_key_from_gpg_key_failed_title),
                ),
            )
            return@onClick
        }
        val route = LeAddRoute(
            args = AddRoute.Args(
                type = DSecret.Type.SshKey,
                name = cipher.name,
                keyPair = keyPair,
            ),
        )
        navigate(NavigationIntent.NavigateToRoute(route))
    },
)

/** Explains the copy and, if there is a choice, asks which of the [keys] to copy. */
private suspend fun RememberStateFlowScope.awaitGpgSshKey(
    confirmationRouteFactory: ConfirmationRouteFactory,
    keys: List<GpgSshKey>,
): GpgSshKey? {
    val singleKey = keys.singleOrNull()
    val result = awaitConfirmation(
        confirmationRouteFactory = confirmationRouteFactory,
        args = ConfirmationRoute.Args(
            title = translate(Res.string.generator_create_item_with_ssh_key_title),
            message = translate(Res.string.ciphers_action_create_ssh_key_from_gpg_key_message),
            items = if (singleKey != null) emptyList() else listOf(createKeyItem(keys)),
        ),
    )
    if (result !is ConfirmationResult.Confirm) {
        return null
    }
    return singleKey ?: keys.firstOrNull { it.fingerprint == result.data[ITEM_KEY] }
}

private suspend fun RememberStateFlowScope.createKeyItem(keys: List<GpgSshKey>) = ConfirmationRoute.Args.Item.EnumItem(
    key = ITEM_KEY,
    value = keys.first().fingerprint,
    items = keys.map { key ->
        ConfirmationRoute.Args.Item.EnumItem.Item(
            key = key.fingerprint,
            title = if (key.primary) {
                translate(Res.string.gpg_key_expiry_primary)
            } else {
                translate(Res.string.gpg_key_expiry_subkey, key.keyId.gpgShortKeyId())
            },
            text = formatGpgAlgorithm(
                algorithm = key.type.title,
                // The names of the other types tell the size.
                bitStrength = key.bitStrength.takeIf { key.type == KeyPair.Type.RSA },
            ),
        )
    },
)

private fun KeyPairGenerator.fromGpgKeyOrNull(
    cipher: DSecret,
    key: GpgSshKey,
): KeyPair? = runCatchingNonFatal {
    fromGpgKey(
        privateKeyArmored = cipher.getGpgAgentPrivateKeyArmored().orEmpty(),
        fingerprint = key.fingerprint,
    ).let(::populate)
}.getOrNull()
