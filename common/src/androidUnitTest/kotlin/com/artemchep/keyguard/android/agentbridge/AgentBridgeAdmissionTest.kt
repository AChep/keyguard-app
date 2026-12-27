package com.artemchep.keyguard.android.agentbridge

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class AgentBridgeAdmissionTest {
    @Test
    fun `pending and active sessions share one hard capacity`() {
        val nowMs = 100L
        val admission =
            AgentBridgeAdmission(
                capacity = 2,
                nowMs = { nowMs },
            )

        val first = admission.reserve("first")
        val second = admission.reserve("second")

        assertTrue(admission.markActive(first.sessionId))
        assertIs<AgentBridgeAdmission.ReserveResult.Busy>(
            admission.tryReserve("third"),
        )
        assertTrue(admission.release(first.sessionId))
        assertIs<AgentBridgeAdmission.ReserveResult.Reserved>(
            admission.tryReserve("third"),
        )
        assertTrue(admission.canStart(second.sessionId))
    }

    @Test
    fun `duplicate session does not consume another slot`() {
        val admission =
            AgentBridgeAdmission(
                capacity = 2,
                nowMs = { 100L },
            )

        admission.reserve("same")

        assertIs<AgentBridgeAdmission.ReserveResult.Duplicate>(
            admission.tryReserve("same"),
        )
        assertIs<AgentBridgeAdmission.ReserveResult.Reserved>(
            admission.tryReserve("other"),
        )
    }

    @Test
    fun `deferred reservation can be claimed by recovery service`() =
        runTest {
            val admission =
                AgentBridgeAdmission(
                    capacity = 1,
                    nowMs = { 100L },
                )
            val reservation = admission.reserve("session")

            assertTrue(admission.markDeferred(reservation.sessionId))
            assertEquals(
                AgentBridgeContract.BroadcastOutcome.DEFERRED,
                reservation.outcome.await(),
            )
            assertTrue(admission.canStart(reservation.sessionId))
            assertTrue(admission.markActive(reservation.sessionId))
            assertFalse(admission.canStart(reservation.sessionId))
        }

    @Test
    fun `expired pending reservation releases capacity and rejects late start`() =
        runTest {
            var nowMs = 100L
            val admission =
                AgentBridgeAdmission(
                    capacity = 1,
                    nowMs = { nowMs },
                )
            val reservation =
                admission.reserve(
                    sessionId = "expired",
                    pendingTtlMs = 10L,
                )

            nowMs = 110L

            assertFalse(admission.canStart(reservation.sessionId))
            assertEquals(
                AgentBridgeContract.BroadcastOutcome.START_FAILED,
                reservation.outcome.await(),
            )
            assertIs<AgentBridgeAdmission.ReserveResult.Reserved>(
                admission.tryReserve("replacement"),
            )
        }

    @Test
    fun `receiver rejection cannot remove an active bridge`() {
        val admission =
            AgentBridgeAdmission(
                capacity = 1,
                nowMs = { 100L },
            )
        val reservation = admission.reserve("active")
        assertTrue(admission.markActive(reservation.sessionId))

        assertFalse(
            admission.reject(
                sessionId = reservation.sessionId,
                outcome = AgentBridgeContract.BroadcastOutcome.START_FAILED,
            ),
        )
        assertIs<AgentBridgeAdmission.ReserveResult.Busy>(
            admission.tryReserve("other"),
        )
    }

    @Test
    fun `broadcast outcome wire values are versioned and unique`() {
        val prefixes = mapOf(
            AgentBridge.SSH to "keyguard.ssh-agent.broadcast.v1:",
            AgentBridge.GPG to "keyguard.gpg-agent.broadcast.v1:",
        )
        // The Termux helpers are installed separately and parse these names.
        val wireNames = mapOf(
            AgentBridgeContract.BroadcastOutcome.ACCEPTED to "accepted",
            AgentBridgeContract.BroadcastOutcome.DEFERRED to "deferred",
            AgentBridgeContract.BroadcastOutcome.BUSY to "busy",
            AgentBridgeContract.BroadcastOutcome.DISABLED to "disabled",
            AgentBridgeContract.BroadcastOutcome.INVALID to "invalid",
            AgentBridgeContract.BroadcastOutcome.START_FAILED to "start_failed",
            AgentBridgeContract.BroadcastOutcome.INTERNAL_ERROR to "internal_error",
        )

        prefixes.forEach { (bridge, prefix) ->
            assertEquals(
                wireNames.mapValues { (_, wireName) -> prefix + wireName },
                AgentBridgeContract.BroadcastOutcome.entries.associateWith { it.wireValue(bridge) },
            )
        }
    }

    @Test
    fun `each agent has its own intent contract`() {
        val contracts = AgentBridge.entries.associateWith { bridge ->
            listOf(
                bridge.action,
                bridge.extraProtocolVersion,
                bridge.extraProxyPort,
                bridge.extraSessionId,
                bridge.extraSessionSecret,
            )
        }

        // The Termux helpers are installed separately and send these names.
        assertEquals(
            mapOf(
                AgentBridge.SSH to listOf(
                    "com.artemchep.keyguard.action.RUN_ANDROID_SSH_AGENT",
                    "com.artemchep.keyguard.extra.SSH_AGENT_PROTOCOL_VERSION",
                    "com.artemchep.keyguard.extra.SSH_AGENT_PROXY_PORT",
                    "com.artemchep.keyguard.extra.SSH_AGENT_SESSION_ID",
                    "com.artemchep.keyguard.extra.SSH_AGENT_SESSION_SECRET",
                ),
                AgentBridge.GPG to listOf(
                    "com.artemchep.keyguard.action.RUN_ANDROID_GPG_AGENT",
                    "com.artemchep.keyguard.extra.GPG_AGENT_PROTOCOL_VERSION",
                    "com.artemchep.keyguard.extra.GPG_AGENT_PROXY_PORT",
                    "com.artemchep.keyguard.extra.GPG_AGENT_SESSION_ID",
                    "com.artemchep.keyguard.extra.GPG_AGENT_SESSION_SECRET",
                ),
            ),
            contracts,
        )
        AgentBridge.entries.forEach { bridge ->
            assertEquals(bridge, AgentBridge.ofAction(bridge.action))
        }
        assertEquals(null, AgentBridge.ofAction("com.artemchep.keyguard.action.UNKNOWN"))
    }

    private fun AgentBridgeAdmission.reserve(
        sessionId: String,
        pendingTtlMs: Long = 60_000L,
    ): AgentBridgeAdmission.Reservation {
        val result =
            tryReserve(
                sessionId = sessionId,
                pendingTtlMs = pendingTtlMs,
            )
        return assertIs<AgentBridgeAdmission.ReserveResult.Reserved>(result).reservation
    }
}
