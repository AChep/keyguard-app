package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Devices
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.usecase.ConfirmAccessByPasswordUseCase
import com.artemchep.keyguard.feature.auth.keyguard.awaitKeyguardAuthorityPassword
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.loading.LoadingTask
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.provider.nativeaccount.pairing.LinkedVaultInvitations
import com.artemchep.keyguard.provider.nativeaccount.pairing.VaultDestination
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_link_invitations_pending
import com.artemchep.keyguard.res.app_link_invitations_ready
import com.artemchep.keyguard.res.app_link_invitations_setup
import com.artemchep.keyguard.res.app_link_invitations_unavailable
import com.artemchep.keyguard.res.linked_vault_setup_enable
import com.artemchep.keyguard.res.linked_vault_setup_enable_action
import com.artemchep.keyguard.res.linked_vault_setup_mac
import com.artemchep.keyguard.res.linked_vault_setup_preparing
import com.artemchep.keyguard.res.linked_vault_setup_relay_storage
import com.artemchep.keyguard.res.linked_vault_setup_remote
import com.artemchep.keyguard.res.linked_vault_setup_required_local
import com.artemchep.keyguard.res.linked_vault_setup_unsupported
import com.artemchep.keyguard.res.linked_vault_status_ready
import com.artemchep.keyguard.ui.icons.icon
import org.jetbrains.compose.resources.StringResource

internal fun RememberStateFlowScope.invitationSetup(
    invitations: LinkedVaultInvitations,
    dialogs: ConfirmationRouteFactory,
    password: ConfirmAccessByPasswordUseCase,
    executor: LoadingTask,
) = onClick {
    val secret = awaitKeyguardAuthorityPassword(
        dialogs,
        password,
        Res.string.linked_vault_setup_enable,
        icon(Icons.Outlined.Devices),
        confirmLabel = translate(Res.string.linked_vault_setup_enable_action),
    ) ?: return@onClick
    executor.execute(ioEffect { invitations.enable(secret) })
}

internal fun VaultDestination.invitationReadiness() = when {
    unsupported -> Res.string.linked_vault_setup_unsupported
    !enabled -> Res.string.linked_vault_setup_relay_storage
    sent != null -> Res.string.app_link_invitations_pending
    key != null -> Res.string.app_link_invitations_ready
    platform == "macos" -> Res.string.linked_vault_setup_mac
    else -> Res.string.linked_vault_setup_remote
}

internal fun VaultDestination.invitationSummary() = when (val status = invitationReadiness()) {
    Res.string.linked_vault_setup_unsupported,
    Res.string.linked_vault_setup_relay_storage,
    -> Res.string.app_link_invitations_unavailable

    Res.string.linked_vault_setup_mac,
    Res.string.linked_vault_setup_remote,
    -> Res.string.app_link_invitations_setup

    Res.string.app_link_invitations_ready -> Res.string.linked_vault_status_ready

    else -> status
}

internal fun List<VaultDestination>.receivingStatus(): StringResource? {
    val supported = filterNot { it.unsupported }
    return when {
        supported.isEmpty() -> null
        supported.none { it.enabled } -> Res.string.linked_vault_setup_relay_storage
        supported.any { it.needsSetup } -> Res.string.linked_vault_setup_required_local
        supported.any { it.enabled && !it.confirmed } -> Res.string.linked_vault_setup_preparing
        else -> Res.string.linked_vault_status_ready
    }
}
