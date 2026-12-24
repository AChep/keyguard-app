package com.artemchep.keyguard.apple.gpgagent

import com.artemchep.keyguard.apple.core.AgentFilterActions
import com.artemchep.keyguard.apple.core.AgentFiltersSession
import com.artemchep.keyguard.apple.core.AgentFiltersSnapshot
import com.artemchep.keyguard.apple.core.agentFiltersFrame
import com.artemchep.keyguard.apple.core.CoreContext
import com.artemchep.keyguard.apple.lists.toSnapshot
import com.artemchep.keyguard.apple.core.KeyguardCancellable
import com.artemchep.keyguard.apple.core.collectOnMain
import com.artemchep.keyguard.apple.core.completeOnPop
import com.artemchep.keyguard.apple.core.newHeadlessStateFlowScope
import com.artemchep.keyguard.apple.core.sessionKoin
import com.artemchep.keyguard.apple.model.SettingOptionSnapshot
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.io.throwIfFatalOrCancellation
import com.artemchep.keyguard.common.model.AgentStatus
import com.artemchep.keyguard.common.model.VaultState
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.common.service.agent.AgentApprovalCachePolicy
import com.artemchep.keyguard.common.service.agent.AgentIpcAuthenticator
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.crypto.seedHex
import com.artemchep.keyguard.common.service.gpgagent.GpgAgentStatusService
import com.artemchep.keyguard.common.service.gpgagent.impl.GpgAgentRequestProcessorImpl
import com.artemchep.keyguard.common.service.logging.LogLevel
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.usecase.GetAgentApprovalTimeoutVariants
import com.artemchep.keyguard.common.usecase.GetGpgAgent
import com.artemchep.keyguard.common.usecase.GetGpgAgentApprovalCachePolicy
import com.artemchep.keyguard.common.usecase.GetGpgAgentApprovalTimeout
import com.artemchep.keyguard.common.usecase.GetGpgAgentApprovalWindow
import com.artemchep.keyguard.common.usecase.GetGpgAgentApprovalWindowVariants
import com.artemchep.keyguard.common.usecase.GetGpgAgentDisplayKeyNames
import com.artemchep.keyguard.common.usecase.GetGpgAgentFilter
import com.artemchep.keyguard.common.usecase.PutGpgAgent
import com.artemchep.keyguard.common.usecase.PutGpgAgentApprovalCachePolicy
import com.artemchep.keyguard.common.usecase.PutGpgAgentApprovalTimeout
import com.artemchep.keyguard.common.usecase.PutGpgAgentApprovalWindow
import com.artemchep.keyguard.common.usecase.PutGpgAgentDisplayKeyNames
import com.artemchep.keyguard.common.usecase.RemoveGpgUsageHistory
import com.artemchep.keyguard.common.util.useAndClear
import com.artemchep.keyguard.feature.gpgagent.filter.gpgAgentFiltersStateProducer
import com.artemchep.keyguard.feature.gpgagent.help.macosSandboxGpgAgentSetupCommand
import com.artemchep.keyguard.feature.gpgagent.history.GpgAgentHistoryItem
import com.artemchep.keyguard.feature.gpgagent.history.GpgAgentHistoryState
import com.artemchep.keyguard.feature.gpgagent.history.gpgAgentHistoryStateProducer
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.feature.home.settings.component.agentApprovalTimeoutTitle
import com.artemchep.keyguard.feature.home.settings.component.agentApprovalWindowTitle
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.res.*
import kotlin.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Main-app worker; construction alone never launches a helper in AutoFill. */
internal class GpgAgentController(
    private val ctx: CoreContext,
    private val runtime: GpgAgentRuntime = createGpgAgentRuntime(),
) {
    private val getEnabled: GetGpgAgent by lazy { ctx.koin.get() }
    private val putEnabled: PutGpgAgent by lazy { ctx.koin.get() }
    private val getApprovalWindow: GetGpgAgentApprovalWindow by lazy { ctx.koin.get() }
    private val getApprovalWindowVariants: GetGpgAgentApprovalWindowVariants by lazy { ctx.koin.get() }
    private val getApprovalCachePolicy: GetGpgAgentApprovalCachePolicy by lazy { ctx.koin.get() }
    private val getApprovalTimeout: GetGpgAgentApprovalTimeout by lazy { ctx.koin.get() }
    private val getApprovalTimeoutVariants: GetAgentApprovalTimeoutVariants by lazy { ctx.koin.get() }
    private val getFilter: GetGpgAgentFilter by lazy { ctx.koin.get() }
    private val requests = gpgAgentApprovalQueue(timeout = ::approvalTimeout)
    private val status = MutableStateFlow(GpgAgentStatusSnapshot.empty)
    private val retry = MutableStateFlow(0L)
    private val lifecycleMutex = Mutex()
    private var applier: Job? = null
    private var handle: GpgAgentRuntimeHandle? = null
    private var runScope: CoroutineScope? = null
    private var generation = 0L
    private var latestApprovalWindowVariants: List<Duration> = emptyList()
    private var latestApprovalTimeoutVariants: List<Duration> = emptyList()

    private suspend fun approvalTimeout() = getApprovalTimeout().first()

    fun startGpgAgentApplier() {
        if (applier != null) return
        applier = ctx.scope.launch {
            try {
                combine(getEnabled().distinctUntilChanged(), retry) { enabled, _ -> enabled }
                    .collectLatest { enabled ->
                        lifecycleMutex.withLock {
                            stop()
                            if (enabled) start()
                        }
                    }
            } finally {
                withContext(NonCancellable) {
                    lifecycleMutex.withLock { stop() }
                }
            }
        }
    }

    fun setGpgAgentEnabled(value: Boolean) {
        putEnabled(value).launchIn(ctx.scope)
    }

    fun retryGpgAgent() {
        retry.update { it + 1 }
    }

    private suspend fun start() {
        if (!runtime.isBinaryAvailable) {
            setStatus(GpgAgentRunState.UNSUPPORTED)
            return
        }
        setStatus(GpgAgentRunState.STARTING)
        val scope = CoroutineScope(
            ctx.backgroundScope.coroutineContext + SupervisorJob(ctx.scope.coroutineContext[Job]),
        )
        runScope = scope
        val thisGeneration = ++generation
        try {
            val di = ctx.koin
            val cryptoGenerator = di.get<CryptoGenerator>()
            val logger = di.get<LogRepository>()
            val processor = GpgAgentRequestProcessorImpl(
                logRepository = logger,
                crypto = di.get(),
                getVaultSession = di.get(),
                sessionAccess = di.get(),
                getGpgAgentApprovalWindow = getApprovalWindow,
                getGpgAgentApprovalCachePolicy = getApprovalCachePolicy,
                getGpgAgentFilter = getFilter,
                scope = scope,
                gpgPublicKeyRepository = di.get(),
                pendingUsageHistoryQueue = di.get(),
                sessionId = cryptoGenerator.seedHex(length = 16),
                json = di.get(),
                onApprovalRequest = { prompt ->
                    requests.request(prompt, deadline = prompt.expiresAt)
                },
                approvalTimeout = ::approvalTimeout,
            )
            scope.launch(Dispatchers.Main) {
                requests.denyWhenSessionEnds(di.get())
            }
            // The runtime owns a separate copy for its serving lifetime.
            handle = cryptoGenerator.seed(AgentIpcAuthenticator.TOKEN_SIZE).useAndClear { authToken ->
                runtime.start(
                    scope,
                    GpgAgentRuntimeConfig(
                        authToken = authToken,
                        processor = processor,
                        onTerminated = { diagnostic ->
                            ctx.scope.launch {
                                lifecycleMutex.withLock {
                                    if (generation == thisGeneration) {
                                        stop()
                                        setStatus(GpgAgentRunState.FAILED, diagnostic ?: startFailureText())
                                    }
                                }
                            }
                        },
                        log = { logger.post("GpgAgent", it, LogLevel.INFO) },
                    ),
                )
            }
            if (handle?.isRunning == true) {
                setStatus(GpgAgentRunState.READY)
            } else {
                stop()
                setStatus(GpgAgentRunState.FAILED, startFailureText())
            }
        } catch (e: Throwable) {
            stop()
            e.throwIfFatalOrCancellation()
            setStatus(GpgAgentRunState.FAILED, e.message?.takeIf { it.isNotBlank() } ?: startFailureText())
        }
    }

    private suspend fun stop() = withContext(NonCancellable + Dispatchers.Main) {
        generation++
        val previousScope = runScope
        handle?.stop()
        handle = null
        previousScope?.cancel()
        runScope = null
        requests.denyAll()
        setStatus(GpgAgentRunState.STOPPED)
        // A restart must wait until the old helper releases its lifecycle lock
        // and socket. Cancellation alone would race the next startup.
        previousScope?.coroutineContext?.get(Job)?.cancelAndJoin()
        Unit
    }

    private fun setStatus(state: GpgAgentRunState, diagnostic: String? = null) {
        val socket = handle?.agentSocket ?: runtime.agentSocket
        status.value = GpgAgentStatusSnapshot(
            running = state == GpgAgentRunState.READY,
            enabled = false, // Projected from the persisted preference by the observer.
            state = state,
            gpgHome = handle?.gpgHome ?: runtime.gpgHome,
            agentSocket = socket,
            setupCommand = socket?.let(::macosSandboxGpgAgentSetupCommand),
            diagnostic = diagnostic,
        )
        ctx.koin.getOrNull<GpgAgentStatusService>()?.set(
            when (state) {
                GpgAgentRunState.UNSUPPORTED -> AgentStatus.Unsupported
                GpgAgentRunState.STOPPED -> AgentStatus.Stopped
                GpgAgentRunState.STARTING -> AgentStatus.Starting
                GpgAgentRunState.READY -> AgentStatus.Ready
                GpgAgentRunState.FAILED -> AgentStatus.Failed
            },
        )
    }

    private suspend fun startFailureText(): String {
        val context = ctx.koin.get<LeContext>()
        val protocol = textResource(Res.string.protocol_gpg, context)
        return textResource(Res.string.error_failed_agent_start, context, protocol)
    }

    fun observeGpgAgentStatus(onChange: (GpgAgentStatusSnapshot) -> Unit): KeyguardCancellable =
        ctx.launchObserver {
            combine(getEnabled(), status) { enabled, value ->
                val socket = value.agentSocket ?: runtime.agentSocket
                value.copy(
                    enabled = enabled,
                    state = if (!runtime.isBinaryAvailable) GpgAgentRunState.UNSUPPORTED else value.state,
                    gpgHome = value.gpgHome ?: runtime.gpgHome,
                    agentSocket = socket,
                    setupCommand = socket?.let(::macosSandboxGpgAgentSetupCommand),
                )
            }.collectOnMain(onChange)
        }

    fun observeGpgAgentRequests(onChange: (List<GpgAgentRequestSnapshot>) -> Unit): KeyguardCancellable =
        ctx.launchObserver { requests.requests.collectOnMain(onChange) }

    fun resolveGpgAgentRequest(id: String, approved: Boolean) = requests.resolve(id, approved)

    fun observeGpgAgentSettings(onChange: (GpgAgentSettingsSnapshot) -> Unit): KeyguardCancellable =
        ctx.launchObserver {
            val context = ctx.koin.get<LeContext>()
            val approvals = combine(getApprovalWindow(), getApprovalWindowVariants(), getApprovalCachePolicy()) {
                    window, variants, policy -> Triple(window, variants, policy)
            }
            val timeouts = combine(getApprovalTimeout(), getApprovalTimeoutVariants()) {
                    timeout, variants -> timeout to variants
            }
            combine(
                getEnabled(),
                approvals,
                timeouts,
                ctx.koin.get<GetGpgAgentDisplayKeyNames>()(),
                getFilter(),
            ) { enabled, approval, approvalTimeout, displayNames, filter ->
                val (window, variants, policy) = approval
                val (timeout, timeoutVariants) = approvalTimeout
                val snapshot = GpgAgentSettingsSnapshot(
                    loaded = true,
                    enabled = enabled,
                    approvalWindowTitle = agentApprovalWindowTitle(window, context),
                    approvalWindowOptions = variants.map { duration ->
                        SettingOptionSnapshot(
                            id = duration.inWholeMilliseconds.toString(),
                            title = agentApprovalWindowTitle(duration, context),
                            selected = duration == window,
                        )
                    },
                    approvalTimeoutTitle = agentApprovalTimeoutTitle(timeout, context),
                    approvalTimeoutOptions = timeoutVariants.map { duration ->
                        SettingOptionSnapshot(
                            id = duration.inWholeMilliseconds.toString(),
                            title = agentApprovalTimeoutTitle(duration, context),
                            selected = duration == timeout,
                        )
                    },
                    approvalCachePolicyTitle = approvalCachePolicyTitle(policy, context),
                    approvalCachePolicyOptions = AgentApprovalCachePolicy.entries.map { candidate ->
                        SettingOptionSnapshot(
                            id = candidate.storageKey,
                            title = approvalCachePolicyTitle(candidate, context),
                            selected = candidate == policy,
                        )
                    },
                    displayKeyNames = displayNames,
                    filterActive = filter.normalize().isActive,
                )
                Triple(variants, timeoutVariants, snapshot)
            }.collectOnMain { (variants, timeoutVariants, snapshot) ->
                latestApprovalWindowVariants = variants
                latestApprovalTimeoutVariants = timeoutVariants
                onChange(snapshot)
            }
        }

    fun setGpgAgentApprovalWindow(optionId: String) {
        val duration = latestApprovalWindowVariants
            .firstOrNull { it.inWholeMilliseconds.toString() == optionId }
            ?: return
        requests.denyAll()
        ctx.koin.get<PutGpgAgentApprovalWindow>()(duration).launchIn(ctx.scope)
    }

    fun setGpgAgentApprovalTimeout(optionId: String) {
        val duration = latestApprovalTimeoutVariants
            .firstOrNull { it.inWholeMilliseconds.toString() == optionId }
            ?: return
        ctx.koin.get<PutGpgAgentApprovalTimeout>()(duration).launchIn(ctx.scope)
    }

    fun setGpgAgentApprovalCachePolicy(optionId: String) {
        val policy = AgentApprovalCachePolicy.entries.firstOrNull { it.storageKey == optionId } ?: return
        requests.denyAll()
        ctx.koin.get<PutGpgAgentApprovalCachePolicy>()(policy).launchIn(ctx.scope)
    }

    fun setGpgAgentDisplayKeyNames(value: Boolean) {
        ctx.koin.get<PutGpgAgentDisplayKeyNames>()(value).launchIn(ctx.scope)
    }

    private suspend fun approvalCachePolicyTitle(policy: AgentApprovalCachePolicy, context: LeContext): String =
        textResource(
            when (policy) {
                AgentApprovalCachePolicy.Connection -> Res.string.pref_item_agent_approval_scope_connection
                AgentApprovalCachePolicy.Process -> Res.string.pref_item_agent_approval_scope_process
                AgentApprovalCachePolicy.Application -> Res.string.pref_item_agent_approval_scope_application
                AgentApprovalCachePolicy.ApplicationAndTerminalSession ->
                    Res.string.pref_item_agent_approval_scope_application_and_terminal_session
            },
            context,
        )

    fun makeGpgAgentFiltersSession(): AgentFiltersSession = AgentFiltersSession { publish, complete ->
        ctx.launchSessionObserver(
            onLocked = { publish(AgentFiltersSnapshot.empty, AgentFilterActions()) },
            onTeardown = { publish(AgentFiltersSnapshot.empty, AgentFilterActions()) },
        ) { state ->
            val producerScope = this
            val interceptor = producerScope.completeOnPop(ctx.scope, complete)
            val producerFlow = with(state.sessionKoin) {
                ctx.koin.newHeadlessStateFlowScope("gpg_agent_filters", producerScope, interceptor)
                    .gpgAgentFiltersStateProducer(
                        filterContext = get(),
                        getCipherFilters = get(),
                        getGpgAgentFilter = get(),
                        putGpgAgentFilter = get(),
                        getCiphers = get(),
                        getAccounts = get(),
                        getProfiles = get(),
                        getTags = get(),
                        getFolders = get(),
                        getCollections = get(),
                        getOrganizations = get(),
                    )
            }
            producerFlow
                .map { loadable ->
                    val state = loadable.getOrNull()
                    // Saving changes which keys the agent serves; deny the requests waiting on the old set.
                    val save = state?.onSave?.let { onSave ->
                        {
                            requests.denyAll()
                            onSave()
                        }
                    }
                    agentFiltersFrame(state?.filters, state?.count, save, state?.onReset)
                }
                .collectOnMain { (snapshot, actions) -> publish(snapshot, actions) }
        }
    }

    fun observeGpgAgentHistory(onChange: (GpgAgentHistorySnapshot) -> Unit): KeyguardCancellable =
        ctx.launchSessionObserver(onLocked = { onChange(GpgAgentHistorySnapshot.empty) }) { state ->
            val producerScope = this
            with(state.sessionKoin) {
                ctx.koin.newHeadlessStateFlowScope("gpg_agent_history", producerScope)
                    .gpgAgentHistoryStateProducer(
                        cipherId = null,
                        getGpgUsageHistory = get(),
                        removeGpgUsageHistory = get(),
                        getCiphers = get(),
                        dateFormatter = get(),
                        confirmationRouteFactory = get(),
                        json = get(),
                    )
            }.map { it.getOrNull().toHistorySnapshot() }.collectOnMain(onChange)
        }

    fun clearGpgAgentHistory() {
        ctx.backgroundScope.launch {
            val state = ctx.currentState() as? VaultState.Main ?: return@launch
            state.sessionKoin.get<RemoveGpgUsageHistory>()().launchIn(this)
        }
    }
}

internal fun GpgAgentHistoryState?.toHistorySnapshot(): GpgAgentHistorySnapshot {
    this ?: return GpgAgentHistorySnapshot.empty
    val items = items.map { item ->
        when (item) {
            is GpgAgentHistoryItem.Section -> GpgAgentHistoryItemSnapshot(
                id = item.id,
                kind = GpgAgentHistoryItemKind.SECTION,
                caller = item.text.orEmpty(),
                description = "",
                date = null,
                responseText = "",
                request = null,
                response = null,
            )
            is GpgAgentHistoryItem.Value -> GpgAgentHistoryItemSnapshot(
                id = item.id,
                kind = GpgAgentHistoryItemKind.VALUE,
                caller = item.caller,
                description = item.description,
                date = item.formattedDate,
                responseText = item.responseText,
                request = item.request.name,
                response = item.response.name,
                details = item.details.toSnapshot(),
            )
        }
    }
    return GpgAgentHistorySnapshot(true, subtitle, items, canClear = options.isNotEmpty())
}
