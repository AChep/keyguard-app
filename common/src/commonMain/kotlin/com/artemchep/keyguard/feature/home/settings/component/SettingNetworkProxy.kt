package com.artemchep.keyguard.feature.home.settings.component

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.NetworkProxyConfig
import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.common.usecase.GetNetworkProxy
import com.artemchep.keyguard.common.usecase.PutNetworkProxy
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.feature.auth.common.util.NETWORK_PROXY_SOCKS5_CREDENTIAL_MAX_LENGTH
import com.artemchep.keyguard.feature.auth.common.util.NetworkProxyError
import com.artemchep.keyguard.feature.auth.common.util.NetworkProxyField
import com.artemchep.keyguard.feature.auth.common.util.normalizeNetworkProxyHost
import com.artemchep.keyguard.feature.auth.common.util.parseNetworkProxyPort
import com.artemchep.keyguard.feature.auth.common.util.validateNetworkProxy
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.registerRouteResultReceiver
import com.artemchep.keyguard.feature.home.settings.KgAction
import com.artemchep.keyguard.feature.home.settings.LocalSettingPaneComponents
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.platform.util.hasWatch
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.icons.icon
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.core.scope.Scope

private const val NETWORK_PROXY_MODE_KEY = "network_proxy_mode"
private const val NETWORK_PROXY_HOST_KEY = "network_proxy_host"
private const val NETWORK_PROXY_PORT_KEY = "network_proxy_port"
private const val NETWORK_PROXY_USERNAME_KEY = "network_proxy_username"
private const val NETWORK_PROXY_PASSWORD_KEY = "network_proxy_password"

/** Only the Android and desktop (JVM) apps apply the setting. */
private val networkProxyPlatformClasses = listOf(
    Platform.Mobile.Android::class,
    Platform.Desktop.Linux::class,
    Platform.Desktop.MacOS.Jvm::class,
    Platform.Desktop.Windows::class,
    Platform.Desktop.Other::class,
)

fun settingNetworkProxyProvider(
    koinScope: Scope,
): SettingComponent = platformSettingProvider(networkProxyPlatformClasses) {
    // The watch app has no screen for the setting.
    if (CurrentPlatform.hasWatch()) {
        return@platformSettingProvider flowOf(null)
    }
    settingNetworkProxyProvider(
        getNetworkProxy = koinScope.get(),
        putNetworkProxy = koinScope.get(),
        confirmationRouteFactory = koinScope.get(),
        windowCoroutineScope = koinScope.get(),
    )
}

fun settingNetworkProxyProvider(
    getNetworkProxy: GetNetworkProxy,
    putNetworkProxy: PutNetworkProxy,
    confirmationRouteFactory: ConfirmationRouteFactory,
    windowCoroutineScope: WindowCoroutineScope,
): SettingComponent = getNetworkProxy()
    .map { config ->
        val onChange = { newConfig: NetworkProxyConfig ->
            putNetworkProxy(newConfig)
                .launchIn(windowCoroutineScope)
            Unit
        }

        SettingIi(
            platformClasses = networkProxyPlatformClasses,
            search = SettingIi.Search(
                group = "about",
                tokens = listOf(
                    "network",
                    "proxy",
                    "socks",
                    "http",
                ),
            ),
        ) {
            SettingNetworkProxy(
                config = config,
                confirmationRouteFactory = confirmationRouteFactory,
                onChange = onChange,
            )
        }
    }

@Composable
private fun SettingNetworkProxy(
    config: NetworkProxyConfig,
    confirmationRouteFactory: ConfirmationRouteFactory,
    onChange: (NetworkProxyConfig) -> Unit,
) {
    val navigationController by rememberUpdatedState(LocalNavigationController.current)
    val updatedConfig by rememberUpdatedState(config)
    val updatedConfirmationRouteFactory by rememberUpdatedState(confirmationRouteFactory)
    val updatedOnChange by rememberUpdatedState(onChange)
    val strings = networkProxyStrings()

    LocalSettingPaneComponents.current.KgAction(
        icon = Icons.Outlined.Lan,
        title = strings.title,
        text = strings.summary(config),
        onClick = {
            val current = updatedConfig
            val route = updatedConfirmationRouteFactory.registerRouteResultReceiver(
                args = networkProxyArgs(
                    config = current,
                    strings = strings,
                ),
            ) { result ->
                val form = (result as? ConfirmationResult.Confirm)
                    ?.data
                    ?.toNetworkProxyForm()
                    ?.takeIf { it.validate().isEmpty() }
                    ?: return@registerRouteResultReceiver
                updatedOnChange(form.toConfig(current))
            }
            val intent = NavigationIntent.NavigateToRoute(
                route = route,
            )
            navigationController.queue(intent)
        },
    )
}

private class NetworkProxyStrings(
    val title: String,
    val hostLabel: String,
    val portLabel: String,
    val usernameLabel: String,
    val passwordLabel: String,
    val modeTitles: Map<NetworkProxyConfig.Mode, String>,
    val modeNotes: Map<NetworkProxyConfig.Mode, String>,
    val errors: Map<NetworkProxyError, String>,
) {
    fun summary(config: NetworkProxyConfig): String {
        val modeTitle = modeTitles.getValue(config.mode)
        return if (config.mode.isManual) {
            "$modeTitle · ${config.hostAndPort}"
        } else {
            modeTitle
        }
    }
}

@Composable
private fun networkProxyStrings() = NetworkProxyStrings(
    title = stringResource(Res.string.pref_item_network_proxy_title),
    hostLabel = stringResource(Res.string.pref_item_network_proxy_host_label),
    portLabel = stringResource(Res.string.pref_item_network_proxy_port_label),
    usernameLabel = stringResource(Res.string.username),
    passwordLabel = stringResource(Res.string.password),
    modeTitles = NetworkProxyConfig.Mode.entries
        .associateWith { mode -> stringResource(mode.titleRes) },
    modeNotes = NetworkProxyConfig.Mode.entries
        .associateWith { mode -> stringResource(mode.noteRes) },
    errors = mapOf(
        NetworkProxyError.MUST_NOT_BE_BLANK to stringResource(Res.string.error_must_not_be_blank),
        NetworkProxyError.INVALID_HOST to stringResource(Res.string.error_invalid_host),
        NetworkProxyError.INVALID_PORT to stringResource(Res.string.error_invalid_port),
        NetworkProxyError.USERNAME_HAS_COLON to stringResource(Res.string.error_must_not_contain_chars, ":"),
        NetworkProxyError.PASSWORD_WITHOUT_USERNAME to
            stringResource(Res.string.error_network_proxy_password_without_username),
        NetworkProxyError.TOO_LONG to
            stringResource(Res.string.error_must_be_n_chars_or_fewer, NETWORK_PROXY_SOCKS5_CREDENTIAL_MAX_LENGTH),
        NetworkProxyError.NOT_LATIN1 to
            stringResource(Res.string.error_network_proxy_socks5_not_latin1),
    ),
)

private fun networkProxyArgs(
    config: NetworkProxyConfig,
    strings: NetworkProxyStrings,
) = ConfirmationRoute.Args(
    icon = icon(Icons.Outlined.Lan),
    title = strings.title,
    items = listOf(
        ConfirmationRoute.Args.Item.EnumItem(
            key = NETWORK_PROXY_MODE_KEY,
            value = config.mode.name,
            items = NetworkProxyConfig.Mode.entries
                .map { mode ->
                    ConfirmationRoute.Args.Item.EnumItem.Item(
                        key = mode.name,
                        title = strings.modeTitles.getValue(mode),
                    )
                },
            docs = NetworkProxyConfig.Mode.entries
                .associate { mode ->
                    mode.name to ConfirmationRoute.Args.Item.EnumItem.Doc(
                        text = strings.modeNotes.getValue(mode),
                    )
                },
        ),
        ConfirmationRoute.Args.Item.StringItem(
            key = NETWORK_PROXY_HOST_KEY,
            value = config.host,
            title = strings.hostLabel,
            hint = "proxy.example.com",
        ),
        ConfirmationRoute.Args.Item.StringItem(
            key = NETWORK_PROXY_PORT_KEY,
            value = config.port.takeIf { it > 0 }?.toString().orEmpty(),
            title = strings.portLabel,
            hint = "1080",
        ),
        // A plain field: the username field of the
        // form offers to generate a username.
        ConfirmationRoute.Args.Item.StringItem(
            key = NETWORK_PROXY_USERNAME_KEY,
            value = config.username,
            title = strings.usernameLabel,
        ),
        ConfirmationRoute.Args.Item.StringItem(
            key = NETWORK_PROXY_PASSWORD_KEY,
            value = config.password.value,
            title = strings.passwordLabel,
            type = ConfirmationRoute.Args.Item.StringItem.Type.Password,
            ephemeral = true,
        ),
    ),
    validate = { data ->
        data.toNetworkProxyForm()
            ?.validate()
            .orEmpty()
            .entries
            .associate { (field, error) ->
                field.key to TextHolder.Value(strings.errors.getValue(error))
            }
    },
    hidden = ::networkProxyHiddenKeys,
)

private val networkProxyServerKeys: Set<String> =
    NetworkProxyField.entries.mapTo(mutableSetOf()) { it.key }

/** Only the manual modes use a proxy server. */
private fun networkProxyHiddenKeys(
    data: Map<String, Any?>,
): Set<String> = if (data.toNetworkProxyMode()?.isManual == true) {
    emptySet()
} else {
    networkProxyServerKeys
}

/** The values of the form, as entered. */
private data class NetworkProxyForm(
    val mode: NetworkProxyConfig.Mode,
    val host: String,
    val port: String,
    val username: String,
    val password: String,
) {
    fun validate() = validateNetworkProxy(
        mode = mode,
        host = host,
        port = port,
        username = username,
        password = password,
    )

    /**
     * The modes without a proxy server keep the server of the [previous]
     * setting, so it is still there when the user switches back.
     */
    fun toConfig(previous: NetworkProxyConfig): NetworkProxyConfig {
        val port = parseNetworkProxyPort(port)
        if (port == null || !mode.isManual) {
            return previous.copy(mode = mode)
        }
        return NetworkProxyConfig(
            mode = mode,
            host = normalizeNetworkProxyHost(host),
            port = port,
            username = username,
            password = Password(password),
        )
    }
}

private fun Map<String, Any?>.toNetworkProxyMode(): NetworkProxyConfig.Mode? {
    val modeName = get(NETWORK_PROXY_MODE_KEY) as? String
    return NetworkProxyConfig.Mode.entries
        .firstOrNull { it.name == modeName }
}

private fun Map<String, Any?>.toNetworkProxyForm(): NetworkProxyForm? {
    val mode = toNetworkProxyMode()
        ?: return null
    return NetworkProxyForm(
        mode = mode,
        host = get(NETWORK_PROXY_HOST_KEY) as? String ?: "",
        port = get(NETWORK_PROXY_PORT_KEY) as? String ?: "",
        username = get(NETWORK_PROXY_USERNAME_KEY) as? String ?: "",
        password = get(NETWORK_PROXY_PASSWORD_KEY) as? String ?: "",
    )
}

private val NetworkProxyField.key: String
    get() = when (this) {
        NetworkProxyField.HOST -> NETWORK_PROXY_HOST_KEY
        NetworkProxyField.PORT -> NETWORK_PROXY_PORT_KEY
        NetworkProxyField.USERNAME -> NETWORK_PROXY_USERNAME_KEY
        NetworkProxyField.PASSWORD -> NETWORK_PROXY_PASSWORD_KEY
    }

private val NetworkProxyConfig.Mode.titleRes: StringResource
    get() = when (this) {
        NetworkProxyConfig.Mode.SYSTEM -> Res.string.pref_item_network_proxy_mode_system
        NetworkProxyConfig.Mode.NONE -> Res.string.pref_item_network_proxy_mode_none
        NetworkProxyConfig.Mode.HTTP -> Res.string.pref_item_network_proxy_mode_http
        NetworkProxyConfig.Mode.SOCKS5 -> Res.string.pref_item_network_proxy_mode_socks5
    }

private val NetworkProxyConfig.Mode.noteRes: StringResource
    get() = when (this) {
        NetworkProxyConfig.Mode.SYSTEM -> Res.string.pref_item_network_proxy_mode_system_note
        NetworkProxyConfig.Mode.NONE -> Res.string.pref_item_network_proxy_mode_none_note
        NetworkProxyConfig.Mode.HTTP -> Res.string.pref_item_network_proxy_mode_http_note
        NetworkProxyConfig.Mode.SOCKS5 -> Res.string.pref_item_network_proxy_mode_socks5_note
    }
