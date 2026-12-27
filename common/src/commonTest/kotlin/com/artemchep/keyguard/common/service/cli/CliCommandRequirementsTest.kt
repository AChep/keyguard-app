package com.artemchep.keyguard.common.service.cli

import com.artemchep.keyguard.common.service.cli.CliCommandRequirements.Authorization
import com.artemchep.keyguard.common.service.cli.CliCommandRequirements.Session
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CliCommandRequirementsTest {
    private val bundled = CliServiceState(path = "/bin/keyguard")

    private fun requirements(
        platform: Set<CliPlatformCapability> = emptySet(),
        authorization: Authorization = Authorization.None,
    ) = CliCommandRequirements(Session.Any, platform, authorization)

    /** The error code of the check, `null` if the command may run. */
    private fun CliServiceState.rejection(requirements: CliCommandRequirements) = try {
        checkRequirements(requirements, unlocked = true)
        null
    } catch (e: CliServiceException) {
        e.code
    }

    @Test
    fun `a command runs only where the platform lets the CLI do what it requires`() {
        val unsandboxed = requirements(platform = UNSANDBOXED)
        assertEquals("unsupported_platform", bundled.rejection(unsandboxed))
        assertEquals(null, bundled.copy(capabilities = UNSANDBOXED).rejection(unsandboxed))
        // Without a bundled CLI, no command runs.
        val unbundled = CliServiceState(capabilities = UNSANDBOXED)
        assertEquals("unsupported_platform", unbundled.rejection(requirements()))
    }

    @Test
    fun `a command that requires an approval requires an unlocked vault`() {
        assertFailsWith<IllegalArgumentException> {
            requirements(authorization = Authorization.Approval)
        }
    }
}
