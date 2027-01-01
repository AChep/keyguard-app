package com.artemchep.keyguard.provider.nativeaccount.network

import com.artemchep.keyguard.feature.nativeaccount.codec.RecoveryKit
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingPurpose
import com.artemchep.keyguard.provider.keyguard.enroll.EnrollmentStep
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.nativeaccount.pairing.PASSWORD_A
import com.artemchep.keyguard.provider.nativeaccount.pairing.PASSWORD_B
import com.artemchep.keyguard.provider.nativeaccount.pairing.PairingNetwork
import com.artemchep.keyguard.provider.nativeaccount.pairing.ReadingVault
import com.artemchep.keyguard.provider.nativeaccount.pairing.ScriptedPassword
import com.artemchep.keyguard.provider.nativeaccount.pairing.TEST_PAIRING_TIMINGS
import com.artemchep.keyguard.provider.nativeaccount.pairing.awaitCode
import com.artemchep.keyguard.provider.nativeaccount.pairing.awaitEnd
import com.artemchep.keyguard.provider.nativeaccount.pairing.confirmDigits
import com.artemchep.keyguard.provider.nativeaccount.pairing.count
import com.artemchep.keyguard.provider.nativeaccount.pairing.deviceAdds
import com.artemchep.keyguard.provider.nativeaccount.pairing.showingDevice
import com.artemchep.keyguard.provider.nativeaccount.pairing.statementIds
import com.artemchep.keyguard.provider.nativeaccount.pairing.testPairings
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.testEnrolment
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class NativePairingNetworkTest {
    @Test
    fun `losing a confirmation leaves no account and the same devices can retry with a fresh code`() = realTime {
        for (purpose in PairingPurpose.entries) {
            PairingDevices(purpose).use { devices ->
                devices.attempt(Cut(Side.Joiner, 1))
                devices.attempt()
            }
        }
    }
}

/** Exercise every encrypted DATA frame after verification, independently in both directions. */
internal fun pairingCuts() = realTime {
    for (purpose in PairingPurpose.entries) {
        val baseline = PairingDevices(purpose).use { it.attempt() }
        for ((side, frames) in baseline) {
            assertTrue(frames > 0)
            for (packet in 1..frames) {
                PairingDevices(purpose).use { it.attempt(Cut(side, packet)) }
            }
        }
    }
}

/** The device that has the account, and the new one. */
private enum class Side { Member, Joiner }

private data class Cut(
    val side: Side,
    val packet: Int,
)

private class PairingPackets(val cut: Cut?) {
    val verified = AtomicBoolean()
    val dropped = AtomicBoolean()
    val counts = Side.entries.associateWith { AtomicInteger() }

    // RelayForwardTransport's DATA excludes OPEN, ACCEPT, CREDIT and CLOSE.
    fun from(side: Side): suspend (ByteArray) -> Boolean = before@{ packet ->
        if (packet.firstOrNull()?.toInt() != 3) return@before true
        delay(if (cut == null) 75L else 5L)
        if (verified.get()) {
            val index = counts.getValue(side).incrementAndGet()
            if (cut == Cut(side, index)) dropped.set(true)
        }
        !dropped.get()
    }
}

private class PairingDevices(private val purpose: PairingPurpose) : AutoCloseable {
    private val relay = TestRelay()
    private val timings = TEST_PAIRING_TIMINGS.copy(idleMs = 3_000, lingerMs = 500)
    private val a = when (purpose) {
        PairingPurpose.AddDevice, PairingPurpose.Join -> showingDevice()
        PairingPurpose.Invite -> showingDevice(type = AccountType.Shareable)
        PairingPurpose.Recover -> firstDevice("A", type = AccountType.Shareable)
    }
    private val b = ReadingVault("B", relay, timings)

    suspend fun attempt(cut: Cut? = null): Map<Side, Int> = withTimeout(20_000) {
        val scope = this
        val context = "purpose=$purpose cut=$cut"
        val packets = PairingPackets(cut)
        val network = PairingNetwork(relay)
        network.beforeForward = packets.from(Side.Member)
        b.network.beforeForward = packets.from(Side.Joiner)
        val pairings = testPairings(a.manager, a.clock, a.sessions, relay, timings, network = network)
        val passwordA = ScriptedPassword(PASSWORD_A).prompt
        val passwordB = ScriptedPassword(PASSWORD_B).prompt
        val member = when (purpose) {
            PairingPurpose.AddDevice, PairingPurpose.Join -> pairings.show(a.accountId, "B", passwordA, scope)
            PairingPurpose.Invite -> pairings.invite(a.accountId, "Guest", "B", passwordA, scope)
            PairingPurpose.Recover -> pairings.showRecovery(a.accountId, "B", scope)
        }
        val joiner = when (purpose) {
            PairingPurpose.AddDevice, PairingPurpose.Join ->
                b.pairings.read(PairingPurpose.AddDevice, "A", passwordB, scope)

            PairingPurpose.Invite -> b.pairings.read(purpose, "A", passwordB, scope)

            PairingPurpose.Recover -> {
                val kit = checkNotNull(a.testAccount).draft.secrets.kitCode
                b.pairings.recover(RecoveryKit(testEnrolment.primitives).paper(kit), "A", passwordB, scope)
            }
        }
        val (shower, reader) = if (purpose == PairingPurpose.Join) joiner to member else member to joiner
        shower.showCode()
        reader.scanCode()
        reader.step.first { it == EnrollmentStep.Scanning }
        reader.submitCode(shower.awaitCode())
        val left = shower.step.filterIsInstance<EnrollmentStep.Verify>().first()
        val right = reader.step.filterIsInstance<EnrollmentStep.Verify>().first()
        assertTrue(left.sas == right.sas, context)
        packets.verified.set(true)
        shower.confirmDigits(left)
        reader.confirmDigits(right)
        val resultB = joiner.awaitEnd()
        val resultA = member.awaitEnd()
        assertEquals(cut != null, packets.dropped.get(), context)
        if (cut == null) {
            assertIs<EnrollmentStep.Done>(resultA, context)
            assertIs<EnrollmentStep.Done>(resultB, context)
        }
        if (cut?.packet == 1) assertIs<EnrollmentStep.Failed>(resultB, context)
        assertInstalled(resultA, resultB, context)
        packets.counts.mapValues { it.value.get() }
    }

    // Installation is local. The new device can have committed before the other one hears of it.
    private fun assertInstalled(
        resultA: EnrollmentStep,
        resultB: EnrollmentStep,
        context: String,
    ) {
        if (resultB is EnrollmentStep.Done) {
            assertEquals(1, b.tokens().size, context)
            val installed = b.device()
            try {
                assertTrue(installed.device in installed.deviceAdds(), context)
                assertTrue(a.device in installed.statementIds(), context)
                if (resultA is EnrollmentStep.Done) assertTrue(installed.device in a.deviceAdds(), context)
                installed.checkAgainstRebuild()
            } finally {
                installed.blobRoot.toFile().deleteRecursively()
            }
        } else {
            assertTrue(b.tokens().isEmpty(), context)
            assertEquals(0L, b.driver.count("nativeStatement"), context)
        }
        a.checkAgainstRebuild()
    }

    override fun close() {
        a.driver.close()
        b.driver.close()
        a.blobRoot.toFile().deleteRecursively()
    }
}
