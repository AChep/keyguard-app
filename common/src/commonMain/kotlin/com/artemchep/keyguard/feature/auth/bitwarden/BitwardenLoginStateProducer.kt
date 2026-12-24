package com.artemchep.keyguard.feature.auth.bitwarden

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.usecase.CipherUnsecureUrlCheck
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.editor.AccountSetupExitGuard
import com.artemchep.keyguard.feature.editor.DraftFieldScope
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.util.hasBrowser
import com.artemchep.keyguard.provider.bitwarden.transport.MutualTlsService
import com.artemchep.keyguard.provider.bitwarden.transport.MutualTlsSystemStore
import com.artemchep.keyguard.provider.bitwarden.usecase.DiscoverBitwardenServer
import com.artemchep.keyguard.provider.bitwarden.usecase.internal.AddAccount
import com.artemchep.keyguard.provider.bitwarden.usecase.internal.RequestEmailTfa
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.koin.compose.currentKoinScope

private const val DEFAULT_SCREEN_KEY = "bitwardenlogin"

@Composable
fun produceBitwardenLoginScreenState(
    args: BitwardenLoginRoute.Args,
    screenKey: String = DEFAULT_SCREEN_KEY,
): Loadable<LoginState> = with(currentKoinScope()) {
    produceBitwardenLoginScreenState(
        addAccount = get(),
        requestEmailTfa = get(),
        isSsoAvailable = true,
        cipherUnsecureUrlCheck = get(),
        dateFormatter = get(),
        fileService = get(),
        mutualTlsService = get(),
        confirmationRouteFactory = get(),
        discoverBitwardenServer = get(),
        args = args,
        screenKey = screenKey,
        // Bound only on some platforms. Resolve once: Koin reports a missing binding by throwing.
        mutualTlsSystemStore = remember(this) { getOrNull<MutualTlsSystemStore>() },
    )
}

@OptIn(ExperimentalCoroutinesApi::class)
@Composable
fun produceBitwardenLoginScreenState(
    addAccount: AddAccount,
    requestEmailTfa: RequestEmailTfa,
    isSsoAvailable: Boolean,
    cipherUnsecureUrlCheck: CipherUnsecureUrlCheck,
    dateFormatter: DateFormatter,
    fileService: FileService,
    mutualTlsService: MutualTlsService,
    confirmationRouteFactory: ConfirmationRouteFactory,
    discoverBitwardenServer: DiscoverBitwardenServer,
    args: BitwardenLoginRoute.Args,
    screenKey: String = DEFAULT_SCREEN_KEY,
    /** `null` hides the option to choose a certificate of the system. */
    mutualTlsSystemStore: MutualTlsSystemStore?,
): Loadable<LoginState> = produceScreenState(
    initial = Loadable.Loading,
    key = screenKey,
    args = arrayOf(
        addAccount,
        requestEmailTfa,
        args,
        screenKey,
    ),
) {
    bitwardenLoginStateProducer(
        addAccount = addAccount,
        requestEmailTfa = requestEmailTfa,
        isSsoAvailable = isSsoAvailable,
        cipherUnsecureUrlCheck = cipherUnsecureUrlCheck,
        dateFormatter = dateFormatter,
        fileService = fileService,
        mutualTlsService = mutualTlsService,
        confirmationRouteFactory = confirmationRouteFactory,
        discoverBitwardenServer = discoverBitwardenServer,
        args = args,
        mutualTlsSystemStore = mutualTlsSystemStore,
    )
}

suspend fun RememberStateFlowScope.bitwardenLoginStateProducer(
    addAccount: AddAccount,
    requestEmailTfa: RequestEmailTfa,
    /** `false` when this flow cannot add an account with SSO. */
    isSsoAvailable: Boolean,
    cipherUnsecureUrlCheck: CipherUnsecureUrlCheck,
    dateFormatter: DateFormatter,
    fileService: FileService,
    mutualTlsService: MutualTlsService,
    confirmationRouteFactory: ConfirmationRouteFactory,
    discoverBitwardenServer: DiscoverBitwardenServer,
    args: BitwardenLoginRoute.Args,
    /** `null` hides the option to choose a certificate of the system. */
    mutualTlsSystemStore: MutualTlsSystemStore? = null,
): Flow<Loadable<LoginState>> = with(
    DraftFieldScope(
        parent = this,
        screenScope = screenScope,
        shared = setOf(LoginCredentialsForm.CHALLENGE),
        prefix = "",
    ),
) {
    val actionExecutor = screenExecutor()
    val envReadOnlyFlow = actionExecutor.isExecutingFlow
        .map { executing ->
            executing || !args.envEditable
        }
        .distinctUntilChanged()
    val certificate = loginCertificate(
        initial = args.env.mutualTls,
        envReadOnlyFlow = envReadOnlyFlow,
        dateFormatter = dateFormatter,
        fileService = fileService,
        mutualTlsService = mutualTlsService,
        mutualTlsSystemStore = mutualTlsSystemStore,
        confirmationRouteFactory = confirmationRouteFactory,
    )
    val guard = AccountSetupExitGuard(this) {
        val edited = edits().keys
        certificate.current.value != args.env.mutualTls || edited.any { key ->
            args.accountId == null || key != LoginCredentialsForm.PASSWORD
        }
    }

    val credentialsForm = LoginCredentialsForm(this, args)
    val server = loginServerForm(
        args = args,
        emailHandle = credentialsForm.email,
        certificate = certificate,
        envReadOnlyFlow = envReadOnlyFlow,
        actionExecutor = actionExecutor,
        discoverBitwardenServer = discoverBitwardenServer,
        cipherUnsecureUrlCheck = cipherUnsecureUrlCheck,
        confirmationRouteFactory = confirmationRouteFactory,
    )
    val submission = LoginSubmission(
        args, credentialsForm, server, actionExecutor, addAccount, requestEmailTfa, guard, certificate,
    )
    val editor = combine(changes, guard.question, certificate.current) { _, _, _ -> guard.state() }
    loginPresentation(
        args, credentialsForm, server, submission, isSsoAvailable && CurrentPlatform.hasBrowser(), actionExecutor,
    ).combine(editor) { state, exit ->
        Loadable.Ok(state.copy(editor = exit, onAuthenticated = guard::authenticated))
    }
}
