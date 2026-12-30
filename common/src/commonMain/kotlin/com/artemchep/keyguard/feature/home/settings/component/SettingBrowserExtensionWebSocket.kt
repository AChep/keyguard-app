package com.artemchep.keyguard.feature.home.settings.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.AddLink
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.URL_DOCS_BROWSER_EXTENSION
import com.artemchep.keyguard.common.service.browser.BrowserExtensionService
import com.artemchep.keyguard.common.service.browser.BrowserExtensionState
import com.artemchep.keyguard.common.service.browser.BrowserWebSocketListener
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserProtocol
import com.artemchep.keyguard.feature.home.settings.LocalSettingPaneComponents
import com.artemchep.keyguard.feature.home.vault.component.SmartBadge
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.browser_extension_websocket_failed
import com.artemchep.keyguard.res.browser_extension_websocket_listening
import com.artemchep.keyguard.res.browser_extension_websocket_pair_next
import com.artemchep.keyguard.res.browser_extension_websocket_pair_open_text
import com.artemchep.keyguard.res.browser_extension_websocket_pair_stop_title
import com.artemchep.keyguard.res.browser_extension_websocket_pair_text_plural
import com.artemchep.keyguard.res.browser_extension_websocket_pair_title
import com.artemchep.keyguard.res.browser_extension_websocket_port_in_use
import com.artemchep.keyguard.res.browser_extension_websocket_setup
import com.artemchep.keyguard.res.browser_extension_websocket_text
import com.artemchep.keyguard.res.browser_extension_websocket_title
import com.artemchep.keyguard.res.learn_more
import com.artemchep.keyguard.ui.ExpandedIfNotEmpty
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.rememberCountdownText
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.theme.ok
import com.artemchep.keyguard.ui.theme.warning
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.core.scope.Scope

private val browserExtensionWebSocketSearchTokens =
    browserExtensionSearchTokens + listOf("websocket", "port", "pair")

fun settingBrowserExtensionWebSocketProvider(
    koinScope: Scope,
) = browserExtensionSettingProvider {
    settingBrowserExtensionWebSocketProvider(
        browserExtensionService = koinScope.get(),
        windowCoroutineScope = koinScope.get(),
    )
}

/**
 * The switch that lets extensions reach the app over WebSocket, with the
 * state of the CLI agent's listener. Shown while the integration is on.
 */
fun settingBrowserExtensionWebSocketProvider(
    browserExtensionService: BrowserExtensionService,
    windowCoroutineScope: WindowCoroutineScope,
): SettingComponent = browserExtensionService.state
    .map { state -> state.toWebSocketSwitchModel() }
    .distinctUntilChanged()
    .map { model ->
        if (model == null) {
            return@map null
        }

        val onCheckedChange = { shouldEnable: Boolean ->
            windowCoroutineScope.launch {
                browserExtensionService.setWebSocketEnabled(shouldEnable)
            }
            Unit
        }

        SettingIi(
            platformClasses = browserExtensionPlatformClasses,
            search = SettingIi.Search(
                group = "autofill",
                tokens = browserExtensionWebSocketSearchTokens,
            ),
        ) {
            LocalSettingPaneComponents.current.KgSwitch(
                icon = Icons.Outlined.Lan,
                title = {
                    Text(stringResource(Res.string.browser_extension_websocket_title))
                },
                text = {
                    Column {
                        Text(stringResource(Res.string.browser_extension_websocket_text))
                        if (model.status != null) {
                            BrowserWebSocketStatusText(model.status)
                        }
                    }
                },
                footer = {
                    ExpandedIfNotEmpty(
                        valueOrNull = Unit.takeIf { model.checked },
                    ) {
                        BrowserWebSocketSetupNote()
                    }
                },
                checked = model.checked,
                onCheckedChange = onCheckedChange,
            )
        }
    }

@Composable
private fun BrowserWebSocketSetupNote() {
    val navigationController = LocalNavigationController.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = getSettingsTextStartPadding(),
                end = Dimens.contentPadding,
                top = 4.dp,
                bottom = 8.dp,
            ),
    ) {
        Text(
            text = stringResource(Res.string.browser_extension_websocket_setup),
            style = MaterialTheme.typography.bodyMedium,
            color = LocalContentColor.current.combineAlpha(MediumEmphasisAlpha),
        )
        SmartBadge(
            modifier = Modifier.padding(top = 8.dp),
            icon = {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                    contentDescription = null,
                )
            },
            title = stringResource(Res.string.learn_more),
            text = null,
            onClick = {
                navigationController.queue(
                    NavigationIntent.NavigateToBrowser(url = URL_DOCS_BROWSER_EXTENSION),
                )
            },
        )
    }
}

fun settingBrowserExtensionWebSocketPairingProvider(
    koinScope: Scope,
) = browserExtensionSettingProvider {
    settingBrowserExtensionWebSocketPairingProvider(
        browserExtensionService = koinScope.get(),
    )
}

/**
 * Opens the window in which an extension may pair over WebSocket, or
 * closes it early. Shown while the integration is on; enabled while the
 * app serves WebSocket.
 */
fun settingBrowserExtensionWebSocketPairingProvider(
    browserExtensionService: BrowserExtensionService,
): SettingComponent = browserExtensionService.state
    .map { state -> state.toWebSocketPairingModel() }
    .distinctUntilChanged()
    .map { model ->
        if (model == null) {
            return@map null
        }

        SettingIi(
            platformClasses = browserExtensionPlatformClasses,
            search = SettingIi.Search(
                group = "autofill",
                tokens = browserExtensionWebSocketSearchTokens,
            ),
        ) {
            when (model) {
                is BrowserWebSocketPairingModel.Open -> SettingBrowserExtensionWebSocketPairingOpen(
                    until = model.until,
                    onStop = browserExtensionService::closeWebSocketPairingWindow,
                )

                is BrowserWebSocketPairingModel.Closed -> SettingBrowserExtensionWebSocketPairingClosed(
                    onOpen = browserExtensionService::openWebSocketPairingWindow
                        .takeIf { model.available },
                )
            }
        }
    }

@Composable
private fun SettingBrowserExtensionWebSocketPairingClosed(
    onOpen: (() -> Unit)?,
) {
    val minutes = BrowserProtocol.WEBSOCKET_PAIRING_WINDOW_MS.milliseconds.inWholeMinutes.toInt()
    LocalSettingPaneComponents.current.KgAction(
        icon = Icons.Outlined.AddLink,
        title = {
            Text(stringResource(Res.string.browser_extension_websocket_pair_title))
        },
        text = {
            Text(
                pluralStringResource(
                    Res.plurals.browser_extension_websocket_pair_text_plural,
                    minutes,
                    minutes,
                ),
            )
        },
        onClick = onOpen,
    )
}

@Composable
private fun SettingBrowserExtensionWebSocketPairingOpen(
    until: TimeMark,
    onStop: () -> Unit,
) {
    LocalSettingPaneComponents.current.KgAction(
        icon = Icons.Outlined.AddLink,
        title = {
            Text(stringResource(Res.string.browser_extension_websocket_pair_stop_title))
        },
        text = {
            Column {
                Text(stringResource(Res.string.browser_extension_websocket_pair_next))
                val timeLeft = rememberCountdownText(until)
                Text(
                    text = stringResource(Res.string.browser_extension_websocket_pair_open_text, timeLeft),
                    color = MaterialTheme.colorScheme.ok,
                )
            }
        },
        onClick = onStop,
    )
}

@Composable
private fun BrowserWebSocketStatusText(
    status: BrowserWebSocketStatus,
) {
    Text(
        text = stringResource(status.text, status.port.toString()),
        color = if (status.warning) {
            MaterialTheme.colorScheme.warning
        } else {
            MaterialTheme.colorScheme.ok
        },
    )
}

internal data class BrowserWebSocketSwitchModel(
    val checked: Boolean,
    /** The listener's state, while WebSocket is on and the agent reported it. */
    val status: BrowserWebSocketStatus?,
)

internal data class BrowserWebSocketStatus(
    val text: StringResource,
    val port: Int,
    val warning: Boolean,
)

internal sealed interface BrowserWebSocketPairingModel {
    /** @param available Whether the app serves WebSocket, so that the window can open. */
    data class Closed(
        val available: Boolean,
    ) : BrowserWebSocketPairingModel

    data class Open(
        val until: TimeMark,
    ) : BrowserWebSocketPairingModel
}

/** `null` while the app needs no CLI agent: WebSocket is relayed by it too. */
internal fun BrowserExtensionState.toWebSocketSwitchModel(): BrowserWebSocketSwitchModel? {
    if (!needsAgent) {
        return null
    }
    return BrowserWebSocketSwitchModel(
        checked = webSocket,
        status = webSocketListener
            ?.takeIf { webSocket }
            ?.toStatus(),
    )
}

internal fun BrowserExtensionState.toWebSocketPairingModel(): BrowserWebSocketPairingModel? {
    if (!needsAgent) {
        return null
    }
    return activeWebSocketPairingUntil
        ?.let(BrowserWebSocketPairingModel::Open)
        ?: BrowserWebSocketPairingModel.Closed(available = needsWebSocket)
}

/** `null` for a stopped listener, which says nothing the switch doesn't. */
internal fun BrowserWebSocketListener.toStatus(): BrowserWebSocketStatus? = when (status) {
    BrowserWebSocketListener.Status.LISTENING -> BrowserWebSocketStatus(
        text = Res.string.browser_extension_websocket_listening,
        port = port,
        warning = false,
    )

    BrowserWebSocketListener.Status.PORT_IN_USE -> BrowserWebSocketStatus(
        text = Res.string.browser_extension_websocket_port_in_use,
        port = port,
        warning = true,
    )

    BrowserWebSocketListener.Status.FAILED -> BrowserWebSocketStatus(
        text = Res.string.browser_extension_websocket_failed,
        port = port,
        warning = true,
    )

    BrowserWebSocketListener.Status.STOPPED -> null
}
