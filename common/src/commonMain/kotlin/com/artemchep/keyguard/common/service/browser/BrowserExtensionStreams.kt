package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.service.cli.agent.CliAgentAnswer
import com.artemchep.keyguard.common.service.cli.agent.CliAgentMessages
import com.artemchep.keyguard.common.service.cli.agent.CliAgentPacketSession

/** Serves the browser extensions that the CLI agent relays to the app. */
interface BrowserExtensionStreams {
    /**
     * Answers the agent's [request] to open a stream. An accepted stream comes
     * with the answer, and the connection serves it once the answer is
     * written; a refused one gets a stable error code.
     */
    suspend fun open(request: CliAgentMessages.BrowserOpenRequest): CliAgentAnswer

    /**
     * The transports the agent serves: once they differ from [previous], the
     * revision the agent applied last, or as they are after
     * [CliAgentPacketSession.WATCH_TIMEOUT_MS]. An error turns WebSocket off,
     * and the agent asks again later.
     */
    suspend fun transports(previous: String): CliAgentAnswer

    /** Takes the state of the agent's WebSocket listener. */
    fun listenerStatus(request: CliAgentMessages.BrowserListenerStatusRequest)
}
