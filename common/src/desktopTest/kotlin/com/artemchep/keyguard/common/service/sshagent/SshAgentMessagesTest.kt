package com.artemchep.keyguard.common.service.sshagent

import com.artemchep.keyguard.common.service.agent.AgentIpcMessages
import kotlin.test.Test
import kotlin.test.assertEquals

class SshAgentMessagesTest {
    @Test
    fun `ErrorCode constants have expected values`() {
        assertEquals(0, AgentIpcMessages.ErrorCode.UNSPECIFIED)
        assertEquals(1, AgentIpcMessages.ErrorCode.VAULT_LOCKED)
        assertEquals(2, AgentIpcMessages.ErrorCode.USER_DENIED)
        assertEquals(3, AgentIpcMessages.ErrorCode.KEY_NOT_FOUND)
        assertEquals(4, AgentIpcMessages.ErrorCode.AUTH_FAILED)
        assertEquals(5, AgentIpcMessages.ErrorCode.NOT_AUTHENTICATED)
    }
}
