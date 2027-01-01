package com.artemchep.keyguard.provider.nativeaccount.pairing

import com.artemchep.keyguard.common.exception.PremiumException
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.model.DAppLinkThisDevice
import com.artemchep.keyguard.common.model.Premium
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetAppLinkThisDevice
import com.artemchep.keyguard.common.usecase.GetPurchased
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.core.store.bitwarden.P2pNetwork
import com.artemchep.keyguard.feature.auth.keyguard.pairing.KeyguardPairing
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.pair.CodeRead
import com.artemchep.keyguard.feature.nativeaccount.pair.NativePairingCode
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingPurpose
import com.artemchep.keyguard.feature.p2psync.enroll.DisplayMode
import com.artemchep.keyguard.feature.p2psync.enroll.EnrollmentRole
import com.artemchep.keyguard.provider.keyguard.enroll.EnrollmentStep
import com.artemchep.keyguard.provider.keyguard.enroll.KeyguardPairingError
import com.artemchep.keyguard.provider.keyguard.session.eventually
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeApproval
import com.artemchep.keyguard.provider.nativeaccount.link.LinkedVault
import com.artemchep.keyguard.provider.nativeaccount.link.NativeRelayStorage
import com.artemchep.keyguard.provider.nativeaccount.link.awaitSynced
import com.artemchep.keyguard.provider.nativeaccount.link.nameOf
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeAccountChanged
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType as NativeAccountType

/**
 * Adding a native account to a second device that shows the code, which the device that has the
 * account reads: what ends the pairing on each side, and what each side keeps of it.
 */
@Suppress("TooManyFunctions") // One function per scenario.
class NativeJoinCodePairingTest {
    /** Keeps the very arrays drawn, so a test sees whether their owner wiped them. */
    private class DrawsCrypto : NativeAccountCrypto by testNativeCrypto {
        val draws: MutableList<ByteArray> = Collections.synchronizedList(mutableListOf())

        override fun randomBytes(size: Int): ByteArray = testNativeCrypto.randomBytes(size).also { draws += it }
    }

    @Test
    fun `the new device ends with the account and its relay, and both sync`() = pairingTest { relay, scope ->
        val a = showingDevice()
        val b = ReadingVault("B", relay)
        val before = a.statementIds()
        val run = JoinPairing(a, b, relay, scope)
        run.read()
        val typed = run.joiner.awaitVerify()
        val approved = run.member.awaitVerify()
        assertEquals(DisplayMode.DISPLAYER to EnrollmentRole.JOINER, typed.display to typed.role)
        assertEquals(DisplayMode.SCANNER to EnrollmentRole.MEMBER, approved.display to approved.role)
        assertEquals(typed.sas, approved.sas)
        // A tap is not enough on the device that showed the code: it can not know who read it.
        run.joiner.approve()
        run.member.approve()
        delay(SETTLE_MS)
        assertFalse(run.joiner.awaitVerify().confirmed)
        assertEquals(0, run.passwordA.asked.get())
        run.joiner.enterDigits(typed.sas)
        run.assertDone()

        val token = b.tokens().single()
        assertEquals(a.token.account, token.account)
        assertEquals(a.token.person, token.person)
        assertEquals(a.token.relayUrl, token.relayUrl)
        assertFalse(token.installedBeforePeer)
        val device = b.device()
        assertEquals(before + device.device, a.statementIds())
        assertEquals(a.statementIds(), device.statementIds())
        a.checkAgainstRebuild()
        device.checkAgainstRebuild()
        val vaults = listOf(LinkedVault(a, relay), LinkedVault(device, relay))
        try {
            vaults.forEach { it.hold() }
            val one = noteRow("Made on A")
            a.saved(NativeChange.NewItem(one))
            eventually { device.nameOf(one.cipherId) == "Made on A" }
            val two = noteRow("Made on B")
            device.saved(NativeChange.NewItem(two))
            eventually { a.nameOf(two.cipherId) == "Made on B" }
            awaitSynced(a, device)
        } finally {
            vaults.forEach { it.close() }
        }
    }

    @Test
    fun `a vault the new device has already is refused before the other device adds anything`() =
        pairingTest { relay, scope ->
            val a = showingDevice()
            val b = ReadingVault("B", relay)
            JoinPairing(a, b, relay, scope).run()
            val after = a.statementIds()

            val again = JoinPairing(a, b, relay, scope)
            again.confirmBoth()
            again.read()
            assertReason(NativePairingException.Reason.HELD, again.joiner)
            assertIs<EnrollmentStep.Failed>(again.member.awaitEnd())
            assertEquals(0, again.passwordA.asked.get())
            assertEquals(after, a.statementIds())
            assertEquals(1, b.tokens().size)
        }

    @Test
    fun `a pending cleanup of the vault is refused before the other device adds anything`() =
        pairingTest { relay, scope ->
            val a = showingDevice()
            val b = ReadingVault("B", relay)
            b.database.nativeCleanupQueries.insert("old", a.token.account, "laterKind", "target")
            val before = a.statementIds()
            val run = JoinPairing(a, b, relay, scope)
            run.confirmBoth()
            run.read()
            assertReason(NativePairingException.Reason.CLEANUP_PENDING, run.joiner)
            assertIs<EnrollmentStep.Failed>(run.member.awaitEnd())
            assertEquals(0, run.passwordA.asked.get())
            assertEquals(before, a.statementIds())
            assertNothingOn(b)
        }

    @Test
    fun `no code shows where the new device's password is cancelled`() = pairingTest { relay, scope ->
        val a = showingDevice()
        val crypto = DrawsCrypto()
        val b = ReadingVault("B", relay, crypto = crypto)
        val run = JoinPairing(a, b, relay, scope, passwordB = ScriptedPassword(null))
        run.joiner.showCode()
        assertEnds(KeyguardPairingError.CANCELLED, run.joiner)
        assertEquals(1, run.passwordB.asked.get())
        assertEquals(0, b.network.opened.get())
        // Neither its keys nor a code were made.
        assertTrue(crypto.draws.isEmpty())
        assertNothingOn(b)
    }

    @Test
    fun `a cancelled password on the device that has the account leaves nothing on either`() =
        pairingTest { relay, scope ->
            val a = showingDevice()
            val b = ReadingVault("B", relay)
            val before = a.statementIds()
            val run = JoinPairing(a, b, relay, scope, passwordA = ScriptedPassword(null))
            run.confirmBoth()
            run.read()
            assertEnds(KeyguardPairingError.CANCELLED, run.member)
            assertIs<EnrollmentStep.Failed>(run.joiner.awaitEnd())
            assertEquals(before, a.statementIds())
            assertNothingOn(b)
        }

    @Test
    fun `a wrong password on the device that has the account is asked again`() = pairingTest { relay, scope ->
        val a = showingDevice()
        val b = ReadingVault("B", relay)
        val run = JoinPairing(a, b, relay, scope, passwordA = ScriptedPassword("wrong", PASSWORD_A))
        run.run()
        assertEquals(listOf(false, true), run.retries)
        assertEquals(1, b.tokens().size)
    }

    @Test
    fun `digits rejected on either side leave nothing on either`() = pairingTest { relay, scope ->
        for (rejects in listOf(EnrollmentRole.MEMBER, EnrollmentRole.JOINER)) {
            val a = showingDevice()
            val b = ReadingVault("B", relay)
            val before = a.statementIds()
            val run = JoinPairing(a, b, relay, scope)
            scope.person(run.joiner, confirm = rejects != EnrollmentRole.JOINER)
            scope.person(run.member, confirm = rejects != EnrollmentRole.MEMBER)
            run.read()
            val (says, hears) = if (rejects == EnrollmentRole.MEMBER) {
                run.member to run.joiner
            } else {
                run.joiner to run.member
            }
            assertEnds(KeyguardPairingError.CANCELLED, says)
            assertEnds(KeyguardPairingError.REJECTED, hears)
            assertEquals(0, run.passwordA.asked.get())
            assertEquals(before, a.statementIds())
            assertNothingOn(b)
        }
    }

    @Test
    fun `each direction refuses the codes of the others before it connects`() = pairingTest { relay, scope ->
        val a = showingDevice()
        val b = ReadingVault("B", relay)
        val before = a.statementIds()
        for (purpose in PairingPurpose.entries) {
            if (purpose != PairingPurpose.Join) {
                val run = JoinPairing(a, b, relay, scope)
                run.read(a.codeOf(purpose))
                assertEnds(KeyguardPairingError.WRONG_KIND, run.member)
                assertEquals(0, run.networkA.opened.get(), "$purpose")
            }
            if (purpose != PairingPurpose.AddDevice) {
                val password = ScriptedPassword(PASSWORD_B)
                val reader = b.pairings.read(PairingPurpose.AddDevice, "A", password.prompt, scope)
                reader.scanCode()
                reader.submitCode(a.codeOf(purpose))
                assertEnds(KeyguardPairingError.WRONG_KIND, reader)
                assertEquals(0, password.asked.get(), "$purpose")
                assertEquals(0, b.network.opened.get(), "$purpose")
            }
        }
        assertEquals(before, a.statementIds())
        assertNothingOn(b)
    }

    @Test
    fun `an expired, changed or unusable code is refused by the device that has the account`() =
        pairingTest { relay, scope ->
            val a = showingDevice()
            val b = ReadingVault("B", relay)
            val cases = listOf(
                a.codeOf(PairingPurpose.Join, expiresIn = -60) to KeyguardPairingError.EXPIRED,
                "KGP:NOTACODE" to KeyguardPairingError.INVALID_CODE,
                a.codeOf(PairingPurpose.Join, relay = "wss:///missing-host") to KeyguardPairingError.INVALID_CODE,
            )
            for ((code, error) in cases) {
                val run = JoinPairing(a, b, relay, scope)
                run.read(code)
                assertEnds(error, run.member)
                assertEquals(0, run.networkA.opened.get(), "$error")
            }
            // Another key than the code's: whoever answers in its room is not the device that shows it.
            val run = JoinPairing(a, b, relay, scope)
            val code = run.code()
            val at = NativePairingCode.PREFIX.length + 70
            run.read(code.substring(0, at) + (if (code[at] == 'A') 'B' else 'A') + code.substring(at + 1))
            assertEnds(KeyguardPairingError.MISMATCH, run.member)
            assertIs<EnrollmentStep.ShowCode>(run.joiner.step.value)
        }

    @Test
    fun `a shown code that expires ends the pairing, and the next one is new`() = pairingTest { relay, scope ->
        val a = showingDevice()
        val b = ReadingVault("B", relay, timings = TEST_PAIRING_TIMINGS.copy(codeLifetimeMs = 1_500L))
        val codes = List(2) {
            val run = JoinPairing(a, b, relay, scope)
            val code = (NativePairingCode.readText(run.code()) as CodeRead.Ok).code
            assertEnds(KeyguardPairingError.EXPIRED, run.joiner)
            code
        }
        assertNotEquals(codes[0].showerKey, codes[1].showerKey)
        assertFalse(codes[0].secret.contentEquals(codes[1].secret))
        assertNothingOn(b)
    }

    @Test
    fun `the code's secret and the new device's keys are wiped on every way out`() = pairingTest { relay, scope ->
        suspend fun assertWiped(
            crypto: DrawsCrypto,
            pairing: KeyguardPairing,
            how: String,
        ) {
            pairing.awaitEnd()
            // The two secrets of the device, the code's, and the nonce of the digits.
            assertTrue(crypto.draws.size >= SECRET_DRAWS, how)
            eventually { crypto.draws.take(SECRET_DRAWS).all { bytes -> bytes.all { it == 0.toByte() } } }
        }

        val a = showingDevice()
        val short = TEST_PAIRING_TIMINGS.copy(codeLifetimeMs = 1_500L)
        for (how in listOf("expired", "cancelled", "cancelled at the digits", "done")) {
            val crypto = DrawsCrypto()
            val timings = if (how == "expired") short else TEST_PAIRING_TIMINGS
            val b = ReadingVault("B", relay, timings = timings, crypto = crypto)
            val run = JoinPairing(a, b, relay, scope)
            when (how) {
                "expired" -> run.code()

                "cancelled" -> {
                    run.code()
                    run.joiner.cancel()
                }

                "cancelled at the digits" -> {
                    run.read()
                    run.joiner.awaitVerify()
                    run.joiner.cancel()
                }

                "done" -> run.run()
            }
            assertWiped(crypto, run.joiner, how)
            run.member.cancel()
        }
    }

    @Test
    fun `an account removed before or during a pairing that reads a code adds nothing`() = pairingTest { relay, scope ->
        for (early in listOf(true, false)) {
            val a = showingDevice()
            val b = ReadingVault("B", relay)
            val remove: suspend () -> Unit = {
                removeAccountUseCase(a.manager, a.sessions)(setOf(AccountId(a.accountId))).bind()
            }
            val passwordA = ScriptedPassword(PASSWORD_A) { if (!early) remove() }
            val run = JoinPairing(a, b, relay, scope, passwordA = passwordA)
            run.confirmBoth()
            val code = run.code()
            run.scan()
            // The account was there as the pairing started.
            if (early) remove()
            run.member.submitCode(code)
            assertReason(NativePairingException.Reason.GONE, run.member)
            assertEquals(if (early) 0 else 1, passwordA.asked.get())
            if (early) {
                assertEquals(0, run.networkA.opened.get())
            } else {
                assertIs<EnrollmentStep.Failed>(run.joiner.awaitEnd())
            }
            assertNothingOn(b)
        }
    }

    @Test
    fun `a removal of the account or the new device before message 3 keeps the person's keys from it`() =
        pairingTest { relay, scope ->
            for (wholeAccount in listOf(true, false)) {
                val a = showingDevice()
                val b = ReadingVault("B", relay)
                val before = a.deviceAdds()
                var removed = false
                // Told between the store of the deviceAdd and message 3.
                val changed = NativeAccountChanged { accountId ->
                    if (!removed) {
                        removed = true
                        runBlocking {
                            if (wholeAccount) {
                                removeAccountUseCase(a.manager, a.sessions)(setOf(AccountId(accountId))).bind()
                            } else {
                                val added = (a.deviceAdds() - before).single()
                                assertIs<NativeHostAnswer.Signed>(a.removeDevice(added))
                            }
                        }
                    }
                    a.sessions.changed(accountId)
                }
                val run = JoinPairing(a, b, relay, scope, changed = changed)
                run.confirmBoth()
                run.read()
                assertReason(NativePairingException.Reason.REMOVED, run.member)
                assertIs<EnrollmentStep.Failed>(run.joiner.awaitEnd())
                assertTrue(removed)
                assertNothingOn(b)
            }
        }

    @Test
    fun `an invitation shows its code only on the host's device`() = pairingTest { relay, scope ->
        val a = showingDevice(type = NativeAccountType.Shareable)
        val b = ReadingVault("B", relay)
        val host = testPairings(a.manager, a.clock, a.sessions, relay, sessions = a.sessions)
            .invite(a.accountId, "Ann", "B", ScriptedPassword(PASSWORD_A).prompt, scope)
        val guest = b.pairings.read(PairingPurpose.Invite, "A", ScriptedPassword(PASSWORD_B).prompt, scope)
        host.scanCode()
        guest.showCode()
        delay(SETTLE_MS)
        assertEquals(EnrollmentStep.Method, host.step.value)
        assertEquals(EnrollmentStep.Method, guest.step.value)
    }
}

/**
 * The relays of a pairing whose new device shows the code: the code names the one the devices
 * meet at, and the account keeps its own. An access token goes only to the relay it is for.
 */
@Suppress("TooManyFunctions") // One function per scenario.
class NativeJoinCodeRelayTest {
    private companion object {
        const val VAULT_URL = "wss://vault.example.org"
        const val VAULT = "$VAULT_URL/v1/ws"
        const val MEET_URL = "wss://meet.example.org"
        const val MEET = "$MEET_URL/v1/ws"

        val VAULT_NETWORK = P2pNetwork(
            relayUrl = VAULT_URL,
            iceUrl = "https://vault.example.org/ice",
            accessToken = "vault-token",
            relayStorage = false,
        )
    }

    /** The access tokens each relay was given by one device, in order. */
    private fun PairingNetwork.attempts(accepts: (String?) -> Boolean = { true }): List<Pair<String, String?>> {
        val attempts = Collections.synchronizedList(mutableListOf<Pair<String, String?>>())
        this.accepts = { endpoint ->
            attempts += endpoint.webSocketUrl to endpoint.token
            accepts(endpoint.token)
        }
        return attempts
    }

    private suspend fun account(network: P2pNetwork = VAULT_NETWORK): SyncDevice = showingDevice().also { a ->
        assertTrue(NativeRelayStorage(a.manager).set(a.accountId, network))
    }

    @Test
    fun `the account keeps its relay, and each token goes only to its own`() = pairingTest { relay, scope ->
        val a = account()
        val b = ReadingVault("B", relay)
        // Neither device saved a token for either relay.
        b.savedNetwork = P2pNetwork(relayUrl = "wss://other.example.org", accessToken = "other-token")
        val attemptsB = b.network.attempts()
        val promptsA = ScriptedToken("wrong-token", "meet-token")
        val promptsB = ScriptedToken("own-token")
        val run = JoinPairing(
            a,
            b,
            relay,
            scope,
            settingsA = P2pNetwork(relayUrl = "wss://third.example.org", accessToken = "third-token"),
            tokenA = promptsA.prompt,
            tokenB = promptsB.prompt,
            codeNetwork = P2pNetwork(relayUrl = MEET_URL, accessToken = "meet-token"),
        )
        val attemptsA = run.networkA.attempts { it == "meet-token" }
        run.run()
        assertEquals(listOf(MEET to null, MEET to "wrong-token", MEET to "meet-token"), attemptsA)
        assertEquals(
            listOf(MEET to NativeRelayTokenReason.MISSING, MEET to NativeRelayTokenReason.REJECTED),
            promptsA.asked,
        )
        assertEquals(listOf<Pair<String, String?>>(MEET to "meet-token"), attemptsB)
        assertEquals(listOf(VAULT to NativeRelayTokenReason.OPTIONAL), promptsB.asked)
        val token = b.tokens().single()
        assertEquals(VAULT_NETWORK.relayUrl, token.relayUrl)
        assertEquals(VAULT_NETWORK.iceUrl, token.iceUrl)
        assertEquals("own-token", token.relayAccessToken)
        assertFalse(token.relayStorage)
        // The token for the code's relay is not kept.
        val kept = a.locked { it.accountQueries.getByAccountId(a.accountId).executeAsOne().data_ }
        assertEquals("vault-token", assertIs<NativeAccountToken>(kept).relayAccessToken)
    }

    @Test
    fun `a code at the account's own relay needs no prompt on either side`() = pairingTest { relay, scope ->
        val a = account()
        val b = ReadingVault("B", relay)
        val promptsA = ScriptedToken("unexpected")
        val promptsB = ScriptedToken("unexpected")
        val attemptsB = b.network.attempts { it == "own-token" }
        val run = JoinPairing(
            a,
            b,
            relay,
            scope,
            tokenA = promptsA.prompt,
            tokenB = promptsB.prompt,
            // Another spelling of the account's relay.
            codeNetwork = P2pNetwork(relayUrl = "https://VAULT.example.org:443", accessToken = "own-token"),
        )
        val attemptsA = run.networkA.attempts { it == "vault-token" }
        run.run()
        assertEquals(listOf<Pair<String, String?>>(VAULT to "vault-token"), attemptsA)
        assertEquals(listOf<Pair<String, String?>>(VAULT to "own-token"), attemptsB)
        assertTrue(promptsA.asked.isEmpty() && promptsB.asked.isEmpty())
        val token = b.tokens().single()
        assertEquals(VAULT_URL, token.relayUrl)
        assertEquals("own-token", token.relayAccessToken)
        assertFalse(token.relayStorage)
    }

    @Test
    fun `a token each device saved for the very relay is used without a prompt`() = pairingTest { relay, scope ->
        val a = account()
        val b = ReadingVault("B", relay)
        b.savedNetwork = P2pNetwork(relayUrl = VAULT_URL, accessToken = "saved-on-b")
        val promptsA = ScriptedToken("unexpected")
        val promptsB = ScriptedToken("unexpected")
        val attemptsB = b.network.attempts()
        val run = JoinPairing(
            a,
            b,
            relay,
            scope,
            settingsA = P2pNetwork(relayUrl = MEET_URL, accessToken = "saved-on-a"),
            tokenA = promptsA.prompt,
            tokenB = promptsB.prompt,
            codeNetwork = P2pNetwork(relayUrl = MEET_URL),
        )
        val attemptsA = run.networkA.attempts { it == "saved-on-a" }
        run.run()
        assertEquals(listOf<Pair<String, String?>>(MEET to "saved-on-a"), attemptsA)
        assertEquals(listOf<Pair<String, String?>>(MEET to null), attemptsB)
        assertTrue(promptsA.asked.isEmpty() && promptsB.asked.isEmpty())
        assertEquals("saved-on-b", b.tokens().single().relayAccessToken)
    }

    @Test
    fun `a blank answer, Keyguard's relay, or one without TLS leaves the account without a token`() =
        pairingTest { relay, scope ->
            val cases = listOf(VAULT_URL to 1, null to 0, "ws://vault.example.org" to 0)
            for ((url, asks) in cases) {
                val a = account(P2pNetwork(relayUrl = url))
                val b = ReadingVault("B", relay)
                val prompts = ScriptedToken("")
                val run = JoinPairing(
                    a,
                    b,
                    relay,
                    scope,
                    tokenB = prompts.prompt,
                    codeNetwork = P2pNetwork(relayUrl = MEET_URL, accessToken = "meet-token"),
                )
                run.run()
                assertEquals(asks, prompts.asked.size, "$url")
                val token = b.tokens().single()
                assertEquals(url, token.relayUrl)
                assertNull(token.relayAccessToken, "$url")
                assertTrue(token.relayStorage)
            }
        }

    @Test
    fun `the relay of the new device's own code may reject its token once`() = pairingTest { relay, scope ->
        val a = account(P2pNetwork(relayUrl = MEET_URL, accessToken = "a-token"))
        val b = ReadingVault("B", relay)
        val attempts = b.network.attempts { it == "right-token" }
        val prompts = ScriptedToken("right-token")
        val run = JoinPairing(
            a,
            b,
            relay,
            scope,
            tokenB = prompts.prompt,
            codeNetwork = P2pNetwork(relayUrl = MEET_URL, accessToken = "old-token"),
        )
        run.run()
        assertEquals(listOf<Pair<String, String?>>(MEET to "old-token", MEET to "right-token"), attempts)
        assertEquals(listOf(MEET to NativeRelayTokenReason.REJECTED), prompts.asked)
        assertEquals("right-token", b.tokens().single().relayAccessToken)
    }

    @Test
    fun `a cancelled token prompt ends the pairing with nothing added`() = pairingTest { relay, scope ->
        val a = account()
        val before = a.statementIds()
        val meet = P2pNetwork(relayUrl = MEET_URL, accessToken = "meet-token")
        // On the device that has the account, for the code's relay.
        val b = ReadingVault("B", relay)
        val first = JoinPairing(a, b, relay, scope, tokenA = ScriptedToken(null).prompt, codeNetwork = meet)
        first.networkA.attempts { false }
        first.read()
        assertEnds(KeyguardPairingError.CANCELLED, first.member)
        first.joiner.cancel()
        // On the new device, for the account's relay.
        val second = JoinPairing(a, b, relay, scope, tokenB = ScriptedToken(null).prompt, codeNetwork = meet)
        second.confirmBoth()
        second.read()
        assertEnds(KeyguardPairingError.CANCELLED, second.joiner)
        assertIs<EnrollmentStep.Failed>(second.member.awaitEnd())
        assertEquals(0, second.passwordA.asked.get())
        assertEquals(before, a.statementIds())
        assertNothingOn(b)
    }

    @Test
    fun `the other device leaving, or nobody answering, dismisses the new device's token prompt`() =
        pairingTest { relay, scope ->
            for (leaves in listOf(true, false)) {
                val a = account()
                val before = a.statementIds()
                val timings = TEST_PAIRING_TIMINGS.copy(promptIdleMs = if (leaves) null else 1_000L)
                val b = ReadingVault("B", relay, timings = timings)
                val opened = CompletableDeferred<Unit>()
                val dismissed = CompletableDeferred<Unit>()
                val run = JoinPairing(
                    a,
                    b,
                    relay,
                    scope,
                    tokenB = { _, _ ->
                        opened.complete(Unit)
                        try {
                            awaitCancellation()
                        } finally {
                            dismissed.complete(Unit)
                        }
                    },
                    codeNetwork = P2pNetwork(relayUrl = MEET_URL),
                )
                run.confirmBoth()
                run.read()
                withTimeout(PAIRING_TIMEOUT) { opened.await() }
                if (leaves) run.member.cancel()
                assertEnds(KeyguardPairingError.NETWORK, run.joiner)
                withTimeout(PAIRING_TIMEOUT) { dismissed.await() }
                assertIs<EnrollmentStep.Failed>(run.member.awaitEnd())
                assertEquals(before, a.statementIds())
                assertNothingOn(b)
            }
        }

    @Test
    fun `an account at an unusable relay is refused before the other device adds anything`() =
        pairingTest { relay, scope ->
            val a = showingDevice()
            // The endpoint drops a default port, so this one opens on the device that has it.
            val token = a.token.copy(relayUrl = "wss://vault.example.org:443:443")
            a.locked { it.accountQueries.insert(accountId = a.accountId, data = token) }
            val before = a.statementIds()
            val b = ReadingVault("B", relay)
            val run = JoinPairing(a, b, relay, scope)
            run.confirmBoth()
            run.read()
            assertReason(NativePairingException.Reason.REFUSED, run.joiner)
            assertIs<EnrollmentStep.Failed>(run.member.awaitEnd())
            assertEquals(before, a.statementIds())
            assertNothingOn(b)
        }

    @Test
    fun `the new device shows no code at Keyguard's relay without a purchase`() = pairingTest { relay, scope ->
        val a = showingDevice()
        val b = ReadingVault("B", relay, getPurchased = PairingPurchase(Premium.INCLUDED))
        val run = JoinPairing(a, b, relay, scope)
        run.joiner.showCode()
        assertPremiumRequired(run.joiner)
        assertEquals(0, run.passwordB.asked.get())
        assertEquals(0, b.network.opened.get())
        assertNothingOn(b)
    }

    @Test
    fun `the new device shows no code where it can not add another account`() = pairingTest { relay, scope ->
        val other = DAccount(
            id = AccountId("other"),
            username = null,
            host = "local",
            webVaultUrl = null,
            localVaultUrl = null,
            type = AccountType.KEEPASS,
        )
        val b = ReadingVault(
            "B",
            relay,
            getPurchased = PairingPurchase(Premium.NONE),
            getAccounts = object : GetAccounts {
                override fun invoke() = flowOf(listOf(other, other.copy(id = AccountId("another"))))
            },
        )
        val run = JoinPairing(showingDevice(), b, relay, scope, codeNetwork = P2pNetwork(relayUrl = MEET_URL))
        run.joiner.showCode()
        assertIs<PremiumException>(assertIs<EnrollmentStep.Failed>(run.joiner.awaitEnd()).cause)
        assertEquals(0, run.passwordB.asked.get())
        assertEquals(0, b.network.opened.get())
    }

    @Test
    fun `a self hosted code does not pair an account of Keyguard's relay without a purchase`() =
        pairingTest { relay, scope ->
            val meet = P2pNetwork(relayUrl = MEET_URL)
            val none = PairingPurchase(Premium.NONE)
            // Not on the device that has the account: it does not even connect.
            val a = showingDevice()
            val before = a.statementIds()
            val b = ReadingVault("B", relay)
            val first = JoinPairing(a, b, relay, scope, purchasedA = none, codeNetwork = meet)
            first.read()
            assertPremiumRequired(first.member)
            assertEquals(0, first.networkA.opened.get())
            first.joiner.cancel()
            // Nor on the new device, as soon as it hears of the account's relay.
            val c = ReadingVault("C", relay, getPurchased = none)
            val second = JoinPairing(a, c, relay, scope, codeNetwork = meet)
            second.confirmBoth()
            second.read()
            assertPremiumRequired(second.joiner)
            assertIs<EnrollmentStep.Failed>(second.member.awaitEnd())
            assertEquals(0, second.passwordA.asked.get())
            assertEquals(before, a.statementIds())
            assertNothingOn(b)
            assertNothingOn(c)
        }

    @Test
    fun `a self hosted account does not pair through Keyguard's relay without a purchase`() =
        pairingTest { relay, scope ->
            val a = account()
            val b = ReadingVault("B", relay)
            val run = JoinPairing(a, b, relay, scope, purchasedA = PairingPurchase(Premium.NONE))
            run.read()
            assertPremiumRequired(run.member)
            assertEquals(0, run.networkA.opened.get())
        }

    @Test
    fun `two self hosted relays need no purchase`() = pairingTest { relay, scope ->
        val none = PairingPurchase(Premium.NONE)
        val b = ReadingVault("B", relay, getPurchased = none)
        val meet = P2pNetwork(relayUrl = MEET_URL)
        JoinPairing(account(), b, relay, scope, purchasedA = none, codeNetwork = meet).run()
        assertEquals(VAULT_URL, b.tokens().single().relayUrl)
    }
}

/** One pairing where the vault [b] shows the code and the device [a], which has the account, reads it. */
private class JoinPairing(
    a: SyncDevice,
    b: ReadingVault,
    relay: TestRelay,
    private val scope: CoroutineScope,
    val passwordA: ScriptedPassword = ScriptedPassword(PASSWORD_A),
    val passwordB: ScriptedPassword = ScriptedPassword(PASSWORD_B),
    changed: NativeAccountChanged = a.sessions,
    purchasedA: GetPurchased = pairingPurchase,
    /** What A saved for linked devices. */
    settingsA: P2pNetwork = P2pNetwork(),
    tokenA: NativeRelayTokenPrompt? = null,
    tokenB: NativeRelayTokenPrompt? = null,
    codeNetwork: P2pNetwork = P2pNetwork(),
) {
    val retries = mutableListOf<Boolean>()

    val networkA = PairingNetwork(relay)

    val joiner: KeyguardPairing =
        b.pairings.read(PairingPurpose.AddDevice, "A", passwordB.prompt, scope, tokenB, codeNetwork)

    val member: KeyguardPairing = testPairings(
        db = a.manager,
        clock = a.clock,
        changed = changed,
        relay = relay,
        sessions = a.sessions,
        getPurchased = purchasedA,
        network = networkA,
        settings = object : GetAppLinkThisDevice {
            override fun invoke() = flowOf(DAppLinkThisDevice("", settingsA))
        },
    ).signingPairing(
        accountId = a.accountId,
        invitee = null,
        peerLabel = "B",
        scope = scope,
        approval = { _, retry ->
            retries += retry
            passwordA.prompt()?.let(NativeApproval::Password)
        },
        relayToken = tokenA,
    )

    /** B shows its code. */
    suspend fun code(): String {
        joiner.showCode()
        return joiner.awaitCode()
    }

    /** A waits for a code. */
    suspend fun scan() {
        member.scanCode()
        withTimeout(PAIRING_TIMEOUT) { member.step.first { it == EnrollmentStep.Scanning } }
    }

    /** A reads [code], by default the one B shows. */
    suspend fun read(code: String? = null) {
        val text = code ?: code()
        scan()
        member.submitCode(text)
    }

    /** Both persons confirm the digits once they show. */
    fun confirmBoth() {
        scope.person(joiner)
        scope.person(member)
    }

    suspend fun assertDone() {
        assertIs<EnrollmentStep.Done>(joiner.awaitEnd())
        assertIs<EnrollmentStep.Done>(member.awaitEnd())
    }

    /** The whole pairing, which both sides end as done. */
    suspend fun run() {
        confirmBoth()
        read()
        assertDone()
    }
}

/** A relay token prompt that answers [answers] in turn, the last again and again, and keeps what it was asked. */
private class ScriptedToken(private vararg val answers: String?) {
    val asked: MutableList<Pair<String, NativeRelayTokenReason>> = Collections.synchronizedList(mutableListOf())

    val prompt: NativeRelayTokenPrompt = { url, reason ->
        asked += url to reason
        answers[minOf(asked.size, answers.size) - 1]
    }
}

/** The text of a code of [purpose] that lasts [expiresIn] seconds from this device's time. */
private fun SyncDevice.codeOf(
    purpose: PairingPurpose,
    expiresIn: Long = 1.minutes.inWholeSeconds,
    relay: String? = null,
): String = NativePairingCode(
    secret = ByteArray(32) { 1 },
    showerKey = PublicBytes(ByteArray(32) { 2 }),
    expiresAt = clock.now().epochSeconds + expiresIn,
    relay = relay,
    ice = null,
    purpose = purpose,
).toText()

private suspend fun assertEnds(
    error: KeyguardPairingError,
    pairing: KeyguardPairing,
) = assertEquals(error, assertIs<EnrollmentStep.Failed>(pairing.awaitEnd()).reason)

private suspend fun assertReason(
    reason: NativePairingException.Reason,
    pairing: KeyguardPairing,
) {
    val failed = assertIs<EnrollmentStep.Failed>(pairing.awaitEnd())
    assertEquals(reason, assertIs<NativePairingException>(failed.cause, "${failed.reason}").reason)
}

/** The secrets a new device draws for one code: its two keys', the code's, and the nonce of the digits. */
private const val SECRET_DRAWS = 4

/** Long enough for what should not happen to show. */
private const val SETTLE_MS = 200L
