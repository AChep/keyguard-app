package com.artemchep.keyguard.buildplugins.testing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VerifyE2eEnvironmentTaskTest {
    @Test
    fun `the relay suite needs only Cargo by default`() {
        val checks = relayChecks(turn = false)

        assertEquals(listOf(listOf("cargo", "--version")), checks.map { it.command })
        assertTrue(checks.single().requirement.contains("server/relay"))
    }

    @Test
    fun `the TURN suite also needs a running Docker daemon`() {
        val checks = relayChecks(turn = true)

        assertEquals(
            listOf(
                listOf("cargo", "--version"),
                listOf("docker", "version", "--format", "{{.Server.Version}}"),
            ),
            checks.map { it.command },
        )
        val docker = checks.last().requirement
        assertTrue(docker.contains("-P$P2P_E2E_TURN_PROPERTY=true"))
        assertTrue(docker.contains("DOCKER_HOST"))
    }
}
