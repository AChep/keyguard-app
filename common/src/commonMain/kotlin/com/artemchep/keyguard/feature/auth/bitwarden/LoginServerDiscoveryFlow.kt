package com.artemchep.keyguard.feature.auth.bitwarden

import com.artemchep.keyguard.Emails
import com.artemchep.keyguard.common.io.effectMap
import com.artemchep.keyguard.common.io.handleError
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.service.http.proxy.NetworkProxyDnsLookupException
import com.artemchep.keyguard.feature.auth.common.TextFieldHandle
import com.artemchep.keyguard.feature.auth.common.util.extractEmailDomainOrNull
import com.artemchep.keyguard.feature.loading.LoadingTask
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.provider.bitwarden.api.builder.buildHost
import com.artemchep.keyguard.provider.bitwarden.model.ServerDiscoveryCandidate
import com.artemchep.keyguard.provider.bitwarden.usecase.DiscoverBitwardenServer
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal fun RememberStateFlowScope.loginServerDiscovery(
    emailHandle: TextFieldHandle,
    regionSink: MutableStateFlow<String>,
    endpoints: LoginEnvironmentForm,
    envReadOnlyFlow: Flow<Boolean>,
    actionExecutor: LoadingTask,
    discoverBitwardenServer: DiscoverBitwardenServer,
): Flow<LoginServerDiscovery?> {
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
            endpoints.applyServer(env.baseUrl)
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
    return combine(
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
}
