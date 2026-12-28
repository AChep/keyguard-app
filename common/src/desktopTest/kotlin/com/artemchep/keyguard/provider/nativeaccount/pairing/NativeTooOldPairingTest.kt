package com.artemchep.keyguard.provider.nativeaccount.pairing

import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.provider.keyguard.enroll.EnrollmentStep
import com.artemchep.keyguard.provider.keyguard.enroll.KeyguardPairingError
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.laterBuildSettings
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A device whose build is below the account's minimum version helps no pairing: adding the
 * account to another device, inviting, helping someone recover each end before a code is shown,
 * saying that this device needs a newer version of the app, and sign nothing.
 */
class NativeTooOldPairingTest {
    private inline fun pairingTest(crossinline block: suspend (TestRelay, CoroutineScope) -> Unit) = realTime {
        val relay = TestRelay()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            block(relay, scope)
        } finally {
            scope.cancel()
        }
    }

    /** A host's device whose own later build raised the minimum to 2: this build is too old for it. */
    private fun tooOld(type: AccountType): SyncDevice {
        val a = showingDevice(type = type)
        takeByHand(a, a, Bundle(statements = listOf(a.laterBuildSettings(2uL))))
        check(a.locked { a.store().isBelowMinimum() })
        return a
    }

    private fun SyncDevice.pairings(relay: TestRelay) =
        testPairings(manager, clock, sessions, relay, sessions = sessions)

    private suspend fun assertRefusedBeforeACode(
        device: SyncDevice,
        start: (NativeAccountPairings) -> com.artemchep.keyguard.feature.auth.keyguard.pairing.KeyguardPairing,
        relay: TestRelay,
    ) {
        val before = device.statementIds()
        val pairing = start(device.pairings(relay))
        // Every step it shows, from before it is asked for a code: a code that flashed is seen.
        val seen = java.util.Collections.synchronizedList(ArrayList<EnrollmentStep>())
        val watching = CoroutineScope(Dispatchers.Unconfined).launch(start = CoroutineStart.UNDISPATCHED) {
            pairing.step.collect { seen += it }
        }
        try {
            pairing.showCode()
            val end = assertIs<EnrollmentStep.Failed>(pairing.awaitEnd())
            assertEquals(KeyguardPairingError.UPDATE_REQUIRED, end.reason)
        } finally {
            watching.cancel()
        }
        assertTrue(seen.none { it is EnrollmentStep.ShowCode }, "A code was shown: $seen")
        assertEquals(before, device.statementIds())
    }

    @Test
    fun `adding the account to another device is refused before a code is shown`() = pairingTest { relay, scope ->
        val a = tooOld(AccountType.Private)
        assertRefusedBeforeACode(a, { it.show(a.accountId, "B", ScriptedPassword(PASSWORD_A).prompt, scope) }, relay)
    }

    @Test
    fun `inviting is refused before a code is shown`() = pairingTest { relay, scope ->
        val a = tooOld(AccountType.Shareable)
        assertRefusedBeforeACode(
            a,
            { it.invite(a.accountId, "Ann", "B", ScriptedPassword(PASSWORD_A).prompt, scope) },
            relay,
        )
    }

    @Test
    fun `helping someone recover is refused before a code is shown`() = pairingTest { relay, scope ->
        val a = tooOld(AccountType.Shareable)
        assertRefusedBeforeACode(a, { it.showRecovery(a.accountId, "B", scope) }, relay)
    }
}
