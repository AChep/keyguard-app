package com.artemchep.keyguard.feature.auth.nativeaccount

import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.P2pGroupId
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.feature.auth.keyguard.FakePairing
import com.artemchep.keyguard.feature.auth.keyguard.KeyguardProducerTestScope
import com.artemchep.keyguard.feature.auth.keyguard.TEST_EXPIRES_AT
import com.artemchep.keyguard.feature.auth.keyguard.TEST_TRANSLATED
import com.artemchep.keyguard.feature.auth.keyguard.pairing.KeyguardPairing
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingStep
import com.artemchep.keyguard.feature.auth.keyguard.testPairingCode
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pair.NativePairingCode
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingPurpose
import com.artemchep.keyguard.feature.p2psync.enroll.DisplayMode
import com.artemchep.keyguard.feature.p2psync.enroll.EnrollmentRole
import com.artemchep.keyguard.provider.keyguard.KeyguardPasswordPrompt
import com.artemchep.keyguard.provider.keyguard.enroll.EnrollmentStep
import com.artemchep.keyguard.provider.keyguard.enroll.KeyguardPairingError
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeApproval
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeSigningAction
import com.artemchep.keyguard.provider.nativeaccount.pairing.NativeAccountPairingLauncher
import com.artemchep.keyguard.provider.nativeaccount.pairing.NativePairApproval
import com.artemchep.keyguard.provider.nativeaccount.pairing.NativePairingException
import com.artemchep.keyguard.provider.nativeaccount.pairing.NativeRelayTokenPrompt
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_pair_invitee_label
import com.artemchep.keyguard.res.native_pair_peer_label
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val ACCOUNT_ID = "account"

/** A native account's code, its secret all ones. */
private fun testNativeCode(): String = NativePairingCode(
    secret = ByteArray(32) { 1 },
    showerKey = PublicBytes(ByteArray(32) { 2 }),
    expiresAt = TEST_EXPIRES_AT.epochSeconds,
    relay = null,
    ice = null,
    purpose = PairingPurpose.AddDevice,
).toText()

class NativeAccountPairStateProducerTest {
    @Test
    fun `with an account and an invitee it invites, showing a code`() = runTest {
        val harness = Harness(this, accountId = ACCOUNT_ID, invitee = "Ann")
        val states = harness.states()
        runCurrent()

        assertEquals(PairingStep.Starting, states.ok().step)
        assertEquals(listOf(ACCOUNT_ID to "Ann"), harness.launcher.invitations)
        val (accountId, pairing) = harness.launcher.pairings.single()
        assertEquals(ACCOUNT_ID, accountId)
        assertEquals(listOf("showCode"), pairing.calls)
        assertTrue(Res.string.native_pair_invitee_label in harness.screen.translated)
        val approval = harness.launcher.request(NativeSigningAction.Pair(), false)
        assertIs<NativeApproval.Password>(approval)
        harness.launcher.onJoined(Id.of(ByteArray(32) { 1 }))
        pairing.steps.value = EnrollmentStep.Done(P2pGroupId("joined"))
        runCurrent()
        assertNotNull(states.ok().onGiveAccess)
    }

    @Test
    fun `with an account it shows a code at once, and both devices show the digits`() = runTest {
        val harness = Harness(this, accountId = ACCOUNT_ID)
        val states = harness.states()
        runCurrent()

        val state = states.ok()
        assertEquals(PairingStep.Starting, state.step)
        val (accountId, pairing) = harness.launcher.pairings.single()
        assertEquals(ACCOUNT_ID, accountId)
        assertEquals(listOf("showCode"), pairing.calls)
        assertEquals(TEST_TRANSLATED, harness.launcher.peerLabel)
        assertTrue(Res.string.native_pair_peer_label in harness.screen.translated)

        val code = testNativeCode()
        pairing.steps.value = EnrollmentStep.ShowCode(code = code, expiresAt = TEST_EXPIRES_AT)
        runCurrent()
        assertEquals(code, assertIs<PairingStep.ShowCode>(states.ok().step).code)

        // The device that shows the code shows the digits too: nothing is typed.
        pairing.steps.value = EnrollmentStep.Verify(
            sas = "123456",
            peerLabel = TEST_TRANSLATED,
            role = EnrollmentRole.MEMBER,
            display = DisplayMode.DISPLAYER,
            bothShow = true,
        )
        runCurrent()
        val verify = assertIs<PairingStep.Verify>(states.ok().step)
        assertTrue(verify.bothShow)
        assertFalse(verify.entered)
        assertNotNull(verify.onApprove).invoke()
        assertEquals("approve", pairing.calls.last())
        assertTrue(harness.screen.persisted.isEmpty())
    }

    @Test
    fun `a hosted relay refusal offers Premium and allows scanning another code`() = runTest {
        val harness = Harness(this, accountId = null)
        val states = harness.states()
        runCurrent()
        val pairing = harness.launcher.pairings.single().second
        pairing.steps.value = EnrollmentStep.Failed(KeyguardPairingError.RELAY_PREMIUM_REQUIRED)
        runCurrent()
        assertTrue(states.ok().pairingRequiresPremium)
        assertNotNull(assertIs<PairingStep.Failed>(states.ok().step).onRetry).invoke()
        runCurrent()
        assertFalse(states.ok().pairingRequiresPremium)
        assertEquals(listOf("scanCode"), harness.launcher.pairings.last().second.calls)
    }

    @Test
    fun `a hosted relay refusal after showing a code offers Premium until the owner retries`() = runTest {
        val harness = Harness(this, accountId = ACCOUNT_ID)
        val states = harness.states()
        runCurrent()
        val pairing = harness.launcher.pairings.single().second
        pairing.steps.value = EnrollmentStep.ShowCode(code = testNativeCode(), expiresAt = TEST_EXPIRES_AT)
        runCurrent()
        pairing.steps.value = EnrollmentStep.Failed(KeyguardPairingError.RELAY_PREMIUM_REQUIRED)
        runCurrent()
        assertTrue(states.ok().pairingRequiresPremium)
        assertNotNull(assertIs<PairingStep.ShowCode>(states.ok().step).onNewCode).invoke()
        runCurrent()
        assertFalse(states.ok().pairingRequiresPremium)
    }

    @Test
    fun `a pairing that ends offers a new code, with what went wrong`() = runTest {
        val harness = Harness(this, accountId = ACCOUNT_ID)
        val states = harness.states()
        runCurrent()

        val pairing = harness.launcher.pairings.single().second
        pairing.steps.value = EnrollmentStep.ShowCode(code = testNativeCode(), expiresAt = TEST_EXPIRES_AT)
        runCurrent()
        pairing.steps.value = EnrollmentStep.Failed(
            KeyguardPairingError.FAILED,
            NativePairingException(NativePairingException.Reason.CHANGED),
        )
        runCurrent()
        val failed = assertIs<PairingStep.ShowCode>(states.ok().step)
        assertEquals(KeyguardPairingError.FAILED, failed.error)
        assertEquals(TEST_TRANSLATED, failed.message)

        assertNotNull(failed.onNewCode).invoke()
        runCurrent()
        assertEquals(2, harness.launcher.pairings.size)
        assertTrue("cancel" in pairing.calls)
        assertEquals(listOf("showCode"), harness.launcher.pairings.last().second.calls)
    }

    @Test
    fun `without an account it reads a code of the purpose the person chose`() = runTest {
        listOf(false to PairingPurpose.AddDevice, true to PairingPurpose.Invite).forEach { (invited, purpose) ->
            val harness = Harness(this, accountId = null, invited = invited)
            harness.states()
            runCurrent()
            assertEquals(listOf(purpose), harness.launcher.purposes)
            assertNull(harness.launcher.pairings.single().first)
        }
    }

    @Test
    fun `without an account it reads a code, and hands over only what reads as one`() = runTest {
        val harness = Harness(this, accountId = null)
        val states = harness.states()
        runCurrent()

        val (accountId, pairing) = harness.launcher.pairings.single()
        assertNull(accountId)
        assertEquals(listOf("scanCode"), pairing.calls)
        pairing.steps.value = EnrollmentStep.Scanning
        runCurrent()

        val empty = assertIs<PairingStep.Scan>(states.ok().step)
        empty.onCode("not a code")
        runCurrent()
        assertNotNull(assertIs<PairingStep.Scan>(states.ok().step).code.error)
        assertEquals(listOf("scanCode"), pairing.calls)

        // A code of linked devices is handed over: the pairing says it is another kind.
        val linked = testPairingCode(member = false)
        assertIs<PairingStep.Scan>(states.ok().step).onCode(linked)
        runCurrent()
        assertEquals("submitCode:$linked", pairing.calls.last())

        val code = testNativeCode()
        assertIs<PairingStep.Scan>(states.ok().step).onCode(" $code ")
        runCurrent()
        assertEquals("submitCode:$code", pairing.calls.last())
        assertNull(assertIs<PairingStep.Scan>(states.ok().step).code.error)

        // The digits, confirmed on this device, then the account.
        pairing.steps.value = EnrollmentStep.Verify(
            sas = "123456",
            peerLabel = TEST_TRANSLATED,
            role = EnrollmentRole.JOINER,
            display = DisplayMode.SCANNER,
            confirmed = true,
            bothShow = true,
        )
        runCurrent()
        val waiting = assertIs<PairingStep.Verify>(states.ok().step)
        assertNull(waiting.onApprove)
        pairing.steps.value = EnrollmentStep.Done(P2pGroupId("new"))
        runCurrent()
        assertIs<PairingStep.Done>(states.ok().step)
        // A code is a secret: nothing of the screen is persisted.
        assertTrue(harness.screen.persisted.isEmpty())
    }
}

private class FakeNativeLauncher : NativeAccountPairingLauncher {
    /** The pairings started, with the account of each that shows a code. */
    val pairings = mutableListOf<Pair<String?, FakePairing>>()

    var peerLabel: String? = null
    lateinit var onJoined: (Id) -> Unit
    lateinit var request: NativePairApproval

    override fun signingPairing(
        accountId: String,
        invitee: String?,
        peerLabel: String,
        scope: CoroutineScope,
        approval: NativePairApproval,
        onJoined: (Id) -> Unit,
    ): KeyguardPairing = FakePairing().also {
        if (invitee != null) invitations += accountId to invitee
        this.onJoined = onJoined
        this.request = approval
        this.peerLabel = peerLabel
        pairings += accountId to it
    }

    /** The purpose of each code read, in order. */
    val purposes = mutableListOf<PairingPurpose>()

    override fun read(
        purpose: PairingPurpose,
        peerLabel: String,
        password: KeyguardPasswordPrompt,
        scope: CoroutineScope,
        relayToken: NativeRelayTokenPrompt?,
    ): KeyguardPairing = FakePairing().also {
        this.peerLabel = peerLabel
        purposes += purpose
        pairings += null to it
    }

    /** The invitations started, each with the account and the name the host typed. */
    val invitations = mutableListOf<Pair<String, String>>()

    override fun showRecovery(
        accountId: String,
        peerLabel: String,
        scope: CoroutineScope,
    ): KeyguardPairing = FakePairing().also { pairings += accountId to it }

    override fun recover(
        kit: CharArray,
        peerLabel: String,
        password: KeyguardPasswordPrompt,
        scope: CoroutineScope,
        relayToken: NativeRelayTokenPrompt?,
    ): KeyguardPairing = FakePairing().also { pairings += null to it }
}

private class Harness(
    testScope: TestScope,
    private val accountId: String?,
    private val invitee: String? = null,
    private val invited: Boolean = false,
) {
    val screen = KeyguardProducerTestScope(testScope)

    val launcher = FakeNativeLauncher()

    fun states(): StateFlow<Loadable<NativeAccountPairState>?> {
        val sink = MutableStateFlow<Loadable<NativeAccountPairState>?>(null)
        screen.scope.launch {
            screen.create()
                .nativeAccountPairStateProducer(
                    accountId = accountId,
                    launcher = launcher,
                    password = { "password" },
                    invitee = invitee,
                    invited = invited,
                    giveAccess = { { } },
                )
                .collect { sink.value = it }
        }
        return sink
    }
}

private fun StateFlow<Loadable<NativeAccountPairState>?>.ok() = assertNotNull(value?.getOrNull())
