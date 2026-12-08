package com.artemchep.keyguard.feature.home.settings.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloseFullscreen
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.AgentStatus
import com.artemchep.keyguard.common.service.browser.BrowserExtensionService
import com.artemchep.keyguard.common.service.cli.CliService
import com.artemchep.keyguard.common.service.environment.EnvironmentMcp
import com.artemchep.keyguard.common.usecase.GetCloseToTray
import com.artemchep.keyguard.common.usecase.GetGpgAgent
import com.artemchep.keyguard.common.usecase.GetGpgAgentStatus
import com.artemchep.keyguard.common.usecase.GetSshAgent
import com.artemchep.keyguard.common.usecase.GetSshAgentStatus
import com.artemchep.keyguard.common.usecase.PutCloseToTray
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.feature.home.settings.KgSwitch
import com.artemchep.keyguard.feature.home.settings.LocalSettingPaneComponents
import com.artemchep.keyguard.feature.home.settings.browser.BrowserExtensionSettingsRoute
import com.artemchep.keyguard.feature.home.settings.cli.CliSettingsRoute
import com.artemchep.keyguard.feature.home.settings.environments.EnvironmentsMcpSettingsRoute
import com.artemchep.keyguard.feature.home.settings.gpg.GpgSettingsRoute
import com.artemchep.keyguard.feature.home.settings.ssh.SshSettingsRoute
import com.artemchep.keyguard.feature.home.vault.component.SmartBadge
import com.artemchep.keyguard.feature.home.vault.component.SmartBadgeListContainer
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.ExpandedIfNotEmpty
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.icons.KeyguardGpgKey
import com.artemchep.keyguard.ui.icons.KeyguardSshKey
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.core.scope.Scope

/** A service that runs only while Keyguard does, so quitting it stops the service. */
private enum class CloseToTrayService(
    val route: Route,
    val icon: ImageVector,
    val title: StringResource,
    /** Fills the placeholder of the [title], if it has one. */
    val titleArg: StringResource? = null,
) {
    BrowserExtension(
        route = BrowserExtensionSettingsRoute,
        icon = Icons.Outlined.Extension,
        title = Res.string.browser_extension_title,
    ),
    SshAgent(
        route = SshSettingsRoute,
        icon = Icons.Outlined.KeyguardSshKey,
        title = Res.string.agent_title,
        titleArg = Res.string.protocol_ssh,
    ),
    GpgAgent(
        route = GpgSettingsRoute,
        icon = Icons.Outlined.KeyguardGpgKey,
        title = Res.string.agent_title,
        titleArg = Res.string.protocol_gpg,
    ),
    Cli(
        route = CliSettingsRoute,
        icon = Icons.Outlined.Terminal,
        title = Res.string.cli_title,
    ),
    EnvironmentsMcp(
        route = EnvironmentsMcpSettingsRoute,
        icon = Icons.Outlined.Code,
        title = Res.string.protocol_mcp,
    ),
}

fun settingCloseToTrayProvider(
    koinScope: Scope,
) = platformSettingProvider(listOf(Platform.Desktop::class)) {
    settingCloseToTrayProvider(
        getCloseToTray = koinScope.get(),
        putCloseToTray = koinScope.get(),
        enabledServices = closeToTrayEnabledServices(koinScope),
        windowCoroutineScope = koinScope.get(),
    )
}

private fun settingCloseToTrayProvider(
    getCloseToTray: GetCloseToTray,
    putCloseToTray: PutCloseToTray,
    enabledServices: Flow<List<CloseToTrayService>>,
    windowCoroutineScope: WindowCoroutineScope,
): SettingComponent = combine(
    getCloseToTray(),
    enabledServices,
) { closeToTray, services ->
    val onCheckedChange = { shouldCloseToTray: Boolean ->
        putCloseToTray(shouldCloseToTray)
            .launchIn(windowCoroutineScope)
        Unit
    }

    SettingIi(
        search = SettingIi.Search(
            group = "ux",
            tokens = listOf(
                "close",
                "tray",
                "taskbar",
            ),
        ),
    ) {
        SettingCloseToTray(
            checked = closeToTray,
            // Without the tray, closing the window quits the app and the services with it.
            stoppedServices = if (closeToTray) emptyList() else services,
            onCheckedChange = onCheckedChange,
        )
    }
}

private fun closeToTrayEnabledServices(
    koinScope: Scope,
): Flow<List<CloseToTrayService>> {
    // Builds without a service do not register it.
    val browserExtensionFlow = if (browserExtensionPlatformClasses.includesCurrentPlatform()) {
        koinScope.get<BrowserExtensionService>().state
            .map { it.supported && it.enabled }
    } else {
        flowOf(false)
    }
    val cliFlow = if (cliPlatformClasses.includesCurrentPlatform()) {
        koinScope.get<CliService>().state
            .map { it.supported && it.enabled }
    } else {
        flowOf(false)
    }
    val environmentsMcpFlow = if (environmentsPlatformClasses.includesCurrentPlatform()) {
        koinScope.get<EnvironmentMcp>().state
            .map { it.enabled }
    } else {
        flowOf(false)
    }
    val serviceFlows = listOf(
        CloseToTrayService.BrowserExtension to browserExtensionFlow,
        CloseToTrayService.SshAgent to agentRunsFlow(
            enabled = koinScope.get<GetSshAgent>()(),
            status = koinScope.get<GetSshAgentStatus>()(),
        ),
        CloseToTrayService.GpgAgent to agentRunsFlow(
            enabled = koinScope.get<GetGpgAgent>()(),
            status = koinScope.get<GetGpgAgentStatus>()(),
        ),
        CloseToTrayService.Cli to cliFlow,
        CloseToTrayService.EnvironmentsMcp to environmentsMcpFlow,
    )
    return combine(
        serviceFlows.map { (service, enabledFlow) ->
            enabledFlow.map { enabled -> service.takeIf { enabled } }
        },
    ) { services -> services.filterNotNull() }
        .distinctUntilChanged()
}

/** An agent this build can not run stops nothing when the app quits. */
private fun agentRunsFlow(
    enabled: Flow<Boolean>,
    status: Flow<AgentStatus>,
): Flow<Boolean> = combine(enabled, status) { isEnabled, agentStatus ->
    isEnabled && agentStatus != AgentStatus.Unsupported
}

@Composable
private fun SettingCloseToTray(
    checked: Boolean,
    stoppedServices: List<CloseToTrayService>,
    onCheckedChange: ((Boolean) -> Unit)?,
) {
    LocalSettingPaneComponents.current.KgSwitch(
        icon = Icons.Outlined.CloseFullscreen,
        title = stringResource(Res.string.pref_item_close_to_tray_title),
        checked = checked,
        onCheckedChange = onCheckedChange,
        footer = {
            ExpandedIfNotEmpty(
                valueOrNull = stoppedServices.takeIf { it.isNotEmpty() },
            ) { services ->
                SettingCloseToTrayStoppedServices(
                    services = services,
                )
            }
        },
    )
}

@Composable
private fun SettingCloseToTrayStoppedServices(
    services: List<CloseToTrayService>,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = getSettingsTextStartPadding(),
                end = Dimens.contentPadding,
            )
            .padding(
                top = 4.dp,
                bottom = 8.dp,
            ),
    ) {
        Text(
            text = stringResource(Res.string.pref_item_close_to_tray_services_text),
            style = MaterialTheme.typography.bodyMedium,
            color = LocalContentColor.current
                .combineAlpha(MediumEmphasisAlpha),
        )
        val navigationController by rememberUpdatedState(LocalNavigationController.current)
        SmartBadgeListContainer(
            modifier = Modifier.padding(top = 8.dp),
        ) {
            services.forEach { service ->
                SettingCloseToTrayServiceBadge(
                    service = service,
                    onClick = {
                        val intent = NavigationIntent.NavigateToRoute(service.route)
                        navigationController.queue(intent)
                    },
                )
            }
        }
    }
}

@Composable
private fun SettingCloseToTrayServiceBadge(
    service: CloseToTrayService,
    onClick: () -> Unit,
) {
    SmartBadge(
        icon = {
            Icon(
                imageVector = service.icon,
                contentDescription = null,
            )
        },
        title = service.title(),
        text = stringResource(Res.string.enabled),
        onClick = onClick,
    )
}

@Composable
private fun CloseToTrayService.title(): String = titleArg
    ?.let { arg -> stringResource(title, stringResource(arg)) }
    ?: stringResource(title)
