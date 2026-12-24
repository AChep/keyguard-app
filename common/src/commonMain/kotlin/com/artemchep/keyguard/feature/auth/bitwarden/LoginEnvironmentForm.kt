package com.artemchep.keyguard.feature.auth.bitwarden

import com.artemchep.keyguard.common.util.normalizeServerUrl
import com.artemchep.keyguard.feature.auth.common.TextFieldHandle
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.auth.common.util.REGEX_US_ASCII
import com.artemchep.keyguard.feature.auth.common.util.ValidationUrl
import com.artemchep.keyguard.feature.auth.common.util.validateUrl
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.provider.bitwarden.ServerEnv
import com.artemchep.keyguard.provider.bitwarden.ServerHeader

internal class LoginEndpoint(
    val id: String,
    val handle: TextFieldHandle,
) {
    val url get() = normalizeServerUrl(handle.sink.value.text)
}

internal class LoginEnvironmentForm(
    scope: RememberStateFlowScope,
    initial: ServerEnv,
) {
    private fun endpoint(
        scope: RememberStateFlowScope,
        id: String,
        value: String,
    ) = LoginEndpoint(id, scope.textFieldHandle("$id.text", value))

    val base = endpoint(scope, "login.server.base.url", initial.baseUrl)
    val webVault = endpoint(scope, "login.server.custom.web_vault_url", initial.webVaultUrl)
    val api = endpoint(scope, "login.server.custom.api_url", initial.apiUrl)
    val identity = endpoint(scope, "login.server.custom.identity_url", initial.identityUrl)
    val icons = endpoint(scope, "login.server.custom.icons_url", initial.iconsUrl)
    val notifications = endpoint(scope, "login.server.custom.notifications_url", initial.notificationsUrl)
    private val overrides = listOf(webVault, api, identity, icons, notifications)

    fun applyServer(url: String) {
        if (!base.url.trimEnd('/').equals(url.trimEnd('/'), ignoreCase = true)) {
            base.handle.setText(url)
            overrides.forEach { it.handle.setText("") }
        }
    }

    /** A custom environment is unavailable until all its inputs have been validated. */
    fun capture(
        region: BitwardenLoginRegion,
        headers: () -> List<ServerHeader>?,
        certificate: ServerEnv.MutualTls?,
        verified: ServerEnv.MutualTls?,
    ): ServerEnv? = when (region) {
        is BitwardenLoginRegion.Predefined -> ServerEnv(region = region.region)
        is BitwardenLoginRegion.Custom -> headers()?.let { custom(it, certificate, verified) }
    }

    private fun custom(
        values: List<ServerHeader>,
        certificate: ServerEnv.MutualTls?,
        verified: ServerEnv.MutualTls?,
    ): ServerEnv? {
        val env = ServerEnv(
            baseUrl = base.url,
            webVaultUrl = webVault.url,
            apiUrl = api.url,
            identityUrl = identity.url,
            iconsUrl = icons.url,
            notificationsUrl = notifications.url,
            mutualTls = certificate,
            headers = values,
        )
        val urls = listOf(env.baseUrl, env.webVaultUrl, env.apiUrl, env.identityUrl, env.iconsUrl, env.notificationsUrl)
        return env.takeIf {
            (certificate == null || certificate == verified) &&
                urls.all { validateUrl(it, allowBlank = true) == ValidationUrl.OK } &&
                values.all { it.key.isNotBlank() && REGEX_US_ASCII.matches(it.value) }
        }
    }
}
