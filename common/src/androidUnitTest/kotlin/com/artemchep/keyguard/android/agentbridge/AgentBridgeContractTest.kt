package com.artemchep.keyguard.android.agentbridge

import com.artemchep.keyguard.android.gpgagent.GpgAgentReceiver
import com.artemchep.keyguard.android.sshagent.SshAgentReceiver
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Checks what the receivers expect from the Termux helpers against
 * `commonAgent/android-bridge/tests/fixtures/agent_contracts.txt`, which the
 * helpers' Rust tests check as well.
 */
class AgentBridgeContractTest {
    @Test
    fun `ssh receiver matches the helper`() {
        assertContract("ssh", AgentBridge.SSH, SshAgentReceiver::class.java)
    }

    @Test
    fun `gpg receiver matches the helper`() {
        assertContract("gpg", AgentBridge.GPG, GpgAgentReceiver::class.java)
    }

    private fun assertContract(
        agent: String,
        bridge: AgentBridge,
        receiver: Class<*>,
    ) {
        val fixture = requireNotNull(javaClass.getResource("/fixtures/agent_contracts.txt")) {
            "Missing the fixture of the agent contracts"
        }.readText()
        val expected = fixture.lines()
            .filter { it.startsWith("$agent.") }
            .map { it.removePrefix("$agent.") }
        assertEquals(
            expected,
            listOf(
                "component com.artemchep.keyguard/${receiver.name}",
                "action ${bridge.action}",
                "extra_protocol_version ${bridge.extraProtocolVersion}",
                "extra_proxy_port ${bridge.extraProxyPort}",
                "extra_session_id ${bridge.extraSessionId}",
                "extra_session_secret ${bridge.extraSessionSecret}",
                "result_prefix ${bridge.broadcastResultPrefix}",
            ),
        )
    }
}
