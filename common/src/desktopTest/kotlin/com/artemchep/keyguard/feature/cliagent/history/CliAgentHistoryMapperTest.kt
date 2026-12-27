package com.artemchep.keyguard.feature.cliagent.history

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CliAgentHistoryMapperTest {
    @Test
    fun `details put the command and its directory on separate lines`() {
        assertEquals("npm start\nIn /project", buildCliAgentUsageHistoryDetails("npm start", "In /project"))
        assertEquals("/tmp/app.env", buildCliAgentUsageHistoryDetails(null, "/tmp/app.env"))
        assertNull(buildCliAgentUsageHistoryDetails(null, null))
    }
}
