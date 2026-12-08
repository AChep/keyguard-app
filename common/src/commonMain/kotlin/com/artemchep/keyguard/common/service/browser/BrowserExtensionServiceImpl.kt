package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.agent.AGENT_APPROVAL_PROMPT_TIMEOUT
import com.artemchep.keyguard.common.service.agent.AgentApprovalCacheConfigProvider
import com.artemchep.keyguard.common.service.agent.AgentApprovalCachePolicy
import com.artemchep.keyguard.common.service.agent.AgentDuplex
import com.artemchep.keyguard.common.service.agent.AgentDuplexChannel
import com.artemchep.keyguard.common.service.agent.CallerIdentity
import com.artemchep.keyguard.common.service.agent.fixedAgentApprovalCacheConfig
import com.artemchep.keyguard.common.service.cli.agent.CliAgentAnswer
import com.artemchep.keyguard.common.service.cli.agent.CliAgentMessages
import com.artemchep.keyguard.common.service.cli.agent.CliAgentPacketSession
import com.artemchep.keyguard.common.service.cli.agent.CliAgentUsageRecorder
import com.artemchep.keyguard.common.service.cli.agent.awaitRevision
import com.artemchep.keyguard.common.service.cli.agent.cliAgentError
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.service.session.BrowserExtensionSessionAccess
import com.artemchep.keyguard.common.service.tld.TldService
import com.artemchep.keyguard.common.usecase.GetBrowserExtensionEnabled
import com.artemchep.keyguard.common.usecase.GetBrowserExtensionRemovedConnectors
import com.artemchep.keyguard.common.usecase.GetBrowserExtensionWebSocket
import com.artemchep.keyguard.common.usecase.GetVaultSession
import com.artemchep.keyguard.common.usecase.PutBrowserExtensionEnabled
import com.artemchep.keyguard.common.usecase.PutBrowserExtensionRemovedConnectors
import com.artemchep.keyguard.common.usecase.PutBrowserExtensionWebSocket
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserOrigin
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserProtocol
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserTransport
import com.artemchep.keyguard.feature.generator.PasswordGeneratorConfigReader
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Serves the browser extensions that the CLI agent relays: each accepted
 * [stream][open] becomes a [BrowserSession]. App-scoped, so that extensions
 * learn the vault's state and ask to unlock it while it is locked. Inert until
 * the platform runtime reports the integration as
 * [supported][configureRuntime] and the user turns it on.
 */
@Suppress("LongParameterList", "TooManyFunctions") // One dependency per concern of the sessions.
class BrowserExtensionServiceImpl(
    getVaultSession: GetVaultSession,
    sessionAccess: BrowserExtensionSessionAccess,
    getBrowserExtensionEnabled: GetBrowserExtensionEnabled,
    private val putBrowserExtensionEnabled: PutBrowserExtensionEnabled,
    getBrowserExtensionWebSocket: GetBrowserExtensionWebSocket,
    private val putBrowserExtensionWebSocket: PutBrowserExtensionWebSocket,
    private val getBrowserExtensionRemovedConnectors: GetBrowserExtensionRemovedConnectors,
    private val putBrowserExtensionRemovedConnectors: PutBrowserExtensionRemovedConnectors,
    private val cryptoGenerator: CryptoGenerator,
    store: BrowserPairingStore,
    private val tldService: TldService,
    private val passwordGenerator: PasswordGeneratorConfigReader,
    /** What the passkey requests need beyond the vault. */
    private val passkeys: BrowserPasskeys,
    private val logRepository: LogRepository,
    private val scope: CoroutineScope,
    /** Writes the request log; `null` keeps none. */
    recorder: CliAgentUsageRecorder? = null,
    /** How long a paired browser keeps an approval to fill an item on a site. */
    approvalCacheConfig: AgentApprovalCacheConfigProvider<AgentApprovalCachePolicy> =
        fixedAgentApprovalCacheConfig(1.hours, AgentApprovalCachePolicy.Default),
    /** How long a prompt waits for the user. */
    approvalTimeout: suspend () -> Duration = { AGENT_APPROVAL_PROMPT_TIMEOUT },
    /** How long the handshake of a session may take. */
    private val handshakeTimeoutMs: Long = BrowserProtocol.HANDSHAKE_TIMEOUT_MS,
    /**
     * The clock of the approval windows, the pairing attempts and the
     * WebSocket pairing window, see [BrowserExtensionState.webSocketPairingUntil].
     */
    private val timeSource: TimeSource = TimeSource.Monotonic,
) : BrowserExtensionHost, BrowserExtensionStreams {
    private val mutableState = MutableStateFlow(BrowserExtensionState())
    override val state = mutableState.asStateFlow()

    private val vaultAccess = BrowserVaultAccess(
        getVaultSession = getVaultSession,
        sessionAccess = sessionAccess,
    )

    private val browserApprovals = BrowserApprovals(
        getVaultSession = getVaultSession,
        vaultAccess = vaultAccess,
        cryptoGenerator = cryptoGenerator,
        approvalCacheConfig = approvalCacheConfig,
        approvalTimeout = approvalTimeout,
        scope = scope,
        timeSource = timeSource,
    )
    override val approvals = browserApprovals.prompts

    /** How the service serves each transport. */
    private val transportSlots = BrowserTransport.entries.associateWith { transport ->
        when (transport) {
            BrowserTransport.NATIVE_MESSAGING -> TransportSlot(
                maxSessions = BrowserProtocol.MAX_SESSIONS,
                serves = { it.needsAgent },
                pairingAllowed = { true },
                checksHostRevision = true,
            )

            BrowserTransport.WEBSOCKET -> TransportSlot(
                maxSessions = BrowserProtocol.MAX_WEBSOCKET_SESSIONS,
                serves = { it.needsWebSocket },
                pairingAllowed = ::isWebSocketPairingOpen,
                // The path of the WebSocket URL versions the agent's framing instead.
                checksHostRevision = false,
            )
        }
    }

    private val saveWindows = BrowserSaveWindows(approvalTimeout)
    override val saves = saveWindows.saves

    private val requestLog = BrowserRequestLog(recorder, scope, logRepository)

    private val pairings = BrowserPairings(
        store = store,
        vaultAccess = vaultAccess,
        cryptoGenerator = cryptoGenerator,
    )

    /** The run tokens of the pairings; in memory, so a restart of the app ends them. */
    private val runGrants = BrowserRunGrants(cryptoGenerator)

    /** Serializes the changes of the removed connectors, which read the set and write it back. */
    private val removedConnectorsMutex = Mutex()

    init {
        scope.launch {
            // Together, so that the integration never turns on before the
            // removed connectors load: it would install them again.
            combine(
                getBrowserExtensionEnabled(),
                getBrowserExtensionRemovedConnectors(),
                ::Pair,
            ).collect { (enabled, removedConnectors) ->
                val previous = mutableState.value.enabled
                updateState {
                    it.copy(
                        enabled = enabled,
                        removedConnectors = removedConnectors,
                    )
                }
                if (previous != enabled) invalidateApprovals(enabled)
            }
        }
        scope.launch {
            getBrowserExtensionWebSocket().collect { webSocket ->
                updateState { it.copy(webSocket = webSocket) }
            }
        }
        scope.launch {
            // Clears the pairing window from the state once it ends. The
            // gate reads the same mark, so this is only for the settings.
            state
                .map { it.webSocketPairingUntil }
                .distinctUntilChanged()
                .collectLatest { until ->
                    if (until == null) return@collectLatest
                    delay(-until.elapsedNow())
                    // Unless it was opened again since.
                    updateState { if (it.webSocketPairingUntil == until) it.copy(webSocketPairingUntil = null) else it }
                }
        }
        scope.launch {
            pairings.listed.collect { list ->
                updateState { it.copy(pairings = list) }
            }
        }
    }

    /**
     * Changes the state. The WebSocket pairing window closes whenever the
     * app stops serving WebSocket, so that it never outlives it.
     */
    private inline fun updateState(transform: (BrowserExtensionState) -> BrowserExtensionState) {
        mutableState.update { state ->
            val next = transform(state)
            if (next.webSocketPairingUntil != null && !next.needsWebSocket) {
                next.copy(webSocketPairingUntil = null)
            } else {
                next
            }
        }
    }

    /** Whether the WebSocket pairing window is open, which a WebSocket `pair_commit` needs. */
    private fun isWebSocketPairingOpen(): Boolean =
        state.value.activeWebSocketPairingUntil != null

    override fun configureRuntime(supported: Boolean) {
        updateState { it.copy(supported = supported) }
    }

    override fun onAgentStatus(ready: Boolean) {
        if (!ready) updateState { it.copy(webSocketListener = null) }
    }

    override suspend fun setEnabled(enabled: Boolean) {
        putBrowserExtensionEnabled(enabled).bind()
        updateState { it.copy(enabled = enabled) }
        if (!enabled) invalidateApprovals(enabled)
    }

    private suspend fun invalidateApprovals(enabled: Boolean) {
        // End every run before approval-cache cleanup can suspend or be cancelled.
        if (!enabled) runGrants.clear()
        browserApprovals.invalidate()
    }

    override suspend fun setWebSocketEnabled(enabled: Boolean) {
        putBrowserExtensionWebSocket(enabled).bind()
        updateState { it.copy(webSocket = enabled) }
    }

    override fun openWebSocketPairingWindow() {
        val until = timeSource.markNow() + BrowserProtocol.WEBSOCKET_PAIRING_WINDOW_MS.milliseconds
        updateState { it.copy(webSocketPairingUntil = until) }
    }

    override fun closeWebSocketPairingWindow() {
        updateState { it.copy(webSocketPairingUntil = null) }
    }

    override fun respondToApproval(id: String, approved: Boolean): Boolean =
        browserApprovals.respond(id, approved)

    override fun namePairing(id: String, name: String): Boolean =
        browserApprovals.namePairing(id, name)

    override fun setAddUri(id: String, add: Boolean): Boolean =
        browserApprovals.setAddUri(id, add)

    override suspend fun confirmIdentity(id: String, verify: suspend () -> Boolean): Boolean =
        browserApprovals.confirmIdentity(id, verify)

    override fun selectPasskey(id: String, choice: Int): Boolean =
        browserApprovals.selectPasskey(id, choice)

    override fun useAnotherDevice(id: String): Boolean =
        browserApprovals.useAnotherDevice(id)

    override fun onSaveShown(id: String) = saveWindows.onShown(id)

    override fun closeSave(id: String) = saveWindows.close(id)

    override suspend fun removePairing(id: String) {
        pairings.remove(id)
        runGrants.revoke(id)
    }

    override suspend fun renamePairing(id: String, name: String) {
        // Bounded like the name the user gives while pairing.
        val bounded = name.boundedName()
            ?: return
        pairings.rename(id, bounded)
    }

    override suspend fun setConnectorsRemoved(browsers: Set<BrowserConnectorBrowser>, removed: Boolean) {
        removedConnectorsMutex.withLock {
            // The stored set, which the state may not have loaded yet.
            val current = getBrowserExtensionRemovedConnectors().first()
            val removedConnectors = if (removed) current + browsers else current - browsers
            putBrowserExtensionRemovedConnectors(removedConnectors).bind()
            updateState { it.copy(removedConnectors = removedConnectors) }
        }
    }

    /**
     * Opens the stream of an extension. Refuses it while its transport is
     * off, for a connector of another revision, for an origin of another
     * transport, or past the session cap of its transport. An accepted
     * stream holds its slot of the cap until it closes.
     */
    override suspend fun open(request: CliAgentMessages.BrowserOpenRequest): CliAgentAnswer {
        val transport = request.transport.toBrowserTransport()
        val slot = transportSlots.getValue(transport)
        val session = BrowserExtensionSession(
            id = cryptoGenerator.uuid(),
            origin = request.origin,
            caller = request.caller?.toBrowserCaller() ?: BrowserCaller(),
            verifiedHost = request.verifiedHost,
            transport = transport,
        )
        val generation = runGrants.generation
        val refusal = when {
            !slot.serves(state.value) -> "integration_disabled"
            slot.checksHostRevision && request.hostRevision != HOST_REVISION -> "update_required"
            // The agent checks which extensions may connect. The form of the
            // origin tells the transport of its pairing, so the two must agree.
            BrowserOrigin.transportOf(request.origin) != transport -> "invalid_request"
            !reserve(session, slot) -> "too_many_sessions"
            else -> null
        }
        if (refusal != null) {
            return CliAgentAnswer(cliAgentError(refusal))
        }
        return CliAgentAnswer.opened(SessionDuplex(session, slot, generation))
    }

    /**
     * Whether the agent listens for WebSocket, under a revision that names
     * it: at once when it differs from [previous], or else once it changes
     * or after [CliAgentPacketSession.WATCH_TIMEOUT_MS].
     */
    override suspend fun transports(previous: String): CliAgentAnswer {
        val webSocket = state
            .map { it.needsWebSocket }
            .awaitRevision(previous) { transportsRevision(it) }
        val response = CliAgentMessages.BrowserTransportsResponse(
            revision = transportsRevision(webSocket),
            websocket = webSocket,
        )
        return CliAgentAnswer(CliAgentMessages.Response.Kind.BrowserTransports(response))
    }

    override fun listenerStatus(request: CliAgentMessages.BrowserListenerStatusRequest) {
        val status = when (request.status) {
            CliAgentMessages.BrowserListenerStatus.UNSPECIFIED -> null
            CliAgentMessages.BrowserListenerStatus.LISTENING -> BrowserWebSocketListener.Status.LISTENING
            CliAgentMessages.BrowserListenerStatus.PORT_IN_USE -> BrowserWebSocketListener.Status.PORT_IN_USE
            CliAgentMessages.BrowserListenerStatus.FAILED -> BrowserWebSocketListener.Status.FAILED
            CliAgentMessages.BrowserListenerStatus.STOPPED -> BrowserWebSocketListener.Status.STOPPED
        }
        val listener = status?.let { BrowserWebSocketListener(status = it, port = request.port) }
        updateState { it.copy(webSocketListener = listener) }
    }

    /** Shows the session [id] as paired by [pairingId]. */
    private fun onPaired(id: String, pairingId: String) {
        updateState { state ->
            state.copy(
                sessions = state.sessions.map { if (it.id == id) it.copy(pairingId = pairingId) else it },
            )
        }
    }

    /** Takes a slot of the session cap of [slot], the transport of [session]; `false` when none is left. */
    private fun reserve(session: BrowserExtensionSession, slot: TransportSlot): Boolean {
        var reserved = false
        updateState { state ->
            reserved = state.sessions.count { it.transport == session.transport } < slot.maxSessions
            if (reserved) state.copy(sessions = state.sessions + session) else state
        }
        return reserved
    }

    private fun release(id: String) {
        updateState { state -> state.copy(sessions = state.sessions.filterNot { it.id == id }) }
    }

    private fun newSession(
        session: BrowserExtensionSession,
        slot: TransportSlot,
        generation: Deferred<Unit>,
    ) = BrowserSession(
        initial = session,
        pairings = pairings,
        runGrants = runGrants,
        grantGeneration = generation,
        vaultAccess = vaultAccess,
        approvals = browserApprovals,
        pairingAttempts = slot.attempts,
        pairingAllowed = slot.pairingAllowed,
        requestLog = requestLog,
        saveWindows = saveWindows,
        cryptoGenerator = cryptoGenerator,
        tldService = tldService,
        passwordGenerator = passwordGenerator,
        passkeys = passkeys,
        logRepository = logRepository,
        active = slot.active,
        onPaired = ::onPaired,
        handshakeTimeoutMs = handshakeTimeoutMs,
    )

    /** The stream of one session, which holds its slot until it closes. */
    private inner class SessionDuplex(
        private val session: BrowserExtensionSession,
        private val slot: TransportSlot,
        private val generation: Deferred<Unit>,
    ) : AgentDuplex {
        override val maxPacketSize: Int get() = BrowserProtocol.MAX_FRAME_SIZE

        override suspend fun serve(channel: AgentDuplexChannel) {
            if (generation.isCompleted) return
            newSession(session, slot, generation).run(BrowserDuplexStream(channel))
        }

        override fun close() = release(session.id)
    }

    /** How the service serves one transport. */
    private inner class TransportSlot(
        /** The most sessions of the transport at once. */
        val maxSessions: Int,
        /** Whether the integration serves the transport. */
        val serves: (BrowserExtensionState) -> Boolean,
        /** Whether the transport takes a new pairing attempt now. */
        val pairingAllowed: () -> Boolean,
        /** Whether a stream must come from the connector of [HOST_REVISION]. */
        val checksHostRevision: Boolean,
    ) {
        /** The pairing attempts of the transport, counted apart from the others'. */
        val attempts = BrowserPairingAttempts(timeSource)

        /** Whether the integration serves the transport; a session ends once it does not. */
        val active: Flow<Boolean> = state
            .map { serves(it) }
            .distinctUntilChanged()
    }

    private companion object {
        /** The revision of `keyguard-browser-host` that this app speaks to. */
        const val HOST_REVISION = 1

        fun transportsRevision(webSocket: Boolean) = if (webSocket) "websocket" else "native_messaging"
    }
}

private fun CliAgentMessages.BrowserTransport.toBrowserTransport() = when (this) {
    CliAgentMessages.BrowserTransport.NATIVE_MESSAGING -> BrowserTransport.NATIVE_MESSAGING
    CliAgentMessages.BrowserTransport.WEBSOCKET -> BrowserTransport.WEBSOCKET
}

/** The caller attached by the agent, for display. The prompt bounds every value. */
private fun CallerIdentity.toBrowserCaller() = BrowserCaller(
    pid = pid,
    processName = processName,
    executablePath = executablePath,
    appName = appName,
    appBundlePath = appBundlePath,
)
