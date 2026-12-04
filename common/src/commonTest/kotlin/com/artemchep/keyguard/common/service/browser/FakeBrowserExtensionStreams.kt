package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.service.cli.agent.CliAgentAnswer
import com.artemchep.keyguard.common.service.cli.agent.CliAgentMessages

/** Streams that [onOpen] answers, with WebSocket off as [UnsupportedBrowserExtension] has it. */
class FakeBrowserExtensionStreams(
    private val onOpen: suspend (CliAgentMessages.BrowserOpenRequest) -> CliAgentAnswer,
) : BrowserExtensionStreams by UnsupportedBrowserExtension {
    override suspend fun open(request: CliAgentMessages.BrowserOpenRequest): CliAgentAnswer = onOpen(request)
}
