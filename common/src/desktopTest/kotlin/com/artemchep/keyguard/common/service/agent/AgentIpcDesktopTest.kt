package com.artemchep.keyguard.common.service.agent

import com.artemchep.keyguard.util.agentipc.AgentIpcListener
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class AgentIpcDesktopTest {
    @Test
    fun `endpoints are named after the agent and stay private`() {
        val endpoint = AgentIpcListener.bind(agentIpcLocation("keyguard-gpg-ipc")).use { listener ->
            val endpoint = listener.endpoint
            if (isWindowsHost) {
                assertTrue(endpoint.startsWith("""\\.\pipe\keyguard-gpg-ipc-"""), endpoint)
            } else {
                val directory = Path.of(endpoint).parent
                // Short, for the socket path limits of Linux and macOS.
                assertTrue(endpoint.length < 90, endpoint)
                assertTrue(directory.startsWith(Path.of("/tmp")), endpoint)
                assertTrue(directory.fileName.toString().startsWith("keyguard-gpg-ipc-"), endpoint)
                assertEquals(
                    PosixFilePermissions.fromString("rwx------"),
                    Files.getPosixFilePermissions(directory),
                )
            }
            endpoint
        }
        if (!isWindowsHost) {
            assertFalse(Files.exists(Path.of(endpoint).parent), "Closing removes the endpoint")
        }
    }

    @Test
    fun `other errors are kept`() {
        val error = IllegalStateException("not an IPC error")
        assertSame(error, error.asAgentIpcAppException())
    }
}
