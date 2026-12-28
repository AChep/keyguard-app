package com.artemchep.keyguard.common.service.environment

import com.artemchep.keyguard.common.service.cli.agent.CliAgentMessages
import com.artemchep.keyguard.common.service.cli.agent.error
import com.artemchep.keyguard.common.service.cli.agent.manageResult
import com.artemchep.keyguard.feature.environments.EnvironmentDefinition
import com.artemchep.keyguard.test.createSecret
import com.artemchep.keyguard.test.environmentPayload
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class EnvironmentMountStatusTest {
    @Test
    fun `broker mount statuses are observable by the UI and retain their MCP values`() = runTest {
        val mount = EnvironmentMount("mount", "environment", "/tmp/environment-test.env")
        val fixture = EnvironmentFixture(backgroundScope, configuredMounts = listOf(mount))
        fixture.ready()
        fixture.autoApprove(backgroundScope)
        val handler = fixture.broker()
        assertEquals(EnvironmentMountStatus.Pending, fixture.mountStatus(mount.id))
        val reports = listOf(
            CliAgentMessages.MountStatus.PENDING to EnvironmentMountStatus.Pending,
            CliAgentMessages.MountStatus.READY to EnvironmentMountStatus.Ready,
            CliAgentMessages.MountStatus.ERROR to EnvironmentMountStatus.Error,
        )
        assertEquals(EnvironmentMountStatus.entries, reports.map { it.second })
        for ((reported, status) in reports) {
            val response = handler.handle(statusReport(mount.id, reported))
            assertIs<CliAgentMessages.Response.Kind.MountStatus>(response)
            assertEquals(status, fixture.mounts.state.value.statuses[mount.id])
            assertEquals(status, fixture.mountStatus(mount.id))
            val listed = assertIs<CliAgentMessages.ManageResponse.Result.LocalEnvFiles>(
                handler.handle(manage("list_local_env_files")).manageResult(),
            )
            assertEquals(reported, listed.value.localEnvFiles.single().status)
        }
        // A report without a status is malformed.
        val response = handler.handle(statusReport(mount.id, CliAgentMessages.MountStatus.UNSPECIFIED))
        assertEquals("invalid_request", response.error())
    }

    @Test
    fun `restarting the runtime clears stale ready mount statuses`() = runTest {
        val mount = EnvironmentMount("mount", "environment", "/tmp/environment-test.env")
        val fixture = EnvironmentFixture(backgroundScope, configuredMounts = listOf(mount))
        fixture.ready()
        fixture.mounts.setStatus(mount.id, EnvironmentMountStatus.Ready)
        fixture.mounts.onAgentStatus(ready = true)
        assertEquals(EnvironmentMountStatus.Ready, fixture.mounts.state.value.statuses[mount.id])

        fixture.mounts.onAgentStatus(ready = false)
        assertEquals(EnvironmentMountStatus.Pending, fixture.mountStatus(mount.id))
        fixture.mounts.onAgentStatus(ready = false)
        fixture.mounts.onAgentStatus(ready = true)
        assertEquals(EnvironmentMountStatus.Pending, fixture.mountStatus(mount.id))
        fixture.mounts.setStatus(mount.id, EnvironmentMountStatus.Error)
        assertEquals(EnvironmentMountStatus.Error, fixture.mounts.state.value.statuses[mount.id])
    }

    @Test
    fun `disabling a mount discards its status and ignores late broker reports`() = runTest {
        val mount = EnvironmentMount("mount", "environment", "/tmp/environment-test.env")
        val fixture = EnvironmentFixture(backgroundScope, configuredMounts = listOf(mount))
        fixture.ready()
        fixture.mounts.setStatus(mount.id, EnvironmentMountStatus.Ready)
        fixture.mounts.disable(mount.id)
        assertTrue(fixture.mounts.state.value.statuses.isEmpty())

        fixture.mounts.setStatus(mount.id, EnvironmentMountStatus.Error)
        fixture.mounts.setStatus("unknown", EnvironmentMountStatus.Ready)
        assertTrue(fixture.mounts.state.value.statuses.isEmpty())
    }

    @Test
    fun `the mount watch wakes only when the served mounts change`() = runTest {
        val mount = EnvironmentMount("mount", "environment", "/tmp/environment-test.env")
        val fixture = EnvironmentFixture(backgroundScope, configuredMounts = listOf(mount))
        fixture.ready()
        runCurrent()
        val revision = fixture.mounts.revision
        fixture.ciphers.value += createSecret("unrelated")
        runCurrent()
        assertEquals(revision, fixture.mounts.revision)

        // An edit of the environment revokes no grant, so only the mounts can wake the watch.
        val generation = fixture.access.generation.value
        fixture.ciphers.value = fixture.ciphers.value.map {
            if (it.id == "environment") it.copy(environment = environmentPayload(EnvironmentDefinition())) else it
        }
        runCurrent()
        assertEquals(generation, fixture.access.generation.value)
        val edited = fixture.mounts.revision
        assertNotEquals(revision, edited)

        fixture.ciphers.value = fixture.ciphers.value.filter { it.id != "environment" }
        runCurrent()
        assertNotEquals(edited, fixture.mounts.revision)
        assertTrue(fixture.mounts.served(fixture.repository.state.value).isEmpty())
    }

    private fun statusReport(id: String, status: CliAgentMessages.MountStatus) =
        CliAgentMessages.Request.Kind.MountStatus(CliAgentMessages.MountStatusRequest(id, status))
}
