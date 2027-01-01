package com.artemchep.keyguard.provider.nativeaccount.pairing

import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.crypto.NativeCipherEncryptor
import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.pair.PAIRING_STATEMENTS_LIMIT
import com.artemchep.keyguard.provider.keyguard.enroll.EnrollmentStep
import com.artemchep.keyguard.provider.keyguard.enroll.KeyguardPairingError
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardTransportFactory
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeApproval
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.testEnrolment
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * A device whose history a reader would refuse, past its bytes or its count of statements, does
 * not add the account to another device: its app ends the pairing before it shows a code or joins
 * a room, saying the account is too large. The reader's limits are lowered to the device's own
 * history, which is far below the real ones.
 */
class NativeTooLargePairingTest {
    private inline fun pairingTest(crossinline block: suspend (TestRelay, CoroutineScope) -> Unit) = realTime {
        val relay = TestRelay()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            block(relay, scope)
        } finally {
            scope.cancel()
        }
    }

    /** The parts of a pairing of this device's vault, as its launcher makes them, on [network]. */
    private fun SyncDevice.parts(network: PairingNetwork): NativePairingParts {
        val cryptoGenerator = NativeCryptoGenerator()
        return NativePairingParts(
            db = manager,
            crypto = testNativeCrypto,
            enrolment = testEnrolment,
            wrapping = testWrapping,
            changed = sessions,
            network = network,
            unlocked = Job(),
            transportFactory = KeyguardTransportFactory.RelayOnly,
            cryptoGenerator = cryptoGenerator,
            cipherEncryptor = NativeCipherEncryptor(cryptoGenerator, Base64ServiceImpl()),
            clock = clock,
            cleanup = pairingCleanup(manager),
            getPurchased = pairingPurchase,
            getAccounts = pairingAccounts,
            getAppLinkThisDevice = pairingDevice,
            timings = TEST_PAIRING_TIMINGS,
            sessions = sessions,
        )
    }

    @Test
    fun `a history a reader would refuse ends the pairing before a code is shown or a room is joined`() =
        pairingTest { relay, scope ->
            val a = showingDevice()
            val before = a.statementIds()
            val sent = checkNotNull(a.locked { testEnrolment.showerInputs(it, a.accountId) }).statements
            val bytes = sent.sumOf { it.size }
            // One byte short, one statement short, then exactly this history.
            val limits = listOf(bytes - 1 to sent.size, bytes to sent.size - 1, bytes to sent.size)
            limits.forEachIndexed { i, (statementsLimit, countLimit) ->
                val network = PairingNetwork(relay)
                val shower = NativeAddDeviceMemberPairing(
                    parts = a.parts(network),
                    scope = scope,
                    accountId = a.accountId,
                    peerLabel = "B",
                    password = { _, _ -> NativeApproval.Password(PASSWORD_A) },
                    statementsLimit = statementsLimit,
                    countLimit = countLimit,
                )
                try {
                    shower.showCode()
                    val first = withTimeout(PAIRING_TIMEOUT) {
                        shower.step.first { it is EnrollmentStep.ShowCode || it is EnrollmentStep.Failed }
                    }
                    val what = "limits $statementsLimit, $countLimit"
                    if (i < limits.lastIndex) {
                        val failed = assertIs<EnrollmentStep.Failed>(first, what)
                        assertEquals(KeyguardPairingError.TOO_LARGE, failed.reason, what)
                        assertEquals(
                            NativePairingException.Reason.HISTORY_FULL,
                            assertIs<NativePairingException>(failed.cause).reason,
                        )
                        assertEquals(0, network.opened.get(), "$what: a room was joined.")
                    } else {
                        assertIs<EnrollmentStep.ShowCode>(first, what)
                    }
                } finally {
                    shower.cancel()
                }
            }
            assertEquals(before, a.statementIds())
        }

    @Test
    fun recoveryChecksItsOwnBoxBudgetBeforeOpeningTheRoom() = pairingTest { relay, scope ->
        val host = showingDevice(type = AccountType.Shareable)
        host.locked { db ->
            db.nativeBoxQueries.insert(host.accountId, ByteArray(32), ByteArray(PAIRING_STATEMENTS_LIMIT + 1))
        }
        val network = PairingNetwork(relay)
        val recovery = NativeRecoverShowerPairing(host.parts(network), scope, host.accountId, "B")
        try {
            recovery.showCode()
            val first = withTimeout(PAIRING_TIMEOUT) {
                recovery.step.first { it is EnrollmentStep.ShowCode || it is EnrollmentStep.Failed }
            }
            val failed = assertIs<EnrollmentStep.Failed>(first)
            assertEquals(KeyguardPairingError.TOO_LARGE, failed.reason)
            assertEquals(
                NativePairingException.Reason.BOXES_FULL,
                assertIs<NativePairingException>(failed.cause).reason,
            )
            assertEquals(0, network.opened.get())
        } finally {
            recovery.cancel()
        }
    }
}
