package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.runtime.Composable
import arrow.core.Either
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken.Secret
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.awaitConfirmation
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeApproval
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeApprovalStoreManager
import com.artemchep.keyguard.provider.nativeaccount.keys.NativePromptResult
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeSigningAction
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.error_incorrect_password
import com.artemchep.keyguard.res.native_access_change_action
import com.artemchep.keyguard.res.native_approve_unavailable
import com.artemchep.keyguard.res.native_password_finishing
import com.artemchep.keyguard.res.native_password_repair
import com.artemchep.keyguard.res.native_revoke_title
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Ends the change that runs where its screen has closed: its next dialog would show over another
 * screen. A screen closes in one go on the main thread, and its dialogs, closed before it, answer
 * from there: so this looks from there too.
 */
internal suspend fun RememberStateFlowScope.ensureScreenOpen() = withContext(Dispatchers.Main) {
    screenScope.ensureActive()
}

/**
 * Request one approval for the already reviewed action. No form values travel through this dialog.
 * The system prompt shows the title and the [subtitle], the password dialog the [message] too.
 */
@Suppress("LongParameterList", "ReturnCount")
internal suspend fun RememberStateFlowScope.requestNativeApproval(
    accountId: String,
    manager: NativeApprovalStoreManager?,
    factory: ConfirmationRouteFactory,
    title: String,
    action: NativeSigningAction,
    icon: @Composable () -> Unit,
    subtitle: String? = null,
    message: String? = null,
    passwordError: String? = null,
    confirmLabel: String? = null,
): NativeApproval? {
    val state = manager?.status(accountId)
    if (blockedByProtection(state)) return null
    var unavailable: String? = null
    val allowDevice = action !is NativeSigningAction.Rename && passwordError == null
    if (allowDevice && state?.enabled == true && manager.available) {
        val result = runCatchingUnlessCancelled {
            manager.authorize(accountId, context, title, action, subtitle)
        }.getOrElse {
            unavailable = translate(Res.string.native_approve_unavailable)
            NativePromptResult.UsePassword
        }
        when (result) {
            is NativePromptResult.Approved -> return result.value
            NativePromptResult.Cancelled -> return null
            NativePromptResult.UsePassword -> Unit
        }
    }

    val args = ConfirmationRoute.Args(
        title = title,
        icon = icon,
        subtitle = subtitle,
        message = listOfNotNull(unavailable, message).joinToString("\n\n").ifEmpty { null },
        confirmLabel = confirmLabel,
        items = listOf(nativeHostPasswordItem().copy(initialError = passwordError)),
    )
    val dialog = nativeActionDialog(action, args)
    val result = awaitConfirmation(factory, dialog) as? ConfirmationResult.Confirm ?: return null
    return (result.data[NATIVE_HOST_PASSWORD_KEY] as? String)?.let(NativeApproval::Password)
}

/** Keep both names in the scrollable body of the review and password dialogs, above the form. */
internal suspend fun RememberStateFlowScope.nativeActionDialog(
    action: NativeSigningAction,
    args: ConfirmationRoute.Args,
): ConfirmationRoute.Args = when (action) {
    is NativeSigningAction.Rename -> args.copy(subtitle = null, message = args.subtitle)

    is NativeSigningAction.Access -> {
        val title = if (action.change.level == null) {
            Res.string.native_revoke_title
        } else {
            Res.string.native_access_change_action
        }
        args.copy(
            title = translate(title),
            message = listOfNotNull(args.title, args.message).joinToString("\n\n"),
        )
    }

    else -> args
}

private suspend fun RememberStateFlowScope.blockedByProtection(state: NativeApprovalStoreManager.Status?): Boolean {
    val blocked = when {
        state?.pending == true -> Res.string.native_password_finishing
        state != null && Secret.SigningSeed in state.repair -> Res.string.native_password_repair
        else -> return false
    }
    message(ToastMessage(type = ToastMessage.Type.ERROR, title = translate(blocked)))
    return true
}

/** Retry only the password step, keeping the same reviewed action and plan. */
@Suppress("LongParameterList")
internal suspend fun RememberStateFlowScope.runNativeChange(
    accountId: String,
    manager: NativeApprovalStoreManager?,
    factory: ConfirmationRouteFactory,
    title: String,
    action: NativeSigningAction,
    icon: @Composable () -> Unit,
    subtitle: String? = null,
    run: (NativeApproval) -> IO<NativeHostAnswer>,
): Either<Throwable, NativeHostAnswer>? {
    var error: String? = null
    while (true) {
        ensureScreenOpen()
        val approval = requestNativeApproval(
            accountId,
            manager,
            factory,
            title,
            action,
            icon,
            subtitle,
            passwordError = error,
        ) ?: return null
        val answer = run(approval).attempt().bind()
        if (answer.getOrNull() != NativeHostAnswer.WrongPassword) return answer
        error = translate(Res.string.error_incorrect_password)
    }
}
