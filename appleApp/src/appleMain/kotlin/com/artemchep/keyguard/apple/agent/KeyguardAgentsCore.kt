package com.artemchep.keyguard.apple.agent

import com.artemchep.keyguard.apple.KeyguardCore
import com.artemchep.keyguard.apple.cli.CliApprovalSnapshot
import com.artemchep.keyguard.apple.cli.CliSession
import com.artemchep.keyguard.apple.cli.observeCliApprovals
import com.artemchep.keyguard.apple.cli.resolveCliRequest
import com.artemchep.keyguard.apple.core.AgentFiltersSession
import com.artemchep.keyguard.apple.core.CoreControllers
import com.artemchep.keyguard.apple.core.KeyguardCancellable
import com.artemchep.keyguard.apple.environments.EnvironmentApprovalSnapshot
import com.artemchep.keyguard.apple.environments.EnvironmentsSession
import com.artemchep.keyguard.apple.environments.observeEnvironmentApprovals
import com.artemchep.keyguard.apple.environments.resolveEnvironmentRequest
import com.artemchep.keyguard.apple.gpgagent.GpgAgentHistorySnapshot
import com.artemchep.keyguard.apple.gpgagent.GpgAgentRequestSnapshot
import com.artemchep.keyguard.apple.gpgagent.GpgAgentSettingsSnapshot
import com.artemchep.keyguard.apple.gpgagent.GpgAgentStatusSnapshot
import com.artemchep.keyguard.apple.gpgtools.GpgToolsSession
import com.artemchep.keyguard.apple.lists.CliAgentHistorySession
import com.artemchep.keyguard.apple.lists.SshAgentHistorySession
import com.artemchep.keyguard.apple.sshagent.SshAgentRequestSnapshot
import com.artemchep.keyguard.apple.sshagent.SshAgentSettingsSnapshot
import com.artemchep.keyguard.apple.sshagent.SshAgentStatusSnapshot
import com.artemchep.keyguard.common.service.environment.EnvironmentAccess

/**
 * The SSH and GPG agents, GPG tools, the CLI agent and environments. Reached through
 * [KeyguardCore.agents].
 */
@Suppress("TooManyFunctions") // One Swift-facing forwarder per bridge action.
class KeyguardAgentsCore internal constructor(
    private val controllers: CoreControllers,
) {
    private val context get() = controllers.context
    private val sshAgentController get() = controllers.sshAgentController
    private val cliAgentController get() = controllers.cliAgentController
    private val gpgAgentController get() = controllers.gpgAgentController
    private val navigationStackController get() = controllers.navigationStackController
    private val readOnlyListsController get() = controllers.readOnlyListsController

    // SSH agent

    /** Starts and stops the agent with its setting. Main app only: the AutoFill extension must never spawn it. */
    fun startSshAgentApplier() = sshAgentController.startSshAgentApplier()

    fun setSshAgentEnabled(value: Boolean) = sshAgentController.setSshAgentEnabled(value)

    fun observeSshAgentRequests(
        onChange: (List<SshAgentRequestSnapshot>) -> Unit,
    ): KeyguardCancellable = sshAgentController.observeSshAgentRequests(onChange)

    fun resolveSshAgentRequest(id: String, approved: Boolean) = sshAgentController.resolveSshAgentRequest(id, approved)

    fun observeSshAgentStatus(
        onChange: (SshAgentStatusSnapshot) -> Unit,
    ): KeyguardCancellable = sshAgentController.observeSshAgentStatus(onChange)

    /** Starts and stops the agent of the CLI and the environments with their settings. Main app only. */
    fun startCliAgentApplier() = cliAgentController.start()

    // GPG agent

    /** Starts and stops the agent with its setting. Main app only: the AutoFill extension must never spawn it. */
    fun startGpgAgentApplier() = gpgAgentController.startGpgAgentApplier()

    fun setGpgAgentEnabled(value: Boolean) = gpgAgentController.setGpgAgentEnabled(value)

    fun retryGpgAgent() = gpgAgentController.retryGpgAgent()

    fun observeGpgAgentRequests(
        onChange: (List<GpgAgentRequestSnapshot>) -> Unit,
    ): KeyguardCancellable = gpgAgentController.observeGpgAgentRequests(onChange)

    fun resolveGpgAgentRequest(id: String, approved: Boolean) = gpgAgentController.resolveGpgAgentRequest(id, approved)

    fun observeGpgAgentStatus(
        onChange: (GpgAgentStatusSnapshot) -> Unit,
    ): KeyguardCancellable = gpgAgentController.observeGpgAgentStatus(onChange)

    fun observeGpgAgentSettings(
        onChange: (GpgAgentSettingsSnapshot) -> Unit,
    ): KeyguardCancellable = gpgAgentController.observeGpgAgentSettings(onChange)

    fun setGpgAgentApprovalWindow(optionId: String) = gpgAgentController.setGpgAgentApprovalWindow(optionId)

    fun setGpgAgentApprovalTimeout(optionId: String) = gpgAgentController.setGpgAgentApprovalTimeout(optionId)

    fun setGpgAgentApprovalCachePolicy(optionId: String) = gpgAgentController.setGpgAgentApprovalCachePolicy(optionId)

    fun setGpgAgentDisplayKeyNames(value: Boolean) = gpgAgentController.setGpgAgentDisplayKeyNames(value)

    fun makeGpgAgentFiltersSession(): AgentFiltersSession =
        gpgAgentController.makeGpgAgentFiltersSession()

    fun observeGpgAgentHistory(
        onChange: (GpgAgentHistorySnapshot) -> Unit,
    ): KeyguardCancellable = gpgAgentController.observeGpgAgentHistory(onChange)

    /** Clears without asking; confirm with the user first. */
    fun clearGpgAgentHistory() = gpgAgentController.clearGpgAgentHistory()

    fun makeEnvironmentsSession(): EnvironmentsSession = EnvironmentsSession(context).apply {
        navigationInterceptorProvider = { navigationStackController.interceptor(it) }
    }

    fun observeEnvironmentApprovals(onChange: (List<EnvironmentApprovalSnapshot>) -> Unit): KeyguardCancellable =
        context.observeEnvironmentApprovals(onChange)

    fun provideEnvironmentDirectoryGrant(path: String, bookmark: String) =
        context.koin.get<EnvironmentAccess>().provideDirectoryGrant(path, bookmark)

    fun resolveEnvironmentRequest(id: String, approved: Boolean) =
        context.resolveEnvironmentRequest(id, approved) { navigationStackController.interceptor(it) }

    fun makeCliSession(): CliSession = CliSession(context)

    fun observeCliApprovals(onChange: (List<CliApprovalSnapshot>) -> Unit): KeyguardCancellable =
        context.observeCliApprovals(onChange)

    fun resolveCliRequest(id: String, approved: Boolean) =
        context.resolveCliRequest(id, approved) { navigationStackController.interceptor(it) }

    fun makeGpgToolsSession(): GpgToolsSession = GpgToolsSession(context).apply {
        navigationInterceptorProvider = { navigationStackController.interceptor(it) }
    }

    /** History of the cipher [cipherId], or of every cipher when `null`. */
    fun makeSshAgentHistorySession(cipherId: String?): SshAgentHistorySession =
        readOnlyListsController.makeSshAgentHistorySession(cipherId)

    /**
     * Request log of the CLI agent: the [client] (`CLI`, `MCP` or `ENV`) log, or
     * the log of the environment [cipherId] across all clients.
     */
    fun makeCliAgentHistorySession(client: String?, cipherId: String?): CliAgentHistorySession =
        readOnlyListsController.makeCliAgentHistorySession(client, cipherId)

    /** Clears the [client] log without asking; confirm with the user first. */
    fun clearCliAgentHistory(client: String) = readOnlyListsController.clearCliAgentHistory(client)

    // SSH agent settings

    fun observeSshAgentSettings(
        onChange: (SshAgentSettingsSnapshot) -> Unit,
    ): KeyguardCancellable = sshAgentController.observeSshAgentSettings(onChange)

    fun setSshAgentApprovalWindow(optionId: String) = sshAgentController.setSshAgentApprovalWindow(optionId)

    fun setSshAgentApprovalTimeout(optionId: String) = sshAgentController.setSshAgentApprovalTimeout(optionId)

    fun setAgentHistoryRetention(optionId: String) = sshAgentController.setAgentHistoryRetention(optionId)

    fun setSshAgentDisplayKeyNames(value: Boolean) = sshAgentController.setSshAgentDisplayKeyNames(value)

    fun makeSshAgentFiltersSession(): AgentFiltersSession =
        sshAgentController.makeSshAgentFiltersSession()
}
