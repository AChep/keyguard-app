package com.artemchep.keyguard.feature.auth.bitwarden

import com.artemchep.keyguard.common.exception.ApiException
import com.artemchep.keyguard.common.io.effectTap
import com.artemchep.keyguard.common.io.handleErrorTap
import com.artemchep.keyguard.common.util.flow.EventFlow
import com.artemchep.keyguard.feature.auth.bitwarden.sso.BitwardenSsoRoute
import com.artemchep.keyguard.feature.auth.bitwarden.twofactor.BitwardenLoginTwofaRoute
import com.artemchep.keyguard.feature.auth.bitwarden.twofactor.BitwardenPasswordLoginContinuation
import com.artemchep.keyguard.feature.auth.common.Validated
import com.artemchep.keyguard.feature.editor.AccountSetupExitGuard
import com.artemchep.keyguard.feature.loading.LoadingTask
import com.artemchep.keyguard.platform.parcelize.LeParcelable
import com.artemchep.keyguard.platform.parcelize.LeParcelize
import com.artemchep.keyguard.provider.bitwarden.ServerEnv
import com.artemchep.keyguard.provider.bitwarden.usecase.internal.AddAccount
import com.artemchep.keyguard.provider.bitwarden.usecase.internal.RequestEmailTfa

@LeParcelize
data class IdentityRequestFingerprint(
    val email: String,
    val password: String,
    // env
    val baseUrl: String = "",
    val identityUrl: String = "",
) : LeParcelable {
    override fun toString() = "IdentityRequestFingerprint([redacted])"
}

internal enum class BitwardenLoginBlockedBy {
    EMAIL,
    PASSWORD,
    CLIENT_SECRET,
    CUSTOM_ENV,
    EXECUTING,
}

internal fun getBitwardenLoginBlockedBy(
    validatedEmail: Validated<String>,
    validatedPassword: Validated<String>?,
    validatedClientSecret: Validated<String>?,
    showCustomEnv: Boolean,
    outputError: Boolean,
    taskIsExecuting: Boolean,
): BitwardenLoginBlockedBy? = when {
    taskIsExecuting -> BitwardenLoginBlockedBy.EXECUTING
    validatedEmail is Validated.Failure -> BitwardenLoginBlockedBy.EMAIL
    validatedPassword is Validated.Failure -> BitwardenLoginBlockedBy.PASSWORD
    validatedClientSecret is Validated.Failure -> BitwardenLoginBlockedBy.CLIENT_SECRET
    showCustomEnv && outputError -> BitwardenLoginBlockedBy.CUSTOM_ENV
    else -> null
}

/** Both sign-in methods take a fresh snapshot at click time, including the selected region. */
internal class LoginSubmission(
    private val args: BitwardenLoginRoute.Args,
    private val credentials: LoginCredentialsForm,
    private val server: LoginServerForm,
    private val actionExecutor: LoadingTask,
    private val addAccount: AddAccount,
    private val requestEmailTfa: RequestEmailTfa,
    private val guard: AccountSetupExitGuard,
    certificate: LoginCertificate,
) {
    private val onSuccessFlow = EventFlow<Unit>()
    private val onErrorFlow = EventFlow<BitwardenLoginEvent.Error>()
    private val onSsoFlow = EventFlow<BitwardenSsoRoute.Args>()

    val effects = LoginState.SideEffect(
        filePickerIntentFlow = certificate.picker,
        onSuccessFlow = onSuccessFlow,
        onErrorFlow = onErrorFlow,
        onSsoFlow = onSsoFlow,
    )

    fun sso(region: BitwardenLoginRegion) {
        val request = BitwardenSsoRoute.Args(
            accountId = args.accountId,
            env = server.capture(region) ?: return,
            email = credentials.captureEmail() ?: return,
        )
        onSsoFlow.emit(request)
    }

    fun login(region: BitwardenLoginRegion) {
        val env = server.capture(region) ?: return
        val input = credentials.capture(env) ?: return
        val io = addAccount(args.accountId, env, null, input.clientSecret, input.email, input.password)
            .handleErrorTap { error ->
                if (error is ApiException) handleError(error, input, env)
            }
            .effectTap {
                guard.authenticated()
                onSuccessFlow.emit(Unit)
            }
        actionExecutor.execute(io)
    }

    private fun handleError(
        error: ApiException,
        input: LoginCredentials,
        env: ServerEnv,
    ) {
        when (val t = error.type) {
            is ApiException.Type.TwoFaRequired -> {
                val continuation = BitwardenPasswordLoginContinuation(
                    addAccount = addAccount,
                    requestEmailTfa = requestEmailTfa,
                    accountId = args.accountId,
                    env = env,
                    clientSecret = input.clientSecret,
                    email = input.email,
                    password = input.password,
                )
                val otpRequiredArgs = BitwardenLoginTwofaRoute.Args(
                    providers = t.providers,
                    email = input.email,
                    env = env,
                    continuation = continuation,
                )
                val event = BitwardenLoginEvent.Error.OtpRequired(otpRequiredArgs)
                onErrorFlow.emit(event)
            }

            is ApiException.Type.CaptchaRequired -> credentials.requireClientSecret(input, env)

            else -> credentials.password.setText("")
        }
    }
}
