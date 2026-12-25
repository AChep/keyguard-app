package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken.Secret
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.awaitConfirmation
import com.artemchep.keyguard.feature.confirmation.awaitConfirmationDialog
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.provider.nativeaccount.keys.IncorrectApprovalPassword
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeApprovalStoreManager
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.error_incorrect_password
import com.artemchep.keyguard.res.native_approve_biometric
import com.artemchep.keyguard.res.native_approve_disable
import com.artemchep.keyguard.res.native_approve_disable_all
import com.artemchep.keyguard.res.native_approve_enable_text
import com.artemchep.keyguard.res.native_approve_unavailable
import com.artemchep.keyguard.res.native_key_protection_repair_recovery_code_text
import com.artemchep.keyguard.res.native_key_protection_repair_signing_key_text
import com.artemchep.keyguard.res.native_password_earlier
import com.artemchep.keyguard.res.native_password_finishing
import com.artemchep.keyguard.res.native_password_repair
import com.artemchep.keyguard.ui.icons.icon
import kotlinx.coroutines.flow.combine
import org.koin.compose.currentKoinScope

internal class NativeProtectionActions(
    val notice: String?,
    val biometric: Boolean,
    val repair: (() -> Unit)?,
    val enable: (() -> Unit)?,
    val disable: (() -> Unit)?,
    val disableAll: (() -> Unit)?,
)

@Composable
internal fun produceProtectionActions(accountId: String): NativeProtectionActions? = with(currentKoinScope()) {
    val manager = get<NativeApprovalStoreManager>()
    val factory = get<ConfirmationRouteFactory>()
    produceScreenState<NativeProtectionActions?>(
        key = "native_protection:$accountId",
        initial = null,
        args = arrayOf(manager, factory),
    ) {
        combine(manager.statuses(), manager.eligible(accountId)) { accounts, active ->
            val state = accounts.firstOrNull { it.accountId == accountId } ?: return@combine null
            val available = manager.available
            val notice = protectionNotice(state) ?: if (state.enabled && !available) {
                translate(Res.string.native_approve_unavailable)
            } else {
                null
            }
            val canEnable = active && !state.pending && Secret.SigningSeed !in state.repair &&
                !state.enabled && available
            NativeProtectionActions(
                notice = notice,
                biometric = state.enabled && available,
                repair = onClick { repairProtection(factory, manager, accountId, notice) }
                    .takeIf { !state.pending && state.repair.isNotEmpty() },
                enable = onClick { enableProtection(factory, manager, accountId) }.takeIf { canEnable },
                disable = onClick { disableProtection(factory, manager, accountId) }.takeIf { state.enabled },
                disableAll = onClick { disableProtection(factory, manager, null) }.takeIf {
                    accounts.count { it.enabled } > 1
                },
            )
        }
    }
}

private suspend fun RememberStateFlowScope.protectionNotice(state: NativeApprovalStoreManager.Status): String? {
    if (state.pending) return translate(Res.string.native_password_finishing)
    return buildList {
        if (Secret.SigningSeed in state.repair) {
            add(translate(Res.string.native_key_protection_repair_signing_key_text))
        }
        if (Secret.RecoveryCode in state.repair) {
            add(translate(Res.string.native_key_protection_repair_recovery_code_text))
        }
    }.joinToString("\n").ifBlank { null }
}

private suspend fun RememberStateFlowScope.repairProtection(
    factory: ConfirmationRouteFactory,
    manager: NativeApprovalStoreManager,
    accountId: String,
    notice: String?,
) {
    val field = nativeHostPasswordItem()
    val args = ConfirmationRoute.Args(
        icon = icon(Icons.Outlined.Shield),
        title = translate(Res.string.native_password_repair),
        message = notice,
        items = listOf(field, field.copy(key = "earlier", title = translate(Res.string.native_password_earlier))),
    )
    val response = awaitConfirmation(factory, args) as? ConfirmationResult.Confirm ?: return
    val current = response.data[field.key]
    val earlier = response.data["earlier"]
    if (current !is String || earlier !is String) return
    if (!manager.repair(accountId, current, earlier)) {
        message(ToastMessage(type = ToastMessage.Type.ERROR, title = translate(Res.string.error_incorrect_password)))
    }
}

private suspend fun RememberStateFlowScope.enableProtection(
    factory: ConfirmationRouteFactory,
    manager: NativeApprovalStoreManager,
    accountId: String,
) {
    val title = translate(Res.string.native_approve_biometric)
    val password = awaitConfirmationDialog(
        confirmationRouteFactory = factory,
        item = nativeHostPasswordItem(),
        icon = icon(Icons.Outlined.Shield),
        title = title,
        message = translate(Res.string.native_approve_enable_text),
    ) ?: return
    runCatchingUnlessCancelled {
        manager.enroll(accountId, password, context, title)
    }.onFailure {
        val reason = if (it is IncorrectApprovalPassword) {
            Res.string.error_incorrect_password
        } else {
            Res.string.native_approve_unavailable
        }
        message(ToastMessage(type = ToastMessage.Type.ERROR, title = translate(reason)))
    }
}

private suspend fun RememberStateFlowScope.disableProtection(
    factory: ConfirmationRouteFactory,
    manager: NativeApprovalStoreManager,
    accountId: String?,
) {
    val title = if (accountId == null) Res.string.native_approve_disable_all else Res.string.native_approve_disable
    val args = ConfirmationRoute.Args(
        icon = icon(Icons.Outlined.Shield),
        title = translate(title),
    )
    val response = awaitConfirmation(factory, args)
    if (response is ConfirmationResult.Confirm) manager.disable(accountId)
}
