package com.artemchep.keyguard.provider.nativeaccount.pairing

import com.artemchep.keyguard.feature.nativeaccount.pair.PairingPurpose
import com.artemchep.keyguard.feature.p2psync.enroll.DisplayMode
import com.artemchep.keyguard.provider.keyguard.enroll.EnrollmentStep
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

/**
 * How each person confirms the digits: the one whose device showed the code types them, since
 * anyone who saw the code could have read it, and the one whose device read it approves them.
 */
class NativePairingDigitsTest {
    @Test
    fun `the showing device confirms only with the right digits, which it may type again`() =
        pairingTest { relay, scope ->
            val a = showingDevice()
            val b = ReadingVault("B", relay)
            val before = a.statementIds()
            val shower = testPairings(a.manager, a.clock, a.sessions, relay, sessions = a.sessions)
                .show(a.accountId, "B", ScriptedPassword(PASSWORD_A).prompt, scope)
            val reader = b.pairings.read(PairingPurpose.AddDevice, "A", ScriptedPassword(PASSWORD_B).prompt, scope)
            shower.showCode()
            reader.scanCode()
            withTimeout(PAIRING_TIMEOUT) { reader.step.first { it == EnrollmentStep.Scanning } }
            reader.submitCode(shower.awaitCode())
            val shown = reader.awaitVerify()
            assertEquals(DisplayMode.SCANNER, shown.display)
            assertEquals(DisplayMode.DISPLAYER, shower.awaitVerify().display)
            val wrong = shown.sas.map { if (it == '9') '0' else it + 1 }.joinToString("")

            // A tap is not enough on the device that showed the code, and wrong digits only count.
            shower.approve()
            shower.enterDigits(wrong)
            shower.enterDigits(wrong)
            // The device that read the code types nothing.
            reader.enterDigits(shown.sas)
            delay(SETTLE_MS)
            val missed = shower.awaitVerify()
            assertEquals(2, missed.misses)
            assertFalse(missed.confirmed)
            assertFalse(reader.awaitVerify().confirmed)

            // Spaces do not count.
            shower.enterDigits(shown.sas.take(3) + " " + shown.sas.drop(3))
            withTimeout(PAIRING_TIMEOUT) {
                shower.step.first { it is EnrollmentStep.Verify && it.confirmed }
            }
            assertEquals(before, a.statementIds())
            reader.approve()
            assertIs<EnrollmentStep.Done>(reader.awaitEnd())
            assertIs<EnrollmentStep.Done>(shower.awaitEnd())
            assertEquals(1, b.tokens().size)
        }
}

/** Long enough for a confirmation that should not happen to show. */
private const val SETTLE_MS = 200L
