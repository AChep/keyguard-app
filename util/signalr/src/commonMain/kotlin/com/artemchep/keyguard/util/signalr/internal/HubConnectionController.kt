package com.artemchep.keyguard.util.signalr.internal

import com.artemchep.keyguard.util.signalr.HubConnectionCloseReason
import com.artemchep.keyguard.util.signalr.HubConnectionEvent
import com.artemchep.keyguard.util.signalr.HubConnectionState
import com.artemchep.keyguard.util.signalr.logger.Logger
import com.artemchep.keyguard.util.signalr.internal.util.EstablishedConnection
import com.artemchep.keyguard.util.signalr.internal.util.connect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration

private const val COMMAND_BUFFER_CAPACITY = 64

internal suspend fun runHubConnectionController(
    scope: CoroutineScope,
    events: SendChannel<HubConnectionEvent>,
    options: HubConnectionOptions,
    connectConnection: suspend (HubConnectionOptions) -> EstablishedConnection = ::connect,
) {
    val commands = Channel<HubConnectionCommand>(COMMAND_BUFFER_CAPACITY)
    var lifecycle: Lifecycle = Lifecycle.Disconnected
    var nextSessionId = 1L

    fun isCurrentConnectAttempt(
        sessionId: Long,
    ): Boolean = lifecycle.isCurrentConnectAttempt(sessionId)

    fun isCurrentConnectedSession(
        sessionId: Long,
    ): Boolean = lifecycle.isCurrentConnectedSession(sessionId)

    suspend fun emitEvent(
        event: HubConnectionEvent,
    ) {
        if (!scope.isActive) {
            return
        }

        try {
            events.send(event)
        } catch (_: ClosedSendChannelException) {
            // The downstream collector has already stopped.
        } catch (ex: CancellationException) {
            if (scope.isActive) {
                throw ex
            }
        }
    }

    suspend fun stopInternal(
        reason: HubConnectionCloseReason,
    ) {
        val previous = lifecycle
        if (previous == Lifecycle.Disconnected) {
            return
        }

        lifecycle = Lifecycle.Disconnecting

        val previousConnectionId = previous.connectionIdOrNull()
        try {
            emitEvent(
                HubConnectionEvent.StateChanged(
                    state = HubConnectionState.DISCONNECTING,
                    connectionId = previousConnectionId,
                    reason = reason,
                ),
            )
        } finally {
            try {
                options.logSafely(Logger.Severity.INFO) { reason.logMessage() }
            } finally {
                // Only this call still owns the previous transport, even if logging is cancelled.
                withContext(NonCancellable) {
                    runCatching {
                        previous.cancelAndJoin(
                            closeTimeout = options.closeTimeout,
                        )
                    }
                }
                lifecycle = Lifecycle.Disconnected
            }

            emitEvent(
                HubConnectionEvent.StateChanged(
                    state = HubConnectionState.DISCONNECTED,
                    reason = reason,
                ),
            )
        }
    }

    fun launchConnect(): ConnectAttempt {
        val sessionId = nextSessionId++
        val connectJob = scope.launch(start = CoroutineStart.LAZY) {
            val ownershipAccepted = CompletableDeferred<Boolean>()
            var connection: EstablishedConnection? = null
            try {
                connection = connectConnection(options)
                val delivered = commands.sendCommand(
                    HubConnectionCommand.ConnectSucceeded(
                        sessionId = sessionId,
                        connection = connection,
                        ownershipAccepted = ownershipAccepted,
                    ),
                )
                if (delivered) {
                    ownershipAccepted.join()
                }
            } catch (ex: Throwable) {
                val reason = if (ex is CancellationException) {
                    currentCoroutineContext().ensureActive()
                    HubConnectionCloseReason.TransportClosed
                } else {
                    HubConnectionCloseReason.Failed(ex)
                }
                commands.sendCommand(
                    HubConnectionCommand.ConnectFailed(
                        sessionId = sessionId,
                        reason = reason,
                    ),
                )
            } finally {
                // Cancellation can win before acceptance or after acceptance but before join resumes.
                // Reject an undecided handoff, then honor whichever decision won.
                ownershipAccepted.complete(false)
                withContext(NonCancellable) {
                    if (ownershipAccepted.await()) return@withContext
                    runCatching {
                        withTimeoutOrNull(options.closeTimeout) {
                            connection?.transport?.stop()
                        }
                    }
                }
            }
        }

        return ConnectAttempt(
            sessionId = sessionId,
            job = connectJob,
        )
    }

    suspend fun startInternal() {
        val attempt = launchConnect()
        lifecycle = Lifecycle.Connecting(
            sessionId = attempt.sessionId,
            connectJob = attempt.job,
        )
        emitEvent(
            HubConnectionEvent.StateChanged(
                state = HubConnectionState.CONNECTING,
            ),
        )
        attempt.job.start()
    }

    suspend fun handleConnectSucceeded(
        command: HubConnectionCommand.ConnectSucceeded,
    ) {
        val connection = command.connection
        try {
            if (!isCurrentConnectAttempt(command.sessionId)) {
                return
            }

            val sessionJob = scope.launchHubSession(
                id = command.sessionId,
                transport = connection.transport,
                protocol = options.protocol,
                keepAliveInterval = options.keepAliveInterval,
                serverTimeout = options.serverTimeout,
                logger = options.logger,
                initialPayload = connection.initialPayload,
                events = commands,
                start = CoroutineStart.LAZY,
            )
            val connected = Lifecycle.Connected(
                sessionId = command.sessionId,
                transport = connection.transport,
                connectionId = connection.connectionId,
                sessionJob = sessionJob,
            )
            if (!command.ownershipAccepted.complete(true)) {
                // The connector already took responsibility for closing the transport.
                sessionJob.cancel()
                return
            }
            lifecycle = connected
            emitEvent(
                HubConnectionEvent.StateChanged(
                    state = HubConnectionState.CONNECTED,
                    connectionId = connection.connectionId,
                ),
            )
            sessionJob.start()
        } finally {
            // A no-op when ownership was accepted above: only the first
            // complete() call wins on a CompletableDeferred.
            command.ownershipAccepted.complete(false)
        }
    }

    suspend fun handleConnectFailed(
        command: HubConnectionCommand.ConnectFailed,
    ): CommandLoopResult {
        if (!isCurrentConnectAttempt(command.sessionId)) {
            return CommandLoopResult.Continue
        }

        stopInternal(
            reason = command.reason,
        )
        return CommandLoopResult.Stop
    }

    suspend fun handleSessionClosed(
        command: HubConnectionCommand.SessionClosed,
    ): CommandLoopResult {
        if (!isCurrentConnectedSession(command.sessionId)) {
            return CommandLoopResult.Continue
        }

        stopInternal(command.reason)
        return CommandLoopResult.Stop
    }

    suspend fun handleInvocationReceived(
        command: HubConnectionCommand.InvocationReceived,
    ) {
        if (!isCurrentConnectedSession(command.sessionId)) {
            return
        }

        emitEvent(
            HubConnectionEvent.InvocationReceived(command.invocation),
        )
    }

    suspend fun handle(
        command: HubConnectionCommand,
    ): CommandLoopResult = when (command) {
        HubConnectionCommand.Start -> {
            startInternal()
            CommandLoopResult.Continue
        }

        is HubConnectionCommand.ConnectSucceeded -> {
            handleConnectSucceeded(command)
            CommandLoopResult.Continue
        }

        is HubConnectionCommand.ConnectFailed -> {
            handleConnectFailed(command)
        }

        is HubConnectionCommand.SessionClosed -> {
            handleSessionClosed(command)
        }

        is HubConnectionCommand.InvocationReceived -> {
            handleInvocationReceived(command)
            CommandLoopResult.Continue
        }
    }

    suspend fun commandLoop() {
        while (true) {
            val command = commands
                .receiveCatching()
                .getOrNull()
                ?: return
            val result = try {
                handle(command)
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Throwable) {
                options.logSafely(Logger.Severity.ERROR, ex) { "Hub connection controller error" }
                stopInternal(HubConnectionCloseReason.Failed(ex))
                CommandLoopResult.Stop
            }
            if (result == CommandLoopResult.Stop) {
                return
            }
        }
    }

    try {
        commands.send(HubConnectionCommand.Start)
        commandLoop()
    } finally {
        withContext(NonCancellable) {
            try {
                stopInternal(
                    reason = HubConnectionCloseReason.ClientStopped,
                )
            } finally {
                commands.close()
            }
        }
    }
}

@Suppress("TooGenericExceptionCaught")
private inline fun HubConnectionOptions.logSafely(
    severity: Logger.Severity,
    cause: Throwable? = null,
    message: () -> String,
) {
    try {
        logger.log(severity, "[$baseUrl] ${message()}", cause)
    } catch (ex: CancellationException) {
        throw ex
    } catch (_: Exception) {
        // A failed diagnostic must not change the connection's close reason.
    }
}

private data class ConnectAttempt(
    val sessionId: Long,
    val job: Job,
)

private enum class CommandLoopResult {
    Continue,
    Stop,
}

private sealed interface Lifecycle {
    data object Disconnected : Lifecycle
    data object Disconnecting : Lifecycle

    data class Connecting(
        val sessionId: Long,
        val connectJob: Job,
    ) : Lifecycle

    data class Connected(
        val sessionId: Long,
        val transport: Transport,
        val connectionId: String?,
        val sessionJob: Job,
    ) : Lifecycle
}

private fun Lifecycle.connectionIdOrNull(): String? =
    (this as? Lifecycle.Connected)
        ?.connectionId

private fun Lifecycle.isCurrentConnectAttempt(
    sessionId: Long,
): Boolean = when (this) {
    is Lifecycle.Connecting -> this.sessionId == sessionId

    // not connecting
    Lifecycle.Disconnected,
    Lifecycle.Disconnecting,
    is Lifecycle.Connected,
        -> false
}

private fun Lifecycle.isCurrentConnectedSession(
    sessionId: Long,
): Boolean = when (this) {
    is Lifecycle.Connected -> this.sessionId == sessionId

    // not connected
    Lifecycle.Disconnected,
    Lifecycle.Disconnecting,
    is Lifecycle.Connecting,
        -> false
}

private suspend fun Lifecycle.cancelAndJoin(
    closeTimeout: Duration,
) = when (this) {
    Lifecycle.Disconnected,
    Lifecycle.Disconnecting,
        -> Unit

    is Lifecycle.Connecting -> withTimeoutOrNull(closeTimeout) {
        connectJob.cancelAndJoin()
    }

    is Lifecycle.Connected -> withTimeoutOrNull(closeTimeout) {
        sessionJob.cancel()
        try {
            transport.stop()
        } finally {
            sessionJob.join()
        }
    }
}

private suspend fun SendChannel<HubConnectionCommand>.sendCommand(
    command: HubConnectionCommand,
): Boolean = try {
    send(command)
    true
} catch (_: ClosedSendChannelException) {
    false
}

private fun HubConnectionCloseReason.logMessage(): String = when (this) {
    HubConnectionCloseReason.ClientStopped -> "Stopping connection"
    HubConnectionCloseReason.TransportClosed -> "Connection transport closed."
    is HubConnectionCloseReason.ServerClosed -> error
        ?: "Connection closed by server."

    is HubConnectionCloseReason.Failed -> cause.message
        ?: "Connection failed."
}
