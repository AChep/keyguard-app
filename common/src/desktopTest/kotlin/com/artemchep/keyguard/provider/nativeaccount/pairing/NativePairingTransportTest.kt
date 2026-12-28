package com.artemchep.keyguard.provider.nativeaccount.pairing

import com.artemchep.keyguard.feature.auth.keyguard.pairing.KeyguardPairing
import com.artemchep.keyguard.feature.nativeaccount.codec.RecoveryKit
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingPurpose
import com.artemchep.keyguard.feature.p2psync.transport.TransportPath
import com.artemchep.keyguard.provider.keyguard.enroll.EnrollmentStep
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardTransportFactory
import com.artemchep.keyguard.provider.keyguard.transport.SettledTransport
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.testEnrolment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Every pairing connects over relay forwarding, whose credit bounds what a slow side holds of
 * what the other sends: adding a device, an invitation and a recovery alike, on apps that race
 * WebRTC first for their sessions. WebRTC bounds neither a message it reassembles nor what it
 * receives ahead of the reader (`util/webrtc/README.md`).
 */
class NativePairingTransportTest {
    /** Passes for WebRTC, and opens first wherever it is raced; counts the connections it opened. */
    private val direct = AtomicInteger()

    private val preferring = KeyguardTransportFactory { context ->
        listOf(SettledTransport(context, TransportPath.HOST, direct))
    }

    /** The pairings of this device's vault, on an app that races [preferring]. */
    private fun SyncDevice.pairings(relay: TestRelay) =
        testPairings(manager, clock, sessions, relay, sessions = sessions, transportFactory = preferring)

    private inline fun pairingTest(crossinline block: suspend (TestRelay, CoroutineScope) -> Unit) = realTime {
        val relay = TestRelay()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            block(relay, scope)
        } finally {
            scope.cancel()
        }
    }

    /** Runs [shower], which shows a code, and [reader], which reads it, to their ends: both Done. */
    private suspend fun CoroutineScope.runToDone(
        shower: KeyguardPairing,
        reader: KeyguardPairing,
    ) {
        shower.showCode()
        person(shower)
        person(reader)
        reader.scanCode()
        withTimeout(PAIRING_TIMEOUT) { reader.step.first { it == EnrollmentStep.Scanning } }
        reader.submitCode(shower.awaitCode())
        assertIs<EnrollmentStep.Done>(reader.awaitEnd(), "the reader")
        assertIs<EnrollmentStep.Done>(shower.awaitEnd(), "the shower")
    }

    @Test
    fun `adding a device, an invitation and a recovery each connect over relay forwarding only`() =
        pairingTest { relay, scope ->
            // The connections each flow opened that are not relay forwarding.
            val opened = linkedMapOf<String, Int>()
            // Flow 1: a private account's device adds it to another.
            val own = showingDevice()
            val b = ReadingVault("B", relay, transportFactory = preferring)
            scope.runToDone(
                shower = own.pairings(relay).show(own.accountId, "B", ScriptedPassword(PASSWORD_A).prompt, scope),
                reader = b.pairings.read(PairingPurpose.AddDevice, "A", ScriptedPassword(PASSWORD_B).prompt, scope),
            )
            opened["adding a device"] = direct.getAndSet(0)

            // Flow 2: the host's device invites a person.
            val host = showingDevice("H", type = AccountType.Shareable)
            val guest = ReadingVault("G", relay, transportFactory = preferring)
            val hostPassword = ScriptedPassword(PASSWORD_A).prompt
            scope.runToDone(
                shower = host.pairings(relay).invite(host.accountId, "Ann", "G", hostPassword, scope),
                reader = guest.pairings.read(PairingPurpose.Invite, "H", ScriptedPassword(PASSWORD_B).prompt, scope),
            )
            opened["an invitation"] = direct.getAndSet(0)

            // Flow 3: a device of the host helps its person recover onto a new device.
            val helper = firstDevice("P", type = AccountType.Shareable)
            val kitCode = checkNotNull(helper.testAccount).draft.secrets.kitCode
            val vault = ReadingVault("N", relay, transportFactory = preferring)
            scope.runToDone(
                shower = helper.pairings(relay).showRecovery(helper.accountId, "N", scope),
                reader = vault.pairings.recover(
                    RecoveryKit(testEnrolment.primitives).paper(kitCode),
                    "P",
                    ScriptedPassword(PASSWORD_B).prompt,
                    scope,
                ),
            )
            opened["a recovery"] = direct.getAndSet(0)
            assertEquals(mapOf("adding a device" to 0, "an invitation" to 0, "a recovery" to 0), opened)
        }
}
