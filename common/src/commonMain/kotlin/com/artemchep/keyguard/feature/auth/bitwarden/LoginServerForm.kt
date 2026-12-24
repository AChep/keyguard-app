package com.artemchep.keyguard.feature.auth.bitwarden

import com.artemchep.keyguard.common.usecase.CipherUnsecureUrlCheck
import com.artemchep.keyguard.common.util.flow.persistingStateIn
import com.artemchep.keyguard.common.util.normalizeServerUrl
import com.artemchep.keyguard.feature.auth.common.TextFieldHandle
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.auth.common.util.ValidationUrl
import com.artemchep.keyguard.feature.auth.common.util.format
import com.artemchep.keyguard.feature.auth.common.util.validateUrl
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.editor.DraftFieldScope
import com.artemchep.keyguard.feature.editor.RepeatableRows
import com.artemchep.keyguard.feature.editor.RowType
import com.artemchep.keyguard.feature.loading.LoadingTask
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.provider.bitwarden.ServerEnv
import com.artemchep.keyguard.provider.bitwarden.ServerHeader
import com.artemchep.keyguard.provider.bitwarden.isCustom
import com.artemchep.keyguard.provider.bitwarden.usecase.DiscoverBitwardenServer
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

private const val TAG = "login"

private const val KEY_REGION = "$TAG.region"

private const val KEY_SERVER_BASE_URL_DESCRIPTION = "$TAG.server.base.description"

private const val KEY_SERVER_CUSTOM_SECTION = "$TAG.server.custom.section"
private const val KEY_SERVER_CUSTOM_DESCRIPTION = "$TAG.server.custom.description"
private const val KEY_SERVER_CUSTOM_MTLS_SECTION = "$TAG.server.custom.mtls.section"
private const val KEY_SERVER_CUSTOM_MTLS_NOTE = "$TAG.server.custom.mtls.note"

internal class LoginServerForm(
    val environment: Flow<Pair<BitwardenLoginRegion, ServerEnv?>>,
    val items: Flow<List<LoginStateItem>>,
    val regions: Flow<ImmutableList<BitwardenLoginRegionItem>>,
    val discovery: Flow<LoginServerDiscovery?>,
    val capture: (BitwardenLoginRegion) -> ServerEnv?,
)

internal suspend fun DraftFieldScope.loginServerForm(
    args: BitwardenLoginRoute.Args,
    emailHandle: TextFieldHandle,
    certificate: LoginCertificate,
    envReadOnlyFlow: Flow<Boolean>,
    actionExecutor: LoadingTask,
    discoverBitwardenServer: DiscoverBitwardenServer,
    cipherUnsecureUrlCheck: CipherUnsecureUrlCheck,
    confirmationRouteFactory: ConfirmationRouteFactory,
): LoginServerForm {
    val regionDefault = if (args.env.isCustom()) {
        BitwardenLoginRegion.Custom
    } else {
        BitwardenLoginRegion.Predefined(args.env.region)
    }
    val regionSink = mutablePersistedFlow(KEY_REGION) { regionDefault.key }
    val regionItemsFlow = regionChoices(regionSink, regionDefault, args.envEditable)
    val endpoints = LoginEnvironmentForm(this, args.env)
    val envServerItems = endpointItems(endpoints, certificate, envReadOnlyFlow, cipherUnsecureUrlCheck)
    val headerFields = headerFields(args, envReadOnlyFlow, confirmationRouteFactory)
    val discovery = if (args.envEditable) {
        loginServerDiscovery(
            emailHandle,
            regionSink,
            endpoints,
            envReadOnlyFlow,
            actionExecutor,
            discoverBitwardenServer,
        )
    } else {
        flowOf(null)
    }

    fun currentRegion() = if (args.envEditable) {
        BitwardenLoginRegion.ofOrNull(regionSink.value) ?: regionDefault
    } else {
        regionDefault
    }

    fun captureEnvironment(region: BitwardenLoginRegion): ServerEnv? {
        val env = endpoints.capture(
            region = region,
            headers = { if (args.envEditable) headerFields.capture() else args.env.headers },
            certificate = certificate.current.value,
            verified = certificate.verified.value,
        ) ?: return null
        return if (args.envEditable) env else args.env
    }

    val environment = combine(
        changes,
        headerFields.items,
        certificate.current,
        certificate.verified,
    ) { _, _, _, _ ->
        val region = currentRegion()
        region to captureEnvironment(region)
    }.distinctUntilChanged()

    return LoginServerForm(
        environment = environment,
        items = combine(headerFields.items, envReadOnlyFlow) { headers, readOnly ->
            envServerItems + headers.headerControls(readOnly)
        },
        regions = regionItemsFlow,
        discovery = discovery,
        capture = { region ->
            // An action rendered for a previous region cannot submit the new environment.
            if (region == currentRegion() && !actionExecutor.isExecutingFlow.value) {
                captureEnvironment(region)
            } else {
                null
            }
        },
    )
}

private fun regionChoices(
    regionSink: MutableStateFlow<String>,
    regionDefault: BitwardenLoginRegion,
    editable: Boolean,
): Flow<ImmutableList<BitwardenLoginRegionItem>> {
    val regionFlow = regionSink
        .map { regionName ->
            BitwardenLoginRegion.ofOrNull(regionName)
                ?: regionDefault
        }

    val regionItemsRaw = if (editable) {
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

    return regionFlow
        .map { region ->
            regionItemsRaw
                .map { regionItem ->
                    val checked = regionItem.key == region.key
                    regionItem.copy(checked = checked)
                }
                .toImmutableList()
        }
}

internal fun List<LoginStateItem>.headerControls(readOnly: Boolean): List<LoginStateItem> = if (readOnly) {
    mapNotNull { item ->
        when (item) {
            is LoginStateItem.Add -> null
            is LoginStateItem.HttpHeader -> item.withOptions(emptyList())
            else -> item
        }
    }
} else {
    this
}

private suspend fun DraftFieldScope.headerFields(
    args: BitwardenLoginRoute.Args,
    envReadOnlyFlow: Flow<Boolean>,
    confirmationRouteFactory: ConfirmationRouteFactory,
): RepeatableRows<LoginStateItem, ServerHeader> {
    val envHeadersTypesFlow = flowOf(
        listOf(
            RowType(
                type = "header",
                name = translate(Res.string.addaccount_http_header_type),
            ),
        ),
    )
    return headerRows(
        scope = "header",
        initial = args.env.headers,
        initialType = { "header" },
        confirmationRouteFactory = confirmationRouteFactory,
        factories = listOf(HttpHeaderRowFactory(envReadOnlyFlow)),
        afterList = {
            val header = LoginStateItem.Section(
                id = "header.section",
                text = translate(Res.string.addaccount_http_header_section),
            )
            add(0, header)
        },
        extra = {
            addRowItem(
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
}

private suspend fun DraftFieldScope.endpointItems(
    endpoints: LoginEnvironmentForm,
    certificate: LoginCertificate,
    envReadOnlyFlow: Flow<Boolean>,
    cipherUnsecureUrlCheck: CipherUnsecureUrlCheck,
): List<LoginStateItem> {
    suspend fun createEnvUrlItem(
        endpoint: LoginEndpoint,
        label: String,
    ) = endpointItem(
        endpoint,
        label,
        envReadOnlyFlow,
        cipherUnsecureUrlCheck,
    )

    return listOf(
        // general
        createEnvUrlItem(endpoints.base, translate(Res.string.addaccount_base_env_server_url_label)),
        LoginStateItem.Label(
            id = KEY_SERVER_BASE_URL_DESCRIPTION,
            text = translate(Res.string.addaccount_base_env_note),
        ),
        // custom
        LoginStateItem.Section(
            id = KEY_SERVER_CUSTOM_SECTION,
            text = translate(Res.string.addaccount_custom_env_section),
        ),
        createEnvUrlItem(endpoints.webVault, translate(Res.string.addaccount_custom_env_web_vault_url_label)),
        createEnvUrlItem(endpoints.api, translate(Res.string.addaccount_custom_env_api_url_label)),
        createEnvUrlItem(endpoints.identity, translate(Res.string.addaccount_custom_env_identity_url_label)),
        createEnvUrlItem(endpoints.icons, translate(Res.string.addaccount_custom_env_icons_url_label)),
        createEnvUrlItem(endpoints.notifications, translate(Res.string.addaccount_custom_env_notifications_url_label)),
        LoginStateItem.Label(
            id = KEY_SERVER_CUSTOM_DESCRIPTION,
            text = translate(Res.string.addaccount_custom_env_note),
        ),
        LoginStateItem.Section(KEY_SERVER_CUSTOM_MTLS_SECTION, translate(Res.string.addaccount_mutual_tls_section)),
        certificate.item,
        LoginStateItem.Label(KEY_SERVER_CUSTOM_MTLS_NOTE, translate(Res.string.addaccount_mutual_tls_note)),
    )
}

private suspend fun DraftFieldScope.endpointItem(
    endpoint: LoginEndpoint,
    label: String,
    envReadOnlyFlow: Flow<Boolean>,
    cipherUnsecureUrlCheck: CipherUnsecureUrlCheck,
): LoginStateItem.Url {
    val textHandle = endpoint.handle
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

    return LoginStateItem.Url(
        id = endpoint.id,
        state = textFlow
            .map { textField ->
                LoginStateItem.Url.State(
                    label = label,
                    text = textField,
                )
            }
            .persistingStateIn(screenScope, SharingStarted.Lazily),
    )
}
