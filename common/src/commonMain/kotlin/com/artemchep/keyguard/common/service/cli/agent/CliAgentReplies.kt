package com.artemchep.keyguard.common.service.cli.agent

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** A failed answer to the agent, with a stable, non-sensitive error [code]. */
internal fun cliAgentError(code: String): CliAgentMessages.Response.Kind =
    CliAgentMessages.Response.Kind.Error(CliAgentMessages.ErrorResponse(code))

/**
 * The long poll of a watch of the agent: at once the value whose revision
 * differs from [previous], the one the agent applied last; or else once it
 * changes, or the current value after [CliAgentPacketSession.WATCH_TIMEOUT_MS].
 */
internal suspend fun <T : Any> Flow<T>.awaitRevision(previous: String, revisionOf: (T) -> String): T =
    withTimeoutOrNull(CliAgentPacketSession.WATCH_TIMEOUT_MS) { first { revisionOf(it) != previous } }
        ?: first()
