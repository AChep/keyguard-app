package com.artemchep.keyguard.feature.auth.bitwarden

import com.artemchep.keyguard.common.service.http.proxy.NetworkProxyDnsLookupException
import com.artemchep.keyguard.feature.auth.certificate.chooseSystemClientCertificate
import com.artemchep.keyguard.feature.auth.certificate.importClientCertificate
import com.artemchep.keyguard.provider.bitwarden.isCustom
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import arrow.core.partially1
import arrow.core.partially2
import arrow.core.widen
import com.artemchep.keyguard.Emails
import com.artemchep.keyguard.common.exception.ApiException
import com.artemchep.keyguard.common.io.effectMap
import com.artemchep.keyguard.common.io.throwIfFatalOrCancellation
import com.artemchep.keyguard.common.io.effectTap
import com.artemchep.keyguard.common.io.handleError
import com.artemchep.keyguard.common.io.handleErrorTap
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.usecase.CipherUnsecureUrlCheck
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.util.flow.EventFlow
import com.artemchep.keyguard.common.util.flow.combineToList
import com.artemchep.keyguard.common.util.flow.persistingStateIn
import com.artemchep.keyguard.common.util.newChildScope
import com.artemchep.keyguard.common.util.normalizeServerUrl
import com.artemchep.keyguard.feature.auth.bitwarden.sso.BitwardenSsoRoute
import com.artemchep.keyguard.feature.auth.bitwarden.twofactor.BitwardenLoginTwofaRoute
import com.artemchep.keyguard.feature.auth.bitwarden.twofactor.BitwardenPasswordLoginContinuation
import com.artemchep.keyguard.feature.auth.common.TextCell
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.auth.common.Validated
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.auth.common.util.REGEX_US_ASCII
import com.artemchep.keyguard.feature.auth.common.util.ValidationUrl
import com.artemchep.keyguard.feature.auth.common.util.extractEmailDomainOrNull
import com.artemchep.keyguard.feature.auth.common.util.format
import com.artemchep.keyguard.feature.auth.common.util.validateUrl
import com.artemchep.keyguard.feature.auth.common.util.validatedEmail
import com.artemchep.keyguard.feature.auth.common.util.validatedPassword
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.createConfirmationDialogIntent
import com.artemchep.keyguard.feature.filepicker.FilePickerIntent
import com.artemchep.keyguard.feature.filepicker.FilePickerResult
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.LeSerializable
import com.artemchep.keyguard.platform.parcelize.LeParcelable
import com.artemchep.keyguard.platform.parcelize.LeParcelize
import com.artemchep.keyguard.platform.util.hasBrowser
import com.artemchep.keyguard.platform.util.hasWatch
import com.artemchep.keyguard.provider.bitwarden.ServerEnv
import com.artemchep.keyguard.provider.bitwarden.ServerHeader
import com.artemchep.keyguard.provider.bitwarden.api.builder.buildHost
import com.artemchep.keyguard.provider.bitwarden.model.ServerDiscoveryCandidate
import com.artemchep.keyguard.provider.bitwarden.transport.MutualTlsCertificateMetadata
import com.artemchep.keyguard.provider.bitwarden.transport.MutualTlsService
import com.artemchep.keyguard.provider.bitwarden.transport.MutualTlsSystemStore
import com.artemchep.keyguard.provider.bitwarden.transport.describeFlow
import com.artemchep.keyguard.provider.bitwarden.usecase.DiscoverBitwardenServer
import com.artemchep.keyguard.provider.bitwarden.usecase.internal.AddAccount
import com.artemchep.keyguard.provider.bitwarden.usecase.internal.RequestEmailTfa
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.icons.icon
import kotlin.uuid.Uuid
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.koin.compose.currentKoinScope

private const val TAG = "login"

private const val KEY_EMAIL = "$TAG.email"
private const val KEY_PASSWORD = "$TAG.password"
private const val KEY_REGION = "$TAG.region"

private const val KEY_CLIENT_SECRET = "$TAG.client_secret"

private const val KEY_FAILED_IDENTITY_REQUEST_FINGERPRINT =
    "$TAG.failed_identity_request_fingerprint"

private const val KEY_SERVER_REGION_SECTION = "$TAG.server.region.section"
private const val KEY_SERVER_REGION = "$TAG.server.region"

private const val KEY_SERVER_BASE_SECTION = "$TAG.server.base.section"
private const val KEY_SERVER_BASE_URL = "$TAG.server.base.url"
private const val KEY_SERVER_BASE_URL_DESCRIPTION = "$TAG.server.base.description"

private const val KEY_SERVER_CUSTOM_SECTION = "$TAG.server.custom.section"
private const val KEY_SERVER_CUSTOM_WEB_VAULT_URL = "$TAG.server.custom.web_vault_url"
private const val KEY_SERVER_CUSTOM_API_URL = "$TAG.server.custom.api_url"
private const val KEY_SERVER_CUSTOM_IDENTITY_URL = "$TAG.server.custom.identity_url"
private const val KEY_SERVER_CUSTOM_ICONS_URL = "$TAG.server.custom.icons_url"
private const val KEY_SERVER_CUSTOM_DESCRIPTION = "$TAG.server.custom.description"
private const val DEFAULT_SCREEN_KEY = "bitwardenlogin"

private const val KEY_SERVER_CUSTOM_NOTIFICATIONS_URL =
    "$TAG.server.custom.notifications_url"
private const val KEY_SERVER_CUSTOM_MTLS_SECTION = "$TAG.server.custom.mtls.section"
private const val KEY_SERVER_CUSTOM_MTLS = "$TAG.server.custom.mtls"
private const val KEY_SERVER_CUSTOM_MTLS_NOTE = "$TAG.server.custom.mtls.note"

@LeParcelize
data class IdentityRequestFingerprint(
    val email: String,
    val password: String,
    // env
    val baseUrl: String = "",
    val identityUrl: String = "",
) : LeParcelable

private data class IdentityCredentials(
    val email: Validated<String>,
    val password: Validated<String>,
    val clientSecret: Validated<String>?,
    val emailCell: TextCell,
    val passwordCell: TextCell,
    val clientSecretCell: TextCell?,
)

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

private inline val defaultEmail get() = ""

private inline val defaultPassword get() = ""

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

@OptIn(ExperimentalCoroutinesApi::class)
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
): Flow<Loadable<LoginState>> {
    val onSuccessFlow = EventFlow<Unit>()
    val onErrorFlow = EventFlow<BitwardenLoginEvent.Error>()
    val filePickerIntentFlow = EventFlow<FilePickerIntent<*>>()
    val onSsoFlow = EventFlow<BitwardenSsoRoute.Args>()

    val actionExecutor = screenExecutor()
    val mutualTlsSink = MutableStateFlow(args.env.mutualTls)

    data class MutualTlsUiState(
        val certificate: ServerEnv.MutualTls?,
        val certificateMetadata: LoginStateItem.MutualTls.CertificateMetadata?,
    )

    var mutualTlsImportJob: Job? = null

    fun clearMutualTlsImportState() {
        mutualTlsImportJob?.cancel()
        mutualTlsSink.value = null
    }

    suspend fun MutualTlsCertificateMetadata.toLoginMetadata() =
        LoginStateItem.MutualTls.CertificateMetadata(
            displayName = displayName,
            issuerText = translate(Res.string.client_certificate_issuer, issuerName),
            expiresText = translate(
                Res.string.client_certificate_expires,
                dateFormatter.formatDate(expiresAt),
            ),
        )

    fun importMutualTlsFile(info: FilePickerResult) {
        mutualTlsImportJob?.cancel()
        mutualTlsImportJob = screenScope.launch {
            val result = importClientCertificate(
                info = info,
                fileService = fileService,
                mutualTlsService = mutualTlsService,
                confirmationRouteFactory = confirmationRouteFactory,
            ) ?: return@launch
            mutualTlsSink.value = result.imported
            message(
                ToastMessage(
                    type = ToastMessage.Type.SUCCESS,
                    title = translate(Res.string.addaccount_mutual_tls_status_imported),
                    text = result.metadata.displayName,
                ),
            )
        }
    }

    fun onMutualTlsImport() {
        val intent = FilePickerIntent.OpenDocument(
            mimeTypes = FilePickerIntent.mimeTypesPkcs12,
            readUriPermission = false,
        ) { info ->
            if (info != null) importMutualTlsFile(info)
        }
        filePickerIntentFlow.emit(intent)
    }

    val onMutualTlsChooseSystem: (() -> Unit)? = mutualTlsSystemStore?.let { store ->
        // lambda
        {
            mutualTlsImportJob?.cancel()
            mutualTlsImportJob = screenScope.launch {
                chooseSystemClientCertificate(store, mutualTlsSink.value)
                    ?.let { mutualTlsSink.value = it }
            }
        }
    }

    // SSO signs in with a web-site.
    val ssoAvailable = isSsoAvailable && CurrentPlatform.hasBrowser()

    // email

    val emailHandle = textFieldHandle(
        key = KEY_EMAIL,
        initial = args.email // fallback to default email
            ?: defaultEmail,
    )

    // password

    val passwordHandle = textFieldHandle(
        key = KEY_PASSWORD,
        initial = args.password // fallback to default password
            ?: defaultPassword,
    )

    // client secret

    val clientSecretHandle = textFieldHandle(
        key = KEY_CLIENT_SECRET,
        initial = args.clientSecret // fallback to default client secret
            ?: "",
    )

    val failedIdentityRequestFingerprintSink =
        mutablePersistedFlow<IdentityRequestFingerprint?>(KEY_FAILED_IDENTITY_REQUEST_FINGERPRINT) {
            null
        }

    // region

    val regionDefault = if (args.env.isCustom()) {
        BitwardenLoginRegion.Custom
    } else {
        BitwardenLoginRegion.Predefined(args.env.region)
    }
    val regionSink = mutablePersistedFlow(KEY_REGION) { regionDefault.key }
    val regionFlow = regionSink
        .map { regionName ->
            BitwardenLoginRegion.ofOrNull(regionName)
                ?: regionDefault
        }

    val regionItemsRaw = if (args.envEditable) {
        BitwardenLoginRegion.values
            .asSequence()
            .map { region ->
                BitwardenLoginRegionItem(
                    key = region.key,
                    title = region.title.wrap(),
                    checked = false,
                    onClick = {
                        regionSink.value = region.key
                    },
                )
            }
            .toPersistentList()
    } else {
        persistentListOf()
    }

    val regionItemsFlow = regionFlow
        .map { region ->
            regionItemsRaw
                .map { regionItem ->
                    val checked = regionItem.key == region.key
                    regionItem.copy(checked = checked)
                }
                .toImmutableList()
        }

    //
    //
    //

    val envReadOnlyFlow = actionExecutor.isExecutingFlow
        .map { executing ->
            executing || !args.envEditable
        }
        .distinctUntilChanged()

    suspend fun createEnvUrlItem(
        key: String,
        label: String,
        initialValue: () -> String,
        populator: CreateRequest.(String) -> CreateRequest,
    ) = run {
        val textHandle = textFieldHandle(
            key = "$key.text",
            initial = initialValue(),
        )
        val textFlow = textHandle.sink
            .map { cell ->
                val text = cell.text
                val url = normalizeServerUrl(text)
                val validationUrl = validateUrl(
                    url = url,
                    allowBlank = true,
                )
                val badge = run {
                    val isUnsecure =
                        validationUrl == ValidationUrl.OK && cipherUnsecureUrlCheck(url)
                    if (isUnsecure) {
                        return@run TextFieldModel.Vl(
                            type = TextFieldModel.Vl.Type.WARNING,
                            text = translate(Res.string.uri_unsecure),
                        )
                    }

                    null
                }

                TextFieldModel(
                    text = text,
                    textRevision = cell.revision,
                    error = validationUrl.format(this),
                    vl = badge,
                    id = textHandle.id,
                    onChange = textHandle::onChange,
                    onSetText = textHandle::setText,
                )
            }
            .readOnly(envReadOnlyFlow)

        LoginStateItem.Url(
            id = key,
            state = LocalStateItem(
                flow = textFlow
                    .map { textField ->
                        LoginStateItem.Url.State(
                            label = label,
                            text = textField,
                        )
                    }
                    .persistingStateIn(screenScope, SharingStarted.Lazily),
                populator = { state ->
                    val error = state.text.error != null
                    if (error) {
                        return@LocalStateItem copy(error = true)
                    }

                    val value = state.text.text
                    populator(value)
                },
            ),
        )
    }

    val envServerBaseUrlItem =
        createEnvUrlItem(
            key = KEY_SERVER_BASE_URL,
            label = translate(Res.string.addaccount_base_env_server_url_label),
            initialValue = { args.env.baseUrl },
        ) { copy(baseUrl = it) }
    val envServerCustomIdentityUrlItem =
        createEnvUrlItem(
            key = KEY_SERVER_CUSTOM_IDENTITY_URL,
            label = translate(Res.string.addaccount_custom_env_identity_url_label),
            initialValue = { args.env.identityUrl },
        ) { copy(identityUrl = it) }

    val envServerCustomNotificationsUrlItem =
        createEnvUrlItem(
            key = KEY_SERVER_CUSTOM_NOTIFICATIONS_URL,
            label = translate(Res.string.addaccount_custom_env_notifications_url_label),
            initialValue = { args.env.notificationsUrl },
        ) { copy(notificationsUrl = it) }

    val mutualTlsUiStateFlow = mutualTlsSink
        .flatMapLatest { certificate ->
            mutualTlsService.describeFlow(certificate)
                .map { metadata ->
                    MutualTlsUiState(
                        certificate = certificate,
                        certificateMetadata = metadata?.toLoginMetadata(),
                    )
                }
                .catch { e ->
                    e.throwIfFatalOrCancellation()
                    emit(MutualTlsUiState(certificate = certificate, certificateMetadata = null))
                }
        }
        .distinctUntilChanged()

    val mutualTlsItem = LoginStateItem.MutualTls(
        id = KEY_SERVER_CUSTOM_MTLS,
        state = LocalStateItem(
            flow = combine(
                mutualTlsUiStateFlow,
                envReadOnlyFlow,
            ) { importState, readOnly ->
                val exists = importState.certificate != null
                val canImport = !readOnly && !CurrentPlatform.hasWatch()
                LoginStateItem.MutualTls.State(
                    certificateMetadata = importState.certificateMetadata,
                    certificate = importState.certificate,
                    onPickFile = ::onMutualTlsImport
                        .takeIf { canImport },
                    onFileDrop = ::importMutualTlsFile
                        .takeIf { canImport },
                    systemStore = onMutualTlsChooseSystem != null,
                    onChooseSystem = onMutualTlsChooseSystem
                        .takeIf { canImport },
                    onClearFile = if (readOnly || !exists) {
                        null
                    } else {
                        // lambda
                        {
                            clearMutualTlsImportState()
                        }
                    },
                )
            }
                .persistingStateIn(screenScope, SharingStarted.Lazily),
            populator = { state ->
                val selfHosted = region is BitwardenLoginRegion.Custom
                if (!selfHosted) {
                    // Do nothing
                    return@LocalStateItem this
                }

                val certificate = state.certificate
                    // Do nothing
                    ?: return@LocalStateItem this

                // If the mTLS certificate is added, but we can not read its metadata
                // then treat is as an error.
                if (state.certificateMetadata == null) {
                    return@LocalStateItem copy(
                        error = true,
                        mutualTls = null,
                    )
                }
                copy(mutualTls = certificate)
            },
        ),
    )

    val envServerItems = listOf(
        // general
        envServerBaseUrlItem,
        LoginStateItem.Label(
            id = KEY_SERVER_BASE_URL_DESCRIPTION,
            text = translate(Res.string.addaccount_base_env_note),
        ),
        // custom
        LoginStateItem.Section(
            id = KEY_SERVER_CUSTOM_SECTION,
            text = translate(Res.string.addaccount_custom_env_section),
        ),
        createEnvUrlItem(
            key = KEY_SERVER_CUSTOM_WEB_VAULT_URL,
            label = translate(Res.string.addaccount_custom_env_web_vault_url_label),
            initialValue = { args.env.webVaultUrl },
        ) { copy(webVaultUrl = it) },
        createEnvUrlItem(
            key = KEY_SERVER_CUSTOM_API_URL,
            label = translate(Res.string.addaccount_custom_env_api_url_label),
            initialValue = { args.env.apiUrl },
        ) { copy(apiUrl = it) },
        envServerCustomIdentityUrlItem,
        createEnvUrlItem(
            key = KEY_SERVER_CUSTOM_ICONS_URL,
            label = translate(Res.string.addaccount_custom_env_icons_url_label),
            initialValue = { args.env.iconsUrl },
        ) { copy(iconsUrl = it) },
        envServerCustomNotificationsUrlItem,
        LoginStateItem.Label(
            id = KEY_SERVER_CUSTOM_DESCRIPTION,
            text = translate(Res.string.addaccount_custom_env_note),
        ),
        LoginStateItem.Section(KEY_SERVER_CUSTOM_MTLS_SECTION, translate(Res.string.addaccount_mutual_tls_section)),
        mutualTlsItem,
        LoginStateItem.Label(KEY_SERVER_CUSTOM_MTLS_NOTE, translate(Res.string.addaccount_mutual_tls_note)),
    )

    // server discovery

    suspend fun applyDiscoveredServer(
        domain: String,
        candidate: ServerDiscoveryCandidate,
    ) {
        // Discovery sets either the base URL of a custom server or
        // the region of an official one.
        val env = candidate.env
        val address = if (env.baseUrl.isBlank()) {
            regionSink.value = BitwardenLoginRegion.Predefined(env.region).key
            env.buildHost()
        } else {
            regionSink.value = BitwardenLoginRegion.Custom.key
            val baseUrlField = envServerBaseUrlItem.state.flow.value.text
            val sameBaseUrl = normalizeServerUrl(baseUrlField.text.trim())
                .trimEnd('/')
                .equals(env.baseUrl.trimEnd('/'), ignoreCase = true)
            if (!sameBaseUrl) {
                baseUrlField.onSetText?.invoke(env.baseUrl)
                // The custom endpoints belong to the
                // previously typed server.
                envServerItems
                    .filterIsInstance<LoginStateItem.Url>()
                    .filter { it !== envServerBaseUrlItem }
                    .forEach { item ->
                        item.state.flow.value.text.onSetText?.invoke("")
                    }
            }
            env.baseUrl
                .removePrefix("https://")
                .trimEnd('/')
        }
        // DNS answers are not authenticated, so a server outside
        // of the email's domain needs the user's attention.
        val warning = if (candidate.sameDomain) {
            null
        } else {
            translate(Res.string.addaccount_server_discovery_other_domain_warning, domain)
        }
        val msg = ToastMessage(
            title = translate(Res.string.addaccount_server_discovery_found, address),
            text = warning,
            type = ToastMessage.Type.SUCCESS,
        )
        message(msg)
    }

    val serverDiscoveryFlow: Flow<LoginServerDiscovery?> = if (args.envEditable) {
        val isLookingUpSink = MutableStateFlow(false)

        fun lookup(domain: String) {
            val io = discoverBitwardenServer(domain)
                .effectMap { candidates ->
                    val candidate = candidates.firstOrNull()
                    if (candidate != null) {
                        applyDiscoveredServer(domain, candidate)
                        return@effectMap
                    }

                    val msg = ToastMessage(
                        title = translate(Res.string.addaccount_server_discovery_not_found, domain),
                        type = ToastMessage.Type.INFO,
                    )
                    message(msg)
                }
                .handleError { e ->
                    val title = if (e is NetworkProxyDnsLookupException) {
                        translate(Res.string.addaccount_server_discovery_unavailable_network_proxy)
                    } else {
                        translate(Res.string.addaccount_server_discovery_failed, domain)
                    }
                    val msg = ToastMessage(
                        title = title,
                        type = ToastMessage.Type.ERROR,
                    )
                    message(msg)
                }
            // The executor keeps the form read-only while
            // the lookup runs.
            isLookingUpSink.value = true
            actionExecutor.execute(io) {
                isLookingUpSink.value = false
            }
        }

        // Users of a public email provider can not publish
        // a record there, so there is nothing to look up.
        val domainFlow = emailHandle.sink
            .map { cell ->
                extractEmailDomainOrNull(cell.text)
                    ?.takeUnless { it in Emails }
            }
            .distinctUntilChanged()
        combine(
            domainFlow,
            isLookingUpSink,
            envReadOnlyFlow,
        ) { domain, isLoading, readOnly ->
            domain ?: return@combine null
            LoginServerDiscovery(
                isLoading = isLoading,
                onClick = { lookup(domain) }
                    .takeUnless { readOnly },
            )
        }
    } else {
        flowOf(null)
    }

    val clientSecretRequiredFlow = failedIdentityRequestFingerprintSink
        .flatMapLatest { identityOrNull ->
            // If we don't have a failed request, then do not
            // require a user to fill in the client secret.
            identityOrNull ?: return@flatMapLatest flowOf(false)

            data class IdentityServerData(
                val baseServerUrl: String? = null,
                val identityServerUrl: String? = null,
            )

            // If the identity server is not specified then it is
            // derived from the base server.
            fun of(
                baseServerUrl: String,
                identityServerUrl: String,
            ): IdentityServerData {
                if (identityServerUrl.isNotBlank()) {
                    return IdentityServerData(identityServerUrl = identityServerUrl)
                }
                return IdentityServerData(baseServerUrl = baseServerUrl)
            }

            val identityData = of(
                baseServerUrl = identityOrNull.baseUrl,
                identityServerUrl = identityOrNull.identityUrl,
            )
            val dataFlow = combine(
                envServerBaseUrlItem.state.flow.map { normalizeServerUrl(it.text.text) },
                envServerCustomIdentityUrlItem.state.flow.map { normalizeServerUrl(it.text.text) },
            ) { baseServerUrl, identityServerUrl ->
                of(
                    baseServerUrl = baseServerUrl,
                    identityServerUrl = identityServerUrl,
                )
            }
            combine(
                emailHandle.sink.map { it.text },
                passwordHandle.sink.map { it.text },
                dataFlow,
            ) { email, password, data ->
                identityOrNull.email == email &&
                        identityOrNull.password == password &&
                        identityData == data
            }
        }
        .shareIn(screenScope, SharingStarted.WhileSubscribed(), replay = 1)

    val clientCredentialFlow = combine(
        emailHandle.sink.map { cell -> cell to validatedEmail(cell.text) },
        passwordHandle.sink.map { cell -> cell to validatedPassword(cell.text) },
        // Hide client secret field if it is
        // not required.
        combine(
            clientSecretHandle.sink,
            clientSecretRequiredFlow,
        ) { cell, required ->
            val error = translate(Res.string.error_must_not_be_blank)
                .takeIf { required && cell.text.isBlank() }
            val clientSecret = if (error != null) {
                Validated.Failure(cell.text, error)
            } else {
                Validated.Success(cell.text)
            }
            (cell to clientSecret).takeIf { required }
        },
    ) {
            email,
            password,
            clientSecret,
        ->
        IdentityCredentials(
            email = email.second,
            password = password.second,
            clientSecret = clientSecret?.second,
            emailCell = email.first,
            passwordCell = password.first,
            clientSecretCell = clientSecret?.first,
        )
    }.shareIn(screenScope, SharingStarted.WhileSubscribed(), replay = 1)

    val envHeadersFactories = run {
        val headerFactory = AddStateItemFieldFactory(
            readOnlyFlow = envReadOnlyFlow,
        )
        listOf(
            headerFactory,
        )
    }
    val envHeadersTypesFlow = flowOf(
        listOf(
            Foo2Type(
                type = "header",
                name = translate(Res.string.addaccount_http_header_type),
            ),
        ),
    )
    val envHeadersFlow = foo3(
        scope = "header",
        initial = args.env.headers,
        initialType = { "header" },
        confirmationRouteFactory = confirmationRouteFactory,
        factories = envHeadersFactories,
        afterList = {
            val header = LoginStateItem.Section(
                id = "header.section",
                text = translate(Res.string.addaccount_http_header_section),
            )
            add(0, header)
        },
        extra = {
            typeBasedAddItem(
                scope = "header",
                addText = translate(Res.string.addaccount_http_header_add_more_button),
                typesFlow = envHeadersTypesFlow,
            ).map { items ->
                val info = LoginStateItem.Label(
                    id = "header.info",
                    text = translate(Res.string.addaccount_http_header_note),
                )
                items + info
            }
        },
    )

    fun stetify(flow: Flow<List<LoginStateItem>>) = flow
        .map { items ->
            items
                .mapNotNull { item ->
                    val stateHolder = item as? LoginStateItem.HasState<Any?>
                        ?: return@mapNotNull null

                    val state = stateHolder.state
                    state
                        .flow
                        .map { v ->
                            state.populator
                                .partially2(v)
                        }
                }
        }

    val outputFlow = combine(
        // Field populators need the region before deciding whether to include
        // custom-server settings, such as the client certificate.
        regionSink
            .map { region ->
                val transform = fun(oldState: CreateRequest): CreateRequest {
                    return oldState.copy(
                        region = BitwardenLoginRegion.ofOrNull(region),
                    )
                }
                listOf(flowOf(transform))
            },
        stetify(envHeadersFlow),
        stetify(flowOf(envServerItems)),
    ) { arr ->
        arr.toList().flatten()
    }
        .flatMapLatest { it.combineToList() }
        .map { populators ->
            populators.fold(
                initial = CreateRequest(),
            ) { state, transform ->
                // If the model already has an error, then we can not
                // use it and to save processing power we can abort
                // populating it.
                if (state.error) state else transform(state)
            }
        }
        .distinctUntilChanged()

    return combine(
        clientCredentialFlow,
        regionFlow.map { it is BitwardenLoginRegion.Custom }.distinctUntilChanged(),
        outputFlow,
        combine(
            envHeadersFlow,
            regionItemsFlow,
            serverDiscoveryFlow,
        ) { a, b, c -> Triple(a, b, c) },
        actionExecutor.isExecutingFlow,
    ) { credentials, showCustomEnv, output, (items, regionItems, serverDiscovery), taskIsExecuting ->
        val (validatedEmail, validatedPassword, clientSecret) = credentials
        val blockedBy = getBitwardenLoginBlockedBy(
            validatedEmail = validatedEmail,
            validatedPassword = validatedPassword,
            validatedClientSecret = clientSecret,
            showCustomEnv = showCustomEnv,
            outputError = output.error,
            taskIsExecuting = taskIsExecuting,
        )
        val canLogin = blockedBy == null

        val onRegister = run {
            val registerUrl = when (val region = output.region) {
                is BitwardenLoginRegion.Predefined -> when (region.region) {
                    ServerEnv.Region.US -> "https://vault.bitwarden.com/#/register"
                    ServerEnv.Region.EU -> "https://vault.bitwarden.eu/#/register"
                }

                else -> null
            }
            registerUrl?.let {
                // lambda
                {
                    val intent = NavigationIntent.NavigateToBrowser(it)
                    navigate(intent)
                }
            }
        }

        val emailField = TextFieldModel.of(
            cell = credentials.emailCell,
            handle = emailHandle,
            validated = validatedEmail,
            onChange = emailHandle::onChange
                .takeUnless { !args.emailEditable || taskIsExecuting },
        )
        val passwordField = TextFieldModel.of(
            cell = credentials.passwordCell,
            handle = passwordHandle,
            validated = validatedPassword,
            onChange = passwordHandle::onChange
                .takeUnless { !args.passwordEditable || taskIsExecuting },
        )
        val clientSecretField = clientSecret?.let {
            TextFieldModel.of(
                cell = credentials.clientSecretCell
                    ?: TextCell(text = it.model),
                handle = clientSecretHandle,
                validated = it,
                onChange = clientSecretHandle::onChange
                    .takeUnless { !args.clientSecretEditable || taskIsExecuting },
            )
        }
        fun buildEnv() = if (args.envEditable) {
            when (val r = output.region) {
                is BitwardenLoginRegion.Predefined -> {
                    ServerEnv(
                        region = r.region,
                    )
                }

                is BitwardenLoginRegion.Custom -> {
                    ServerEnv(
                        baseUrl = output.baseUrl.orEmpty().let(::normalizeServerUrl),
                        webVaultUrl = output.webVaultUrl.orEmpty()
                            .let(::normalizeServerUrl),
                        apiUrl = output.apiUrl.orEmpty().let(::normalizeServerUrl),
                        identityUrl = output.identityUrl.orEmpty()
                            .let(::normalizeServerUrl),
                        iconsUrl = output.iconsUrl.orEmpty().let(::normalizeServerUrl),
                        notificationsUrl = output.notificationsUrl.orEmpty().let(::normalizeServerUrl),
                        mutualTls = output.mutualTls,
                        headers = output.headers,
                    )
                }

                null -> {
                    ServerEnv(
                        region = ServerEnv.Region.default,
                    )
                }
            }
        } else {
            args.env
        }
        // SSO signs in without the password
        // or the client secret.
        val canSso = ssoAvailable && getBitwardenLoginBlockedBy(
            validatedEmail = validatedEmail,
            validatedPassword = null,
            validatedClientSecret = null,
            showCustomEnv = showCustomEnv,
            outputError = output.error,
            taskIsExecuting = taskIsExecuting,
        ) == null
        LoginState(
            effects = LoginState.SideEffect(
                filePickerIntentFlow = filePickerIntentFlow,
                onSuccessFlow = onSuccessFlow,
                onErrorFlow = onErrorFlow,
                onSsoFlow = onSsoFlow,
            ),
            email = emailField,
            password = passwordField,
            clientSecret = clientSecretField,
            showCustomEnv = showCustomEnv,
            regionItems = regionItems,
            items = envServerItems + items,
            isLoading = taskIsExecuting,
            serverDiscovery = serverDiscovery,
            isSsoAvailable = ssoAvailable,
            onSsoClick = if (canSso) {
                {
                    val ssoArgs = BitwardenSsoRoute.Args(
                        accountId = args.accountId,
                        env = buildEnv(),
                        email = validatedEmail.model,
                    )
                    onSsoFlow.emit(ssoArgs)
                }
            } else {
                null
            },
            // On watches, it is barely possible to register on a web-site,
            // so we can hide the button for doing so.
            onRegisterClick = onRegister
                .takeIf { !CurrentPlatform.hasWatch() },
            onLoginClick = if (canLogin) {
                {
                    val env = buildEnv()
                    val io = addAccount(
                        args.accountId, // account id
                        env, // environment
                        null, // two-factor token
                        clientSecret?.model, // client secret
                        validatedEmail.model, // email
                        validatedPassword.model, // password
                    )
                        .handleErrorTap { e ->
                            // We should only handle api exceptions
                            if (e !is ApiException) return@handleErrorTap
                            when (val t = e.type) {
                                is ApiException.Type.TwoFaRequired -> {
                                    val continuation = BitwardenPasswordLoginContinuation(
                                        addAccount = addAccount,
                                        requestEmailTfa = requestEmailTfa,
                                        accountId = args.accountId,
                                        env = env,
                                        clientSecret = clientSecret?.model,
                                        email = validatedEmail.model,
                                        password = validatedPassword.model,
                                    )
                                    val otpRequiredArgs = BitwardenLoginTwofaRoute.Args(
                                        providers = t.providers,
                                        email = validatedEmail.model,
                                        env = env,
                                        continuation = continuation,
                                    )
                                    val event = BitwardenLoginEvent.Error.OtpRequired(otpRequiredArgs)
                                    onErrorFlow.emit(event)
                                }

                                is ApiException.Type.CaptchaRequired -> {
                                    val fingerprint = IdentityRequestFingerprint(
                                        email = validatedEmail.model,
                                        password = validatedPassword.model,
                                        baseUrl = env.baseUrl,
                                        identityUrl = env.identityUrl,
                                    )
                                    failedIdentityRequestFingerprintSink.value = fingerprint
                                }

                                else -> {
                                    // TODO: Do we ned to reset the password on error?
                                    //  Everyone does that, but i'm not sure if
                                    //  that is very helpful.
                                    passwordHandle.setText("")
                                }
                            }
                        }
                        .effectTap {
                            onSuccessFlow.emit(Unit)
                        }
                    actionExecutor.execute(io)
                }
            } else {
                null
            },
        ).let { Loadable.Ok(it) }
    }
}

class AddStateItemFieldFactory(
    private val readOnlyFlow: Flow<Boolean>,
) : Foo2Factory<LoginStateItem.HttpHeader, ServerHeader> {
    override val type: String = "header"

    override fun RememberStateFlowScope.release(key: String) {
        clearPersistedFlow("$key.label")
        clearPersistedFlow("$key.text")
    }

    override suspend fun RememberStateFlowScope.add(
        coroutineScope: CoroutineScope,
        key: String,
        initial: ServerHeader?,
    ): LoginStateItem.HttpHeader {
        val labelHandle = textFieldHandle(
            key = "$key.label",
            initial = initial?.key.orEmpty(),
        )
        val labelFlow = labelHandle.sink
            .map { cell ->
                val label = cell.text
                val error = if (label.isBlank()) {
                    translate(Res.string.error_must_not_be_blank)
                } else {
                    null
                }
                TextFieldModel(
                    text = label,
                    textRevision = cell.revision,
                    hint = translate(Res.string.addaccount_http_header_key_label),
                    error = error,
                    id = labelHandle.id,
                    onChange = labelHandle::onChange,
                    onSetText = labelHandle::setText,
                )
            }
            .readOnly(readOnlyFlow)

        val textHandle = textFieldHandle(
            key = "$key.text",
            initial = initial?.value.orEmpty(),
        )
        val textFlow = textHandle.sink
            .map { cell ->
                val text = cell.text
                val error = if (!REGEX_US_ASCII.matches(text)) {
                    translate(Res.string.error_must_contain_only_us_ascii_chars)
                } else {
                    null
                }
                TextFieldModel(
                    text = text,
                    textRevision = cell.revision,
                    hint = translate(Res.string.addaccount_http_header_value_label),
                    error = error,
                    id = textHandle.id,
                    onChange = textHandle::onChange,
                    onSetText = textHandle::setText,
                )
            }
            .readOnly(readOnlyFlow)

        val stateFlow = combine(
            labelFlow,
            textFlow,
        ) { labelField, textField ->
            LoginStateItem.HttpHeader.State(
                label = labelField,
                text = textField,
            )
        }
            .persistingStateIn(
                scope = coroutineScope,
                started = SharingStarted.Lazily,
            )
        return LoginStateItem.HttpHeader(
            id = key,
            state = LocalStateItem(
                flow = stateFlow,
                populator = { state ->
                    val error = state.label.error != null || state.text.error != null
                    if (error) {
                        return@LocalStateItem copy(error = true)
                    }

                    val header = ServerHeader(
                        key = state.label.text,
                        value = state.text.text,
                    )
                    copy(headers = headers.add(header))
                },
            ),
        )
    }
}

interface Foo2Factory<T, Default> where T : LoginStateItem, T : LoginStateItem.HasOptions<T> {
    val type: String

    suspend fun RememberStateFlowScope.add(
        coroutineScope: CoroutineScope,
        key: String,
        initial: Default?,
    ): T

    fun RememberStateFlowScope.release(key: String)
}

data class Foo2Type(
    val type: String,
    val name: String,
)

data class Foo2Persistable(
    val key: String,
    val type: String,
) : LeSerializable

data class Foo2InitialState<Argument>(
    val items: List<Item<Argument>>,
) {
    data class Item<Argument>(
        val key: String,
        val type: String,
        val argument: Argument? = null,
    )
}

suspend fun <T, Argument> RememberStateFlowScope.foo3(
    scope: String,
    initial: List<Argument>,
    initialType: (Argument) -> String,
    confirmationRouteFactory: ConfirmationRouteFactory,
    factories: List<Foo2Factory<T, Argument>>,
    afterList: suspend MutableList<LoginStateItem>.() -> Unit,
    extra: suspend FieldBakeryScope<Argument>.() -> Flow<List<LoginStateItem>> = {
        flowOf(emptyList())
    },
): Flow<List<LoginStateItem>> where T : LoginStateItem, T : LoginStateItem.HasOptions<T> {
    val initialState = Foo2InitialState(
        items = initial
            .associateBy {
                Uuid.random().toString()
            }
            .map { entry ->
                Foo2InitialState.Item(
                    key = entry.key,
                    type = initialType(entry.value),
                    argument = entry.value,
                )
            },
    )
    return foo<T, Argument>(
        scope = scope,
        confirmationRouteFactory = confirmationRouteFactory,
        initialState = initialState,
        entryAdd = { coroutineScope, (key, type), arg ->
            val factory = factories.first { it.type == type }
            with(factory) {
                add(coroutineScope, key, arg)
            }
        },
        entryRelease = { (key, type) ->
            val factory = factories.first { it.type == type }
            with(factory) {
                release(key)
            }
        },
        afterList = afterList,
        extra = extra,
    )
}

interface FieldBakeryScope<Argument> {
    fun moveUp(key: String)

    fun moveDown(key: String)

    fun delete(key: String)

    fun add(type: String, arg: Argument?)
}

private fun <Argument> FieldBakeryScope<Argument>.typeBasedAddItem(
    scope: String,
    addText: String,
    typesFlow: Flow<List<Foo2Type>>,
): Flow<List<LoginStateItem>> = typesFlow
    .map { types ->
        if (types.isEmpty()) {
            return@map null // hide add item
        }

        val actions = types
            .map { type ->
                FlatItemAction(
                    id = "login.add.${type.type}",
                    title = TextHolder.Value(type.name),
                    onClick = {
                        add(type.type, null)
                    },
                )
            }
        LoginStateItem.Add(
            id = "$scope.add",
            text = addText,
            actions = actions,
        )
    }
    .map { listOfNotNull(it) }

suspend fun <T, Argument> RememberStateFlowScope.foo(
    // scope name,
    scope: String,
    confirmationRouteFactory: ConfirmationRouteFactory,
    initialState: Foo2InitialState<Argument>,
    entryAdd: suspend RememberStateFlowScope.(CoroutineScope, Foo2Persistable, Argument?) -> T,
    entryRelease: RememberStateFlowScope.(Foo2Persistable) -> Unit,
    afterList: suspend MutableList<LoginStateItem>.() -> Unit,
    extra: suspend FieldBakeryScope<Argument>.() -> Flow<List<LoginStateItem>> = {
        flowOf(emptyList())
    },
): Flow<List<LoginStateItem>> where T : LoginStateItem, T : LoginStateItem.HasOptions<T> {
    var inMemoryArguments = initialState
        .items
        .mapNotNull {
            if (it.argument != null) {
                it.key to it.argument
            } else {
                null
            }
        }
        .toMap()
        .toPersistentMap()

    val persistableSink = mutablePersistedFlow("$scope.keys") {
        initialState
            .items
            .map {
                Foo2Persistable(
                    key = it.key,
                    type = it.type,
                )
            }
    }

    fun move(key: String, offset: Int) = persistableSink.update { state ->
        val i = state.indexOfFirst { it.key == key }
        if (
            i == -1 ||
            i + offset < 0 ||
            i + offset >= state.size
        ) {
            return@update state
        }

        val newState = state.toMutableList()
        val item = newState.removeAt(i)
        newState.add(i + offset, item)
        newState
    }

    fun moveUp(key: String) = move(key, offset = -1)

    fun moveDown(key: String) = move(key, offset = 1)

    fun delete(key: String) = persistableSink.update { state ->
        inMemoryArguments = inMemoryArguments.remove(key)

        val i = state.indexOfFirst { it.key == key }
        if (i == -1) return@update state

        val newState = state.toMutableList()
        newState.removeAt(i)
        newState
    }

    fun add(type: String, arg: Argument?) {
        val key = "$scope.items." + Uuid.random().toString()
        // Remember the argument, so we can grab it and construct something
        // persistent from it.
        if (arg != null) {
            inMemoryArguments = inMemoryArguments.put(key, arg)
        }

        val newEntry = Foo2Persistable(
            key = key,
            type = type,
        )
        persistableSink.update { state ->
            state + newEntry
        }
    }

    val scope2 = object : FieldBakeryScope<Argument> {
        override fun moveUp(key: String) = moveUp(key)

        override fun moveDown(key: String) = moveDown(key)

        override fun delete(key: String) = delete(key)

        override fun add(type: String, arg: Argument?) = add(type, arg)
    }

    data class Foo2Scoped<T>(
        val perst: Foo2Persistable,
        val scope: CoroutineScope,
        val v: T,
    )

    val keysFlow = persistableSink
        .scan(
            initial = listOf<Foo2Scoped<T>>(),
        ) { state, new ->
            val out = mutableListOf<Foo2Scoped<T>>()
            // Find if a new entry has a different
            // type comparing to the old one.
            new.forEach { perst ->
                val existingEntry = state.firstOrNull { it.perst.key == perst.key }
                val shouldAdd = when (val existingType = existingEntry?.perst?.type) {
                    perst.type -> {
                        out += existingEntry
                        false // do no add
                    }

                    null -> true // add

                    else -> {
                        val item = Foo2Persistable(perst.key, existingType)
                        entryRelease(item)
                        // clear the scope that we used to construct fields
                        existingEntry.scope.cancel()
                        true // add
                    }
                }
                if (shouldAdd) {
                    val itemCoroutineScope = screenScope.newChildScope(::Job)
                    val itemDefaultArg = inMemoryArguments[perst.key]
                    out += Foo2Scoped(
                        perst = perst,
                        scope = itemCoroutineScope,
                        v = entryAdd(itemCoroutineScope, perst, itemDefaultArg),
                    )
                }
            }
            // Clean-up removed entries.
            state.forEach { i ->
                val removed = new.none { it.key == i.perst.key }
                if (removed) {
                    val item = Foo2Persistable(i.perst.key, i.perst.type)
                    entryRelease(item)
                    // clear the scope that we used to construct fields
                    i.scope.cancel()
                }
            }

            out
        }
    val itemsFlow = keysFlow
        .map { state ->
            state.mapIndexed { index, entry ->
                val item = entry.v

                // Appends list-specific options to be able to reorder
                // the list or remove an item.
                val options = item.options.toMutableList()
                if (index > 0) {
                    options += FlatItemAction(
                        id = "login.entry.${entry.perst.key}.moveUp",
                        icon = Icons.Outlined.ArrowUpward,
                        title = Res.string.list_move_up.wrap(),
                        onClick = ::moveUp.partially1(entry.perst.key),
                    )
                }
                if (index < state.size - 1) {
                    options += FlatItemAction(
                        id = "login.entry.${entry.perst.key}.moveDown",
                        icon = Icons.Outlined.ArrowDownward,
                        title = Res.string.list_move_down.wrap(),
                        onClick = ::moveDown.partially1(entry.perst.key),
                    )
                }
                options += FlatItemAction(
                    id = "login.entry.${entry.perst.key}.remove",
                    icon = Icons.Outlined.DeleteForever,
                    title = Res.string.list_remove.wrap(),
                    danger = true,
                    onClick = onClick {
                        val intent = createConfirmationDialogIntent(
                            confirmationRouteFactory = confirmationRouteFactory,
                            icon = icon(Icons.Outlined.DeleteForever),
                            title = translate(Res.string.list_remove_confirmation_title),
                        ) {
                            delete(entry.perst.key)
                        }
                        navigate(intent)
                    },
                )

                item.withOptions(options)
            }
        }
    val extraFlow = extra(scope2)
    return combine(
        itemsFlow,
        extraFlow,
    ) { items, customItems ->
        val out = items
            .widen<LoginStateItem, T>()
            .toMutableList()
        out += customItems
        afterList(out)
        out
    }
        .shareIn(screenScope, SharingStarted.WhileSubscribed(5000L), replay = 1)
}

private fun Flow<TextFieldModel>.readOnly(flow: Flow<Boolean>) = this
    .combine(flow) { textField, readOnly ->
        if (readOnly) {
            textField.copy(onChange = null)
        } else {
            textField
        }
    }
