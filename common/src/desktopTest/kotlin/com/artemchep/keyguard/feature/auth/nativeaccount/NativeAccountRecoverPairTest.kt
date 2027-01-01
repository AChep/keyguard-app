package com.artemchep.keyguard.feature.auth.nativeaccount

import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.core.store.bitwarden.P2pNetwork
import com.artemchep.keyguard.feature.auth.keyguard.FakePairing
import com.artemchep.keyguard.feature.auth.keyguard.KeyguardProducerTestScope
import com.artemchep.keyguard.feature.auth.keyguard.pairing.KeyguardPairing
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingStep
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingPurpose
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.provider.keyguard.KeyguardPasswordPrompt
import com.artemchep.keyguard.provider.keyguard.enroll.EnrollmentStep
import com.artemchep.keyguard.provider.keyguard.enroll.KeyguardPairingError
import com.artemchep.keyguard.provider.nativeaccount.pairing.NativeAccountPairingLauncher
import com.artemchep.keyguard.provider.nativeaccount.pairing.NativePairApproval
import com.artemchep.keyguard.provider.nativeaccount.pairing.NativePairingException
import com.artemchep.keyguard.provider.nativeaccount.pairing.NativeRelayTokenPrompt
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_pair_recover_helper_label
import com.artemchep.keyguard.res.native_pair_recover_peer_label
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The pairing's route for a recovery: the helper's side shows a code
 * and asks for no password; the new device's side reads one with the kit's code the person typed,
 * handed to each attempt as a copy, and wipes it once the screen goes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NativeAccountRecoverPairTest {
    private class Launcher : NativeAccountPairingLauncher {
        val calls = mutableListOf<String>()
        val pairings = mutableListOf<FakePairing>()

        /** What each recovery was handed, as it was when it was handed. */
        val kits = mutableListOf<String>()

        /** The arrays each recovery was handed. */
        val handed = mutableListOf<CharArray>()

        private fun pairing(call: String) = FakePairing().also {
            calls += call
            pairings += it
        }

        override fun signingPairing(
            accountId: String,
            invitee: String?,
            peerLabel: String,
            scope: CoroutineScope,
            approval: NativePairApproval,
            relayToken: NativeRelayTokenPrompt?,
            onJoined: (Id) -> Unit,
        ): KeyguardPairing = pairing("show")

        override fun read(
            purpose: PairingPurpose,
            peerLabel: String,
            password: KeyguardPasswordPrompt,
            scope: CoroutineScope,
            relayToken: NativeRelayTokenPrompt?,
            codeNetwork: P2pNetwork,
        ): KeyguardPairing = pairing("read:$purpose")

        override fun showRecovery(
            accountId: String,
            peerLabel: String,
            scope: CoroutineScope,
        ): KeyguardPairing = pairing("showRecovery:$accountId")

        override fun recover(
            kit: CharArray,
            peerLabel: String,
            password: KeyguardPasswordPrompt,
            scope: CoroutineScope,
            relayToken: NativeRelayTokenPrompt?,
        ): KeyguardPairing {
            kits += kit.concatToString()
            handed += kit
            return pairing("recover")
        }
    }

    @Test
    fun `the helper's side shows a code for recovery, with no password`() = runTest {
        val screen = KeyguardProducerTestScope(this)
        val launcher = Launcher()
        var asked = false
        screen.scope.launch {
            screen.create()
                .nativeAccountPairStateProducer(
                    accountId = "account",
                    launcher = launcher,
                    password = {
                        asked = true
                        "password"
                    },
                    helpsRecover = true,
                )
                .collect {}
        }
        runCurrent()
        assertEquals(listOf("showRecovery:account"), launcher.calls)
        assertEquals(listOf("showCode"), launcher.pairings.single().calls)
        assertTrue(Res.string.native_pair_recover_peer_label in screen.translated)
        assertFalse(asked)
        assertTrue(screen.persisted.isEmpty())
    }

    @Test
    fun `the new device's side reads a code with a copy of the kit at each attempt, and wipes it as the screen goes`() =
        runTest {
            val screen = KeyguardProducerTestScope(this)
            val launcher = Launcher()
            val typed = KIT.toCharArray()
            val kit = NativeTypedKit(typed)
            assertFalse(KIT in kit.toString())
            var state: NativeAccountPairState? = null
            screen.scope.launch {
                screen.create()
                    .nativeAccountPairStateProducer(
                        accountId = null,
                        launcher = launcher,
                        password = { "password" },
                        kit = kit,
                    )
                    .collect { state = it.getOrNull() }
            }
            runCurrent()
            assertEquals(listOf("recover"), launcher.calls)
            assertEquals(listOf(KIT), launcher.kits)
            assertTrue(Res.string.native_pair_recover_helper_label in screen.translated)
            // The copy it was handed is wiped once it returned.
            assertTrue(launcher.handed.single().all { it == '\u0000' })

            // A retry is a new pairing, with the kit again.
            val pairing = launcher.pairings.single()
            pairing.steps.value = EnrollmentStep.Failed(
                KeyguardPairingError.FAILED,
                NativePairingException(NativePairingException.Reason.KIT_RESTORES_NOBODY),
            )
            runCurrent()
            val failed = assertIs<PairingStep.Failed>(assertNotNull(state).step)
            assertNotNull(failed.onRetry).invoke()
            runCurrent()
            assertEquals(listOf(KIT, KIT), launcher.kits)

            // The screen goes: the kit goes with it.
            assertEquals(KIT, kit.copy().concatToString())
            screen.scope.cancel()
            runCurrent()
            assertTrue(kit.copy().all { it == '\u0000' })
            assertTrue(screen.persisted.isEmpty())
        }

    @Test
    fun `restoring a wiped kit goes back to Add without starting another recovery`() = runTest {
        val screen = KeyguardProducerTestScope(this)
        val launcher = Launcher()
        val kit = NativeTypedKit(KIT.toCharArray()).apply { wipe() }
        screen.create().nativeAccountPairStateProducer(
            accountId = null,
            launcher = launcher,
            password = { error("No prompt expected") },
            kit = kit,
        )
        runCurrent()
        assertTrue(launcher.calls.isEmpty())
        assertEquals(NavigationIntent.PopById("screen", exclusive = false), screen.navigations.single())
    }

    private companion object {
        const val KIT = "ABCD-EFGH-IJKL-MNOP-QRST-UVWX-YZ23-4567-ABCD-EFGH-IJKL-MNOP-QRST-UVWX"
    }
}
