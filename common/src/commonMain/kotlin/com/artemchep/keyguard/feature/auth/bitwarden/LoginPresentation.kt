package com.artemchep.keyguard.feature.auth.bitwarden

import com.artemchep.keyguard.feature.auth.common.TextCell
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.loading.LoadingTask
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.util.hasWatch
import com.artemchep.keyguard.provider.bitwarden.ServerEnv
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

internal fun RememberStateFlowScope.loginPresentation(
    args: BitwardenLoginRoute.Args,
    credentialsForm: LoginCredentialsForm,
    server: LoginServerForm,
    submission: LoginSubmission,
    ssoAvailable: Boolean,
    actionExecutor: LoadingTask,
): Flow<LoginState> {
    val inputs = combine(server.environment, credentialsForm.changes) { (region, env), _ ->
        Triple(credentialsForm.validate(env), region, env)
    }
    return combine(
        inputs,
        combine(
            server.items,
            server.regions,
            server.discovery,
        ) { a, b, c -> Triple(a, b, c) },
        actionExecutor.isExecutingFlow,
    ) { (credentials, region, environmentValue), (items, regionItems, serverDiscovery), taskIsExecuting ->
        val fields = credentialsForm.fields(credentials, args, taskIsExecuting)
        val showCustomEnv = region is BitwardenLoginRegion.Custom
        fun allowed(sso: Boolean) = getBitwardenLoginBlockedBy(
            validatedEmail = credentials.email,
            validatedPassword = credentials.password.takeUnless { sso },
            validatedClientSecret = credentials.clientSecret.takeUnless { sso },
            showCustomEnv = showCustomEnv,
            outputError = environmentValue == null,
            taskIsExecuting = taskIsExecuting,
        ) == null
        LoginState(
            effects = submission.effects,
            email = fields.email,
            password = fields.password,
            clientSecret = fields.clientSecret,
            showCustomEnv = showCustomEnv,
            regionItems = regionItems,
            items = items,
            isLoading = taskIsExecuting,
            serverDiscovery = serverDiscovery,
            isSsoAvailable = ssoAvailable,
            onSsoClick = { submission.sso(region) }.takeIf { ssoAvailable && allowed(sso = true) },
            onRegisterClick = registerAction(region),
            onLoginClick = { submission.login(region) }.takeIf { allowed(sso = false) },
        )
    }
}

private fun RememberStateFlowScope.registerAction(region: BitwardenLoginRegion): (() -> Unit)? {
    if (CurrentPlatform.hasWatch() || region !is BitwardenLoginRegion.Predefined) return null
    val url = when (region.region) {
        ServerEnv.Region.US -> "https://vault.bitwarden.com/#/register"
        ServerEnv.Region.EU -> "https://vault.bitwarden.eu/#/register"
    }
    return { navigate(NavigationIntent.NavigateToBrowser(url)) }
}

private class LoginFields(
    val email: TextFieldModel,
    val password: TextFieldModel,
    val clientSecret: TextFieldModel?,
)

private fun LoginCredentialsForm.fields(
    credentials: IdentityCredentials,
    args: BitwardenLoginRoute.Args,
    taskIsExecuting: Boolean,
): LoginFields {
    val emailField = TextFieldModel.of(
        cell = credentials.emailCell,
        handle = email,
        validated = credentials.email,
        onChange = email::onChange
            .takeUnless { !args.emailEditable || taskIsExecuting },
    )
    val passwordField = TextFieldModel.of(
        cell = credentials.passwordCell,
        handle = password,
        validated = credentials.password,
        onChange = password::onChange
            .takeUnless { !args.passwordEditable || taskIsExecuting },
    )
    val clientSecretField = credentials.clientSecret?.let {
        TextFieldModel.of(
            cell = credentials.clientSecretCell
                ?: TextCell(text = it.model),
            handle = clientSecret,
            validated = it,
            onChange = clientSecret::onChange
                .takeUnless { !args.clientSecretEditable || taskIsExecuting },
        )
    }
    return LoginFields(emailField, passwordField, clientSecretField)
}
