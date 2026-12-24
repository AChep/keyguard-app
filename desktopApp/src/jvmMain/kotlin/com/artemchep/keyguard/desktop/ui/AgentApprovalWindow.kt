package com.artemchep.keyguard.desktop.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ApplicationScope
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.service.agent.AgentApprovalCenter
import com.artemchep.keyguard.common.service.agent.AgentPrompt
import com.artemchep.keyguard.common.service.browser.BrowserExtensionService
import com.artemchep.keyguard.common.service.browser.BrowserOperation
import com.artemchep.keyguard.common.service.cli.CliService
import com.artemchep.keyguard.common.service.environment.EnvironmentAccess
import com.artemchep.keyguard.common.service.environment.EnvironmentRepository
import com.artemchep.keyguard.common.service.logging.LogLevel
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.service.passkey.PasskeyApprovals
import com.artemchep.keyguard.feature.agent.rememberAgentRequestUiState
import com.artemchep.keyguard.feature.gpgagent.GpgAgentApprovalContent
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.sshagent.SshAgentApprovalContent
import com.artemchep.keyguard.platform.lifecycle.LePlatformLifecycleProvider
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.agent_title
import com.artemchep.keyguard.res.browser_extension_approval_title
import com.artemchep.keyguard.res.browser_extension_approval_unlock_reason
import com.artemchep.keyguard.res.environments_approval_title
import com.artemchep.keyguard.res.gpg_client_request
import com.artemchep.keyguard.res.passkeys
import com.artemchep.keyguard.res.protocol_gpg
import com.artemchep.keyguard.res.protocol_ssh
import com.artemchep.keyguard.res.ssh_client_request
import org.jetbrains.compose.resources.stringResource

private const val TAG = "AgentApprovalWindow"

/**
 * The one window that shows the approval prompts of every agent, one at
 * a time, so concurrent prompts never cover each other.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun ApplicationScope.AgentApprovalWindow(
    processLifecycleProvider: LePlatformLifecycleProvider,
    center: AgentApprovalCenter,
    environmentRepository: EnvironmentRepository,
    environmentAccess: EnvironmentAccess,
    cli: CliService,
    browser: BrowserExtensionService,
    passkeys: PasskeyApprovals,
    logRepository: LogRepository,
) {
    val suspended by center.suspended.collectAsState()
    val requestUiState = rememberAgentRequestUiState(
        pending = center.pending,
        idOf = AgentPrompt::id,
        expiresAtOf = AgentPrompt::expiresAt,
        respond = center::respond,
        logType = "agent",
    ) ?: return
    // The window names the agent of the shown prompt, and keeps that
    // name through the pause before the next prompt.
    val shown = (requestUiState as? Loadable.Ok)?.value?.request
    var lastShown by remember { mutableStateOf(shown) }
    SideEffect {
        if (shown != null) lastShown = shown
    }
    // A pause always follows a shown prompt, so there is always one to name.
    val named = shown ?: lastShown
    // Off screen while the operating system verifies the user: Windows Hello
    // must not be covered by, or lose focus to, this always-on-top window.
    // The queue above keeps running.
    if (named == null || suspended) return
    // A trace of each prompt the window takes up, so the logs tell a prompt
    // that never got here from a window that could not show it.
    LaunchedEffect(shown?.id) {
        val prompt = shown ?: return@LaunchedEffect
        logRepository.post(TAG, "Showing a ${prompt::class.simpleName} approval prompt [${prompt.id}]", LogLevel.INFO)
    }
    val chrome = agentPromptChrome(named)
    AgentRequestWindow(
        processLifecycleProvider = processLifecycleProvider,
        requestUiState = requestUiState,
        title = chrome.title,
        authReason = chrome.authReason,
        focusTag = TAG,
    ) { prompt, onDecision ->
        AgentPromptContent(
            prompt = prompt,
            environmentRepository = environmentRepository,
            environmentAccess = environmentAccess,
            cli = cli,
            browser = browser,
            passkeys = passkeys,
            onDecision = onDecision,
        )
    }
}

/** The body of the [prompt]. */
@Composable
private fun AgentPromptContent(
    prompt: AgentPrompt,
    environmentRepository: EnvironmentRepository,
    environmentAccess: EnvironmentAccess,
    cli: CliService,
    browser: BrowserExtensionService,
    passkeys: PasskeyApprovals,
    onDecision: (approved: Boolean, reason: String) -> Unit,
) {
    when (prompt) {
        is AgentPrompt.Ssh -> SshAgentApprovalContent(
            request = prompt.request,
            onDecision = onDecision,
        )

        is AgentPrompt.Gpg -> GpgAgentApprovalContent(
            request = prompt.request,
            onDecision = onDecision,
        )

        is AgentPrompt.Environment -> EnvironmentApprovalPrompt(
            repository = environmentRepository,
            access = environmentAccess,
            request = prompt.request,
            onDecision = onDecision,
        )

        is AgentPrompt.Cli -> CliApprovalPrompt(
            service = cli,
            request = prompt.request,
            onDecision = onDecision,
        )

        is AgentPrompt.Browser -> BrowserApprovalPrompt(
            service = browser,
            request = prompt.request,
            onDecision = onDecision,
        )

        is AgentPrompt.Passkey -> PasskeyApprovalPrompt(
            approvals = passkeys,
            request = prompt.request,
            onDecision = onDecision,
        )

        // No agent tracks a sample, so it goes to services that change nothing.
        is AgentPrompt.Sample -> AgentPromptContent(
            prompt = prompt.prompt,
            environmentRepository = environmentRepository,
            // A sample names no environment, so it needs no access to one.
            environmentAccess = environmentAccess,
            cli = SampleCliService,
            browser = SampleBrowserExtensionService,
            passkeys = SamplePasskeyApprovals,
            onDecision = onDecision,
        )
    }
}

private class AgentPromptChrome(
    val title: String,
    val authReason: TextHolder,
)

@Composable
private fun agentPromptChrome(prompt: AgentPrompt): AgentPromptChrome = when (prompt) {
    is AgentPrompt.Ssh -> AgentPromptChrome(
        title = stringResource(Res.string.agent_title, stringResource(Res.string.protocol_ssh)),
        authReason = TextHolder.Res(Res.string.ssh_client_request),
    )

    is AgentPrompt.Gpg -> AgentPromptChrome(
        title = stringResource(Res.string.agent_title, stringResource(Res.string.protocol_gpg)),
        authReason = TextHolder.Res(Res.string.gpg_client_request),
    )

    is AgentPrompt.Cli,
    is AgentPrompt.Environment,
    -> AgentPromptChrome(
        title = stringResource(Res.string.environments_approval_title),
        authReason = TextHolder.Res(Res.string.environments_approval_title),
    )

    is AgentPrompt.Browser -> AgentPromptChrome(
        title = stringResource(Res.string.browser_extension_approval_title),
        authReason = when (prompt.request.operation) {
            BrowserOperation.Unlock -> TextHolder.Res(Res.string.browser_extension_approval_unlock_reason)
            else -> TextHolder.Res(Res.string.browser_extension_approval_title)
        },
    )

    is AgentPrompt.Passkey -> AgentPromptChrome(
        title = stringResource(Res.string.passkeys),
        authReason = TextHolder.Value(prompt.request.rpId),
    )

    is AgentPrompt.Sample -> agentPromptChrome(prompt.prompt)
}
