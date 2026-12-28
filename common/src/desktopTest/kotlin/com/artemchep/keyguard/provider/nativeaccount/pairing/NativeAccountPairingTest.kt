package com.artemchep.keyguard.provider.nativeaccount.pairing

import com.artemchep.keyguard.common.exception.PasswordMismatchException
import com.artemchep.keyguard.common.exception.PremiumException
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.model.Premium
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetPurchased
import com.artemchep.keyguard.core.store.bitwarden.P2pNetwork
import com.artemchep.keyguard.feature.auth.keyguard.pairing.KeyguardPairing
import com.artemchep.keyguard.feature.auth.keyguard.testPairingCode
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.account.IMPLEMENTED_VERSION
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeyPair
import com.artemchep.keyguard.feature.nativeaccount.pair.CodeRead
import com.artemchep.keyguard.feature.nativeaccount.pair.NativePairingCode
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingPurpose
import com.artemchep.keyguard.provider.keyguard.enroll.EnrollmentStep
import com.artemchep.keyguard.provider.keyguard.enroll.KeyguardPairingError
import com.artemchep.keyguard.provider.keyguard.session.eventually
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.keyguard.transport.TransportException
import com.artemchep.keyguard.provider.nativeaccount.NativeAccountFactory
import com.artemchep.keyguard.provider.nativeaccount.history.CountingDriver
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeApproval
import com.artemchep.keyguard.provider.nativeaccount.link.LinkedVault
import com.artemchep.keyguard.provider.nativeaccount.link.NativeRelayStorage
import com.artemchep.keyguard.provider.nativeaccount.link.awaitSynced
import com.artemchep.keyguard.provider.nativeaccount.link.nameOf
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.share.hostCreate
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeAccountChanged
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeDeviceEnrolment
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.laterBuildSettings
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import com.artemchep.keyguard.provider.nativeaccount.transport.NativePeerException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType as NativeAccountType

/**
 * Adding a native account to a second device, the two sides as the app runs them: each device on
 * a real database of its own, the code's room on the relay of the linked-devices tests through
 * its real socket path, and the persons scripted. Then each way it breaks, and what each side
 * keeps of it.
 */
// One function per scenario.
@Suppress("TooManyFunctions")
class NativeAccountPairingTest {
    /** Keep references to the actual buffers so the test sees the caller's cleanup. */
    private class InterruptedSetup(private val failAt: Int) : NativeAccountCrypto by testNativeCrypto {
        val draws = mutableListOf<ByteArray>()
        val derived = mutableListOf<ByteArray>()

        override fun randomBytes(size: Int): ByteArray {
            check(draws.size < failAt)
            return ByteArray(size) { 1 }.also { draws += it }
        }

        override fun sealingKeyPair(
            x25519Secret: ByteArray,
            mlKemSeed: ByteArray,
        ): SealingKeyPair = testNativeCrypto.sealingKeyPair(x25519Secret, mlKemSeed).also {
            derived += x25519Secret
            derived += it.mlKemDecapsulationKey
        }

        override fun ed25519PublicKey(seed: ByteArray): ByteArray = error("Interrupted device setup")

        fun assertWiped() {
            assertEquals(failAt, draws.size)
            (draws + derived).forEach { bytes -> assertTrue(bytes.all { it == 0.toByte() }) }
        }
    }

    @Test
    fun `interrupted code setup wipes the first draw`() = pairingTest { relay, scope ->
        val a = showingDevice()
        val crypto = InterruptedSetup(1)
        val shower = testPairings(a.manager, a.clock, a.sessions, relay, crypto = crypto)
            .show(a.accountId, "B", ScriptedPassword(PASSWORD_A).prompt, scope)
        shower.showCode()
        assertEquals(KeyguardPairingError.FAILED, assertIs<EnrollmentStep.Failed>(shower.awaitEnd()).reason)
        crypto.assertWiped()
    }

    @Test
    fun `interrupted device setup wipes both draws and derived keys`() {
        val crypto = InterruptedSetup(2)
        assertFailsWith<IllegalStateException> { NativeDeviceEnrolment(crypto, testWrapping).newDeviceKeys() }
        assertEquals(2, crypto.derived.size)
        crypto.assertWiped()
    }

    @Test
    fun `interrupted guest setup wipes draws before the kit`() {
        val crypto = InterruptedSetup(2)
        assertFailsWith<IllegalStateException> { NativeDeviceEnrolment(crypto, testWrapping).newJoiningPerson() }
        crypto.assertWiped()
    }

    @Test
    fun `interrupted draft setup wipes draws before the session secret`() {
        val crypto = InterruptedSetup(4)
        assertFailsWith<IllegalStateException> { NativeAccountFactory(crypto, testWrapping).draft("A") }
        crypto.assertWiped()
    }

    @Test
    fun `the reading device ends with the account and its deviceAdd, and both sync`() = pairingTest { relay, scope ->
        val a = showingDevice()
        val checks = PairingChecksCrypto()
        val locks = AtomicInteger()
        val purchase = PairingPurchase(Premium.PURCHASED)
        val b = ReadingVault("B", relay, getPurchased = purchase, crypto = checks, afterMutate = { tag ->
            if (tag == NativePairingParts.TAG) locks.incrementAndGet()
        })
        val before = a.statementIds()
        val run = Pairing(a, b, relay, scope)
        scope.person(run.shower)
        scope.person(run.reader)
        run.read()
        assertIs<EnrollmentStep.Done>(run.reader.awaitEnd())
        assertIs<EnrollmentStep.Done>(run.shower.awaitEnd())

        // The pre-handshake device lookup and the install transaction.
        assertEquals(2, locks.get())
        assertEquals(listOf(1, 1), checks.checksOf(a, a.device))

        // B holds the account: the person, its own device, the relay of the code, the same statements.
        val token = b.tokens().single()
        assertEquals(a.token.account, token.account)
        assertEquals(a.token.person, token.person)
        assertEquals(IMPLEMENTED_VERSION, token.format)
        assertEquals(a.token.relayUrl, token.relayUrl)
        val bDevice = b.device()
        val added = bDevice.device
        assertFalse(added in before)
        assertEquals(before + added, a.statementIds())
        assertEquals(a.statementIds(), bDevice.statementIds())
        assertEquals(setOf(a.device, added), a.deviceAdds())
        a.checkAgainstRebuild()
        bDevice.checkAgainstRebuild()

        // Expiry prevents new pairings but does not stop the established link.
        purchase.status.value = Premium.NONE
        val vaults = listOf(LinkedVault(a, relay), LinkedVault(bDevice, relay))
        try {
            vaults.forEach { it.hold() }
            val one = noteRow("Made on A")
            a.saved(NativeChange.NewItem(one))
            eventually { bDevice.nameOf(one.cipherId) == "Made on A" }
            val two = noteRow("Made on B")
            bDevice.saved(NativeChange.NewItem(two))
            eventually { a.nameOf(two.cipherId) == "Made on B" }
            awaitSynced(a, bDevice)
        } finally {
            vaults.forEach { it.close() }
        }
    }

    /**
     * The showing device's statements are loaded at most twice in a pairing: once where it
     * reads what it shows, then once after it took the new device's `deviceAdd`, by the store
     * that tells the sessions. Every other read takes the snapshot.
     */
    @Test
    fun `the showing device of a pairing takes its statement snapshot`() = pairingTest { relay, scope ->
        val counting = CountingDriver(openDriver())
        val a = showingDevice(driver = counting)
        val b = ReadingVault("B", relay)
        val before = counting.statementLoads.get()
        val run = Pairing(a, b, relay, scope)
        scope.person(run.shower)
        scope.person(run.reader)
        run.read()
        assertIs<EnrollmentStep.Done>(run.reader.awaitEnd())
        assertIs<EnrollmentStep.Done>(run.shower.awaitEnd())
        val used = counting.statementLoads.get() - before
        println("Shower pairing: $used loads, ${a.snapshots.counts()}")
        assertTrue(a.snapshots.counts().hits > 0, "${a.snapshots.counts()}")
        if (!a.snapshots.verify) assertTrue(used <= SHOWER_LOADS, "Loads of the pairing: $used")
        a.checkAgainstRebuild()
    }

    @Test
    fun `in a shareable account the deviceAdd the showing device stores closes a session that has frames waiting`() =
        pairingTest { relay, scope ->
            val a = showingDevice(type = NativeAccountType.Shareable)
            val family = a.hostCreate("Family")
            val other = pairDevice(a, "H2")
            val counter = java.util.concurrent.atomic.AtomicLong()
            val link = com.artemchep.keyguard.provider.nativeaccount.sync.MemoryLink(counter = counter)
            val held = com.artemchep.keyguard.provider.nativeaccount.sync.HeldWriteStream(link.a)
            val running = com.artemchep.keyguard.provider.nativeaccount.sync.RunningLink(a, other, link)
            running.jobs += scope.launch { running.ends[a.name] = a.sessions.run(a.accountId, other.device, held) }
            running.jobs += scope.launch {
                running.ends[other.name] = other.sessions.run(other.accountId, a.device, link.b)
            }
            try {
                com.artemchep.keyguard.provider.nativeaccount.sync.awaitQuiet(counter, running)
                held.hold()
                a.saved(NativeChange.NewItem(noteRow("Held in the write"), family.toString()))
                withTimeout(PAIRING_TIMEOUT) { held.held.first { it > 0 } }
                val before = link.a.written.get()
                val b = ReadingVault("B", relay)
                val run = Pairing(a, b, relay, scope)
                scope.person(run.shower)
                scope.person(run.reader)
                run.read()
                assertIs<EnrollmentStep.Done>(run.shower.awaitEnd())
                assertIs<EnrollmentStep.Done>(run.reader.awaitEnd())
                // The store of B's deviceAdd closed the session, and nothing of it went after.
                withTimeout(PAIRING_TIMEOUT) { running.jobs.first().join() }
                assertEquals(
                    com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessionEnd.Restated,
                    running.ends[a.name],
                )
                assertEquals(before, link.a.written.get())
                held.release()
                com.artemchep.keyguard.provider.nativeaccount.sync.awaitQuiet(counter)
                assertEquals(before, link.a.written.get(), "A wrote to the stream after the deviceAdd was stored.")
            } finally {
                held.release()
                running.jobs.forEach { it.cancel() }
            }
        }

    @Test
    fun `the reading device takes the relay storage of the showing one`() = pairingTest { relay, scope ->
        val a = showingDevice()
        assertTrue(NativeRelayStorage(a.manager).set(a.accountId, false))
        val b = ReadingVault("B", relay)
        val run = Pairing(a, b, relay, scope)
        scope.person(run.shower)
        scope.person(run.reader)
        run.read()
        assertIs<EnrollmentStep.Done>(run.reader.awaitEnd())
        assertIs<EnrollmentStep.Done>(run.shower.awaitEnd())
        assertFalse(b.tokens().single().relayStorage)
    }

    @Test
    fun `digits rejected on the showing device leave nothing on either`() = pairingTest { relay, scope ->
        val a = showingDevice()
        val b = ReadingVault("B", relay)
        val before = a.statementIds()
        val run = Pairing(a, b, relay, scope)
        scope.person(run.shower, confirm = false)
        scope.person(run.reader)
        run.read()
        assertEquals(KeyguardPairingError.CANCELLED, assertIs<EnrollmentStep.Failed>(run.shower.awaitEnd()).reason)
        assertIs<EnrollmentStep.Failed>(run.reader.awaitEnd())
        assertEquals(before, a.statementIds())
        assertNothingOn(b)
    }

    @Test
    fun `digits rejected on the reading device leave nothing on either`() = pairingTest { relay, scope ->
        val a = showingDevice()
        val b = ReadingVault("B", relay)
        val before = a.statementIds()
        val run = Pairing(a, b, relay, scope)
        scope.person(run.shower)
        scope.person(run.reader, confirm = false)
        run.read()
        assertEquals(KeyguardPairingError.CANCELLED, assertIs<EnrollmentStep.Failed>(run.reader.awaitEnd()).reason)
        assertEquals(KeyguardPairingError.REJECTED, assertIs<EnrollmentStep.Failed>(run.shower.awaitEnd()).reason)
        assertEquals(before, a.statementIds())
        assertNothingOn(b)
    }

    @Test
    fun `a wrong app password on the showing device is asked again`() = pairingTest { relay, scope ->
        val a = showingDevice()
        val b = ReadingVault("B", relay)
        val password = ScriptedPassword("wrong", PASSWORD_A)
        val run = Pairing(a, b, relay, scope, passwordA = password)
        scope.person(run.shower)
        scope.person(run.reader)
        run.read()
        assertIs<EnrollmentStep.Done>(run.reader.awaitEnd())
        assertIs<EnrollmentStep.Done>(run.shower.awaitEnd())
        assertEquals(2, password.asked.get())
        assertEquals(listOf(false, true), run.retries)
        assertEquals(1, b.tokens().size)
    }

    @Test
    fun `three wrong app passwords end the pairing with nothing stored`() = pairingTest { relay, scope ->
        val a = showingDevice()
        val b = ReadingVault("B", relay)
        val before = a.statementIds()
        val password = ScriptedPassword("wrong")
        val run = Pairing(a, b, relay, scope, passwordA = password)
        scope.person(run.shower)
        scope.person(run.reader)
        run.read()
        val failed = assertIs<EnrollmentStep.Failed>(run.shower.awaitEnd())
        assertIs<PasswordMismatchException>(failed.cause)
        assertEquals(3, password.asked.get())
        assertIs<EnrollmentStep.Failed>(run.reader.awaitEnd())
        assertEquals(before, a.statementIds())
        assertNothingOn(b)
    }

    @Test
    fun `a code of another scope, of another purpose, or expired is refused before anything is stored`() =
        pairingTest { relay, scope ->
            val a = showingDevice()
            val before = a.statementIds()
            val key = run {
                val text = Pairing(a, ReadingVault("X", relay), relay, scope).code()
                (NativePairingCode.readText(text) as CodeRead.Ok).code.showerKey
            }
            val now = a.now.epochSeconds
            val cases = listOf(
                // A code of linked devices.
                testPairingCode(member = false) to KeyguardPairingError.WRONG_KIND,
                // A code that recovers with a kit: not built. (One that invites a person is read: the
                // reader learns from the code whether it is added or joins as a new person.)
                NativePairingCode(ByteArray(32) { 1 }, key, now + 60, null, null, PairingPurpose.Recover).toText() to
                    KeyguardPairingError.WRONG_KIND,
                // A code that expired a minute ago.
                NativePairingCode(ByteArray(32) { 1 }, key, now - 60, null, null, PairingPurpose.AddDevice).toText() to
                    KeyguardPairingError.EXPIRED,
            )
            cases.forEach { (code, error) ->
                val b = ReadingVault("B", relay)
                val reader = b.pairings.read(PairingPurpose.AddDevice, "A", ScriptedPassword(PASSWORD_B).prompt, scope)
                reader.scanCode()
                reader.submitCode(code)
                assertEquals(error, assertIs<EnrollmentStep.Failed>(reader.awaitEnd()).reason, code)
                assertNothingOn(b)
            }
            assertEquals(before, a.statementIds())
        }

    @Test
    fun `a code changed by one character fails, and the code still works`() = pairingTest { relay, scope ->
        val a = showingDevice()
        val b = ReadingVault("B", relay)
        val before = a.statementIds()
        val run = Pairing(a, b, relay, scope)
        val code = run.code()
        // A character of the showing device's key.
        val at = NativePairingCode.PREFIX.length + 70
        val changed = code.substring(0, at) + (if (code[at] == 'A') 'B' else 'A') + code.substring(at + 1)
        run.read(changed)
        assertEquals(KeyguardPairingError.MISMATCH, assertIs<EnrollmentStep.Failed>(run.reader.awaitEnd()).reason)
        assertNothingOn(b)
        assertEquals(before, a.statementIds())
        assertTrue(run.shower.step.value is EnrollmentStep.ShowCode)

        // The code still works.
        val again = b.pairings.read(PairingPurpose.AddDevice, "A", ScriptedPassword(PASSWORD_B).prompt, scope)
        scope.person(run.shower)
        scope.person(again)
        again.scanCode()
        again.submitCode(code)
        assertIs<EnrollmentStep.Done>(again.awaitEnd())
        assertIs<EnrollmentStep.Done>(run.shower.awaitEnd())
    }

    @Test
    fun `a code used a second time is not answered until it expires`() = pairingTest { relay, scope ->
        val a = showingDevice()
        val b = ReadingVault("B", relay)
        val run = Pairing(a, b, relay, scope)
        scope.person(run.shower)
        scope.person(run.reader)
        val code = run.code()
        run.read(code)
        assertIs<EnrollmentStep.Done>(run.reader.awaitEnd())
        assertIs<EnrollmentStep.Done>(run.shower.awaitEnd())
        val after = a.statementIds()

        // C's clock is a second short of the code's expiry: it tries in the room until then.
        val c = ReadingVault("C", relay)
        val expiresAt = (NativePairingCode.readText(code) as CodeRead.Ok).code.expiresAt
        c.now = Instant.fromEpochSeconds(expiresAt) - 1.seconds
        val second = c.pairings.read(PairingPurpose.AddDevice, "A", ScriptedPassword(PASSWORD_B).prompt, scope)
        second.scanCode()
        second.submitCode(code)
        assertEquals(KeyguardPairingError.EXPIRED, assertIs<EnrollmentStep.Failed>(second.awaitEnd()).reason)
        assertNothingOn(c)
        assertEquals(after, a.statementIds())
    }

    @Test
    fun `a statement taken between the first message and the signing ends the pairing, and a new code works`() =
        pairingTest { relay, scope ->
            val a = showingDevice()
            val b = ReadingVault("B", relay)
            // While the person types the password, a device is added to the account elsewhere.
            var other: SyncDevice? = null
            val password = ScriptedPassword(PASSWORD_A, before = { other = pairDevice(a, "X") })
            val run = Pairing(a, b, relay, scope, passwordA = password)
            scope.person(run.shower)
            scope.person(run.reader)
            run.read()
            val failed = assertIs<EnrollmentStep.Failed>(run.shower.awaitEnd())
            assertEquals(NativePairingException.Reason.CHANGED, assertIs<NativePairingException>(failed.cause).reason)
            assertIs<EnrollmentStep.Failed>(run.reader.awaitEnd())
            assertNothingOn(b)
            val x = checkNotNull(other).device
            assertEquals(setOf(a.device, x), a.deviceAdds())

            // A new code.
            val again = Pairing(a, b, relay, scope)
            scope.person(again.shower)
            scope.person(again.reader)
            again.read()
            assertIs<EnrollmentStep.Done>(again.reader.awaitEnd())
            assertIs<EnrollmentStep.Done>(again.shower.awaitEnd())
            val added = b.device().device
            assertEquals(setOf(a.device, x, added), a.deviceAdds())
            assertEquals(a.statementIds(), b.device().statementIds())
        }

    @Test
    fun `the minimum rising while the person types the password ends the pairing as too old, not as changed`() =
        pairingTest { relay, scope ->
            val a = showingDevice()
            val b = ReadingVault("B", relay)
            // A later build of the host raises the minimum: the basis changes, and this build is too old.
            val raise = Bundle(statements = listOf(a.laterBuildSettings(2uL)))
            val password = ScriptedPassword(PASSWORD_A, before = { takeByHand(a, a, raise) })
            val before = a.deviceAdds()
            val run = Pairing(a, b, relay, scope, passwordA = password)
            scope.person(run.shower)
            scope.person(run.reader)
            run.read()
            val failed = assertIs<EnrollmentStep.Failed>(run.shower.awaitEnd())
            assertEquals(KeyguardPairingError.UPDATE_REQUIRED, failed.reason)
            assertIs<EnrollmentStep.Failed>(run.reader.awaitEnd())
            assertNothingOn(b)
            assertEquals(before, a.deviceAdds())
        }

    @Test
    fun `the minimum rising after the code was shown, before the statements go, ends the pairing as too old`() =
        pairingTest { relay, scope ->
            val a = showingDevice()
            val b = ReadingVault("B", relay)
            val raise = Bundle(statements = listOf(a.laterBuildSettings(2uL)))
            val password = ScriptedPassword(PASSWORD_A)
            val run = Pairing(a, b, relay, scope, passwordA = password)
            // The digits show on both; a later build of the host raises the minimum; then A confirms.
            scope.personAfter(run.shower) { takeByHand(a, a, raise) }
            scope.person(run.reader)
            run.read()
            val failed = assertIs<EnrollmentStep.Failed>(run.shower.awaitEnd())
            assertEquals(KeyguardPairingError.UPDATE_REQUIRED, failed.reason)
            // Nothing of the account went: B, which would find itself too old by the statements,
            // ends as the stream ends; and A was asked for no password.
            val readerEnd = assertIs<EnrollmentStep.Failed>(run.reader.awaitEnd())
            assertNotEquals(KeyguardPairingError.UPDATE_REQUIRED, readerEnd.reason, "B was sent the statements.")
            assertEquals(0, password.asked.get())
            assertNothingOn(b)
        }

    @Test
    fun `the second device dies after the first stored its deviceAdd, and pairing again with new keys works`() =
        pairingTest { relay, scope ->
            val a = showingDevice()
            val b = ReadingVault("B", relay)
            val run = Pairing(a, b, relay, scope)
            scope.person(run.shower)
            scope.person(run.reader)
            run.read()
            // B goes as it takes the account, after A stored and sent the deviceAdd.
            withTimeout(PAIRING_TIMEOUT) { run.reader.step.first { it == EnrollmentStep.Transferring } }
            run.reader.cancel()
            assertIs<EnrollmentStep.Done>(run.shower.awaitEnd())
            assertNothingOn(b)
            val never = (a.deviceAdds() - a.device).single()

            val again = Pairing(a, b, relay, scope)
            scope.person(again.shower)
            scope.person(again.reader)
            again.read()
            assertIs<EnrollmentStep.Done>(again.reader.awaitEnd())
            assertIs<EnrollmentStep.Done>(again.shower.awaitEnd())
            val added = b.device().device
            assertNotEquals(never, added)
            // A holds two deviceAdds of B, of which one never comes.
            assertEquals(setOf(a.device, never, added), a.deviceAdds())
            assertEquals(a.statementIds(), b.device().statementIds())
        }

    @Test
    fun `pending cleanup of the same account is distinct from a duplicate account`() = pairingTest { relay, scope ->
        val a = showingDevice()
        val b = ReadingVault("B", relay)
        // A deletion recorded by a newer build stays pending on this one.
        b.database.nativeCleanupQueries.insert("old", a.token.account, "laterKind", "target")
        val run = Pairing(a, b, relay, scope)
        scope.person(run.shower)
        scope.person(run.reader)
        run.read()
        val failure = assertIs<EnrollmentStep.Failed>(run.reader.awaitEnd())
        val cause = assertIs<NativePairingException>(failure.cause)
        assertEquals(NativePairingException.Reason.CLEANUP_PENDING, cause.reason)
        assertNothingOn(b)
    }

    @Test
    fun `failure to open the reader connection reports a network error`() = pairingTest { relay, scope ->
        val a = showingDevice()
        val b = ReadingVault("B", relay, onOpen = { throw TransportException("Unavailable") })
        val run = Pairing(a, b, relay, scope)
        run.read()
        val failure = assertIs<EnrollmentStep.Failed>(run.reader.awaitEnd())
        assertEquals(KeyguardPairingError.NETWORK, failure.reason)
        assertNull(failure.cause)
        assertNothingOn(b)
    }

    @Test
    fun `an account added while comparing digits is refused at install`() = pairingTest { relay, scope ->
        val a = showingDevice()
        val b = ReadingVault("B", relay)
        val run = Pairing(a, b, relay, scope)
        scope.person(run.shower)
        scope.personAfter(run.reader) {
            b.database.accountQueries.insert(accountId = a.accountId, data = a.token)
        }
        run.read()
        val failed = assertIs<EnrollmentStep.Failed>(run.reader.awaitEnd())
        assertEquals(NativePairingException.Reason.HELD, assertIs<NativePairingException>(failed.cause).reason)
        assertEquals(a.accountId, b.tokens().single().id)
        assertEquals(0L, b.driver.count("nativeStatement"))
    }

    @Test
    fun `a device that has the account is refused`() = pairingTest { relay, scope ->
        val a = showingDevice()
        val b = ReadingVault("B", relay)
        val first = Pairing(a, b, relay, scope)
        scope.person(first.shower)
        scope.person(first.reader)
        first.read()
        assertIs<EnrollmentStep.Done>(first.reader.awaitEnd())
        assertIs<EnrollmentStep.Done>(first.shower.awaitEnd())
        val after = a.statementIds()
        val password = ScriptedPassword(PASSWORD_B)

        val second = Pairing(a, b, relay, scope, passwordB = password)
        second.read()
        val failed = assertIs<EnrollmentStep.Failed>(second.reader.awaitEnd())
        assertEquals(NativePairingException.Reason.HELD, assertIs<NativePairingException>(failed.cause).reason)
        // Refused before the password is asked for, and before the handshake.
        assertEquals(0, password.asked.get())
        assertEquals(1, b.tokens().size)
        assertEquals(after, a.statementIds())
    }

    @Test
    fun `a cancelled pairing leaves no secret in the rows, the steps or the failures`() = pairingTest { relay, scope ->
        val a = showingDevice()
        val b = ReadingVault("B", relay)
        val before = a.statementIds()
        val run = Pairing(a, b, relay, scope)
        val code = run.code()
        val secret = (NativePairingCode.readText(code) as CodeRead.Ok).code.secret
        // B cancels once it shows the digits.
        run.read(code)
        withTimeout(PAIRING_TIMEOUT) { run.reader.step.first { it is EnrollmentStep.Verify } }
        run.reader.cancel()
        val failedA = assertIs<EnrollmentStep.Failed>(run.shower.awaitEnd())
        val failedB = assertIs<EnrollmentStep.Failed>(run.reader.step.value)
        assertEquals(KeyguardPairingError.CANCELLED, failedB.reason)
        assertNothingOn(b)
        assertEquals(before, a.statementIds())
        // The code's secret, and the person's seed, are in no row of A, nor in a failure.
        val seed = checkNotNull(testWrapping.openSigningSeed(a.token, PASSWORD_A)).use { it.secret.copyOf() }
        listOf(secret, seed).forEach { bytes ->
            assertFalse(a.driver.holds(bytes))
            assertFalse(b.driver.holds(bytes))
            listOf(failedA, failedB).forEach { failed ->
                val text = "$failed ${failed.cause?.message}"
                assertFalse(bytes.toHexString() in text.lowercase())
            }
        }
        assertNull(failedB.cause)
    }

    @Test
    fun `a removal of the new device between the store and the send keeps message 3 from it`() =
        pairingTest { relay, scope ->
            val a = showingDevice()
            val b = ReadingVault("B", relay)
            val before = a.deviceAdds()
            var removed = false
            // Told between the store of the deviceAdd and message 3: the new device is removed
            // on A, as a command on A, or another device of the person, would.
            val changed = NativeAccountChanged { accountId ->
                if (!removed) {
                    removed = true
                    val added = (a.deviceAdds() - before).single()
                    assertIs<NativeHostAnswer.Signed>(runBlocking { a.removeDevice(added) })
                }
                a.sessions.changed(accountId)
            }
            val run = Pairing(a, b, relay, scope, changed = changed)
            val code = run.code()
            val secret = (NativePairingCode.readText(code) as CodeRead.Ok).code.secret
            scope.person(run.shower)
            scope.person(run.reader)
            run.read(code)
            val failedA = assertIs<EnrollmentStep.Failed>(run.shower.awaitEnd())
            assertEquals(NativePairingException.Reason.REMOVED, assertIs<NativePairingException>(failedA.cause).reason)
            val failedB = assertIs<EnrollmentStep.Failed>(run.reader.awaitEnd())
            assertTrue(removed)
            // No frame of message 3 reached B: it holds nothing of the account, nor its keys.
            assertNothingOn(b)
            val seed = checkNotNull(testWrapping.openSigningSeed(a.token, PASSWORD_A)).use { it.secret.copyOf() }
            listOf(secret, seed).forEach { bytes ->
                assertFalse(b.driver.holds(bytes))
                listOf(failedA, failedB).forEach { failed ->
                    assertFalse(bytes.toHexString() in "$failed ${failed.cause?.message}".lowercase())
                }
            }
        }

    // ---------------------------------------------------------------------------- after the install

    /** What ends B's pairing right after its install committed. */
    private enum class AfterInstall { Cancel, ScopeCancelled, TransportFails }

    /**
     * A pairing where [end] comes on B right after the install's transaction committed, before
     * its reader returns and lets go of the stream: B ends with the account, as an ordinary
     * Done (flow 1 owes the showing device no message after the install), and keeps it.
     */
    private suspend fun endedAfterInstall(
        relay: TestRelay,
        scope: CoroutineScope,
        end: AfterInstall,
    ) {
        val a = showingDevice()
        val readerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val committed = CompletableDeferred<Unit>()
        lateinit var run: Pairing
        lateinit var b: ReadingVault
        b = ReadingVault(
            "B",
            relay,
            afterMutate = {
                if (!committed.isCompleted && b.tokens().isNotEmpty()) {
                    when (end) {
                        AfterInstall.Cancel -> run.reader.cancel()
                        AfterInstall.ScopeCancelled -> readerScope.cancel()
                        AfterInstall.TransportFails -> b.network.closeAll()
                    }
                    committed.complete(Unit)
                }
            },
            // The connection gone, its close fails too: the room's failure reaches the reader.
            onClose = {
                if (end == AfterInstall.TransportFails && committed.isCompleted) {
                    throw NativePeerException(NativePeerException.Reason.CLOSED)
                }
            },
        )
        run = Pairing(a, b, relay, scope, readerScope = readerScope)
        try {
            scope.person(run.shower)
            scope.person(run.reader)
            run.read()
            withTimeout(PAIRING_TIMEOUT) { committed.await() }
            // Whatever the reader did after: its job is over, and its last step is the install's.
            withTimeout(PAIRING_TIMEOUT) { readerScope.coroutineContext.job.children.toList().joinAll() }
            val done = assertIs<EnrollmentStep.Done>(run.reader.step.value)
            assertNull(done.notice)
            assertEquals(b.tokens().single().id, done.groupId.id)
            assertIs<EnrollmentStep.Done>(run.shower.awaitEnd())
            val device = b.device()
            assertTrue(device.device in device.statementIds())
            assertEquals(a.statementIds(), device.statementIds())
            device.checkAgainstRebuild()
        } finally {
            run.shower.cancel()
            readerScope.cancel()
        }
    }

    @Test
    fun `a cancel after the install ends the pairing as added, and the account stays`() = pairingTest { relay, scope ->
        endedAfterInstall(relay, scope, AfterInstall.Cancel)
    }

    @Test
    fun `a scope cancelled after the install ends the pairing as added, and the account stays`() =
        pairingTest { relay, scope ->
            endedAfterInstall(relay, scope, AfterInstall.ScopeCancelled)
        }

    @Test
    fun `a transport that fails after the install ends the pairing as added, and the account stays`() =
        pairingTest { relay, scope ->
            endedAfterInstall(relay, scope, AfterInstall.TransportFails)
        }

    @Test
    fun `a pairing where nothing arrives and nobody acts after the handshake ends on both sides`() =
        pairingTest { relay, scope ->
            val idle = TEST_PAIRING_TIMINGS.copy(idleMs = 500L)
            val a = showingDevice()
            val b = ReadingVault("B", relay, timings = idle)
            val before = a.statementIds()
            val run = Pairing(a, b, relay, scope, timings = idle)
            // Nobody confirms the digits.
            run.read()
            assertEquals(KeyguardPairingError.NETWORK, assertIs<EnrollmentStep.Failed>(run.reader.awaitEnd()).reason)
            assertEquals(KeyguardPairingError.NETWORK, assertIs<EnrollmentStep.Failed>(run.shower.awaitEnd()).reason)
            assertNothingOn(b)
            assertEquals(before, a.statementIds())
        }

    @Test
    fun `a device that would join a second account without premium is refused before the password`() =
        pairingTest { relay, scope ->
            val a = showingDevice()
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
                getPurchased = object : GetPurchased {
                    override fun invoke() = flowOf(Premium.NONE)
                },
                getAccounts = object : GetAccounts {
                    override fun invoke() = flowOf(listOf(other, other.copy(id = AccountId("another"))))
                },
            )
            val before = a.statementIds()
            val password = ScriptedPassword(PASSWORD_B)
            val run = Pairing(a, b, relay, scope, passwordB = password)
            run.read()
            val failed = assertIs<EnrollmentStep.Failed>(run.reader.awaitEnd())
            assertIs<PremiumException>(failed.cause)
            assertEquals(0, password.asked.get())
            assertNothingOn(b)
            assertEquals(before, a.statementIds())
        }
}

class NativeRelayEligibilityTest {
    @Test
    fun `a different relay sees no saved token and only the accepted token is installed`() =
        pairingTest { relay, scope ->
            val a = showingDevice()
            val host = a.token.copy(relayUrl = "wss://custom.example.org", relayAccessToken = "host-secret")
            a.locked { it.accountQueries.insert(accountId = a.accountId, data = host) }
            val b = ReadingVault("B", relay)
            b.savedNetwork = P2pNetwork(relayUrl = "wss://custom.example.org/other", accessToken = "unrelated-secret")
            val attempts = mutableListOf<String?>()
            b.network.accepts = {
                attempts += it.token
                it.token == "accepted-token"
            }
            val prompts = mutableListOf<Pair<String, Boolean>>()
            val run = Pairing(a, b, relay, scope, relayToken = { url, retry ->
                prompts += url to retry
                if (retry) "accepted-token" else "wrong-token"
            })
            scope.person(run.shower)
            scope.person(run.reader)
            run.read()
            assertIs<EnrollmentStep.Done>(run.reader.awaitEnd())
            assertIs<EnrollmentStep.Done>(run.shower.awaitEnd())
            assertEquals(listOf(null, "wrong-token", "accepted-token"), attempts)
            val url = "wss://custom.example.org/v1/ws"
            assertEquals(listOf(url to false, url to true), prompts)
            assertEquals("accepted-token", b.tokens().single().relayAccessToken)
        }

    @Test
    fun `only secure custom relays can prompt and cancelling installs nothing`() = pairingTest { relay, scope ->
        val custom = "wss://custom.example.org"
        for (url in listOf(custom, "ws://custom.example.org", "wss://trusted.example@other.example", null)) {
            val a = showingDevice()
            a.locked { it.accountQueries.insert(accountId = a.accountId, data = a.token.copy(relayUrl = url)) }
            val b = ReadingVault("B", relay)
            b.network.accepts = { false }
            var prompted = false
            val run = Pairing(a, b, relay, scope, relayToken = { _, _ ->
                prompted = true
                null
            })
            run.read()
            val end = assertIs<EnrollmentStep.Failed>(run.reader.awaitEnd())
            assertEquals(url == custom, prompted, url)
            if (prompted) assertEquals(KeyguardPairingError.CANCELLED, end.reason)
            assertTrue(b.tokens().isEmpty())
            run.shower.cancel()
        }
    }

    @Test
    fun `a malformed relay is an invalid code regardless of purchase`() = pairingTest { relay, scope ->
        for (url in listOf("wss:///missing-host", "wss://relay.example.com:443:443")) {
            for (tier in Premium.entries) {
                val b = ReadingVault("B", relay, getPurchased = PairingPurchase(tier))
                val password = ScriptedPassword(PASSWORD_B)
                val reader = b.pairings.read(PairingPurpose.AddDevice, "A", password.prompt, scope)
                val code = NativePairingCode(
                    secret = ByteArray(32) { 1 },
                    showerKey = PublicBytes(ByteArray(32) { 2 }),
                    expiresAt = b.clock.now().epochSeconds + 60,
                    relay = url,
                    ice = null,
                    purpose = PairingPurpose.AddDevice,
                )
                reader.scanCode()
                reader.submitCode(code.toText())
                val failed = assertIs<EnrollmentStep.Failed>(reader.awaitEnd())
                assertEquals(KeyguardPairingError.INVALID_CODE, failed.reason)
                assertEquals(0, password.asked.get())
                assertEquals(0, b.network.opened.get())
            }
        }
    }

    @Test
    fun `hosted pairing needs a purchase before opening the room`() = pairingTest { relay, scope ->
        for (tier in listOf(Premium.NONE, Premium.INCLUDED)) {
            val a = showingDevice(type = NativeAccountType.Shareable)
            val network = PairingNetwork(relay)
            val service = testPairings(
                a.manager,
                a.clock,
                a.sessions,
                relay,
                getPurchased = PairingPurchase(tier),
                network = network,
            )
            val before = a.statementIds()
            for (guest in listOf(null, "Ann")) {
                val pairing = service.signingPairing(a.accountId, guest, "B", scope, { _, _ ->
                    error("Unexpected prompt")
                })
                pairing.showCode()
                assertPremiumRequired(pairing)
            }
            assertEquals(0, network.opened.get())
            assertEquals(before, a.statementIds())
        }
    }

    @Test
    fun `the joining device needs its own purchase before a hosted password prompt or connection`() =
        pairingTest { relay, scope ->
            val a = showingDevice(type = NativeAccountType.Shareable)
            for (guest in listOf(null, "Ann")) {
                for (tier in listOf(Premium.NONE, Premium.INCLUDED)) {
                    val b = ReadingVault("B", relay, getPurchased = PairingPurchase(tier))
                    val password = ScriptedPassword(PASSWORD_B)
                    val run = Pairing(a, b, relay, scope, passwordB = password, guest = guest)
                    run.read()
                    assertPremiumRequired(run.reader)
                    assertEquals(0, password.asked.get())
                    assertEquals(0, b.network.opened.get())
                    assertNothingOn(b)
                    run.shower.cancel()
                }
            }
        }

    @Test
    fun `self hosted pairing uses the account relay on both devices for additions and invitations`() =
        pairingTest { relay, scope ->
            val url = "wss://relay.example.com"
            for (guest in listOf(null, "Ann")) {
                val a = showingDevice(type = NativeAccountType.Shareable)
                val host = P2pNetwork(
                    relayUrl = url,
                    iceUrl = "https://relay.example.com/ice",
                    accessToken = "host-only-credential",
                    relayStorage = false,
                )
                assertTrue(NativeRelayStorage(a.manager).set(a.accountId, host))
                val b = ReadingVault("B", relay, getPurchased = PairingPurchase(Premium.INCLUDED))
                b.savedNetwork = P2pNetwork(
                    relayUrl = "https://RELAY.example.com:443",
                    accessToken = "local-credential",
                )
                b.network.accepts = { it.token == "local-credential" }
                val run = Pairing(a, b, relay, scope, purchasedA = PairingPurchase(Premium.NONE), guest = guest)
                scope.person(run.shower)
                scope.person(run.reader)
                run.read()
                assertIs<EnrollmentStep.Done>(run.reader.awaitEnd())
                assertIs<EnrollmentStep.Done>(run.shower.awaitEnd())
                val joined = b.tokens().single()
                assertEquals(url, joined.relayUrl)
                assertEquals(host.iceUrl, joined.iceUrl)
                assertFalse(joined.relayStorage)
                assertEquals("local-credential", joined.relayAccessToken)
            }
        }

    @Test
    fun `a purchase lost during verification prevents installation`() = pairingTest { relay, scope ->
        for (guest in listOf(null, "Ann")) {
            val purchase = PairingPurchase(Premium.PURCHASED)
            val b = ReadingVault("B", relay, getPurchased = purchase)
            val a = showingDevice(type = NativeAccountType.Shareable)
            val before = a.statementIds()
            val run = Pairing(a, b, relay, scope, guest = guest)
            scope.person(run.shower)
            scope.personAfter(run.reader) { purchase.status.value = Premium.NONE }
            run.read()
            assertPremiumRequired(run.reader)
            assertNothingOn(b)
            assertIs<EnrollmentStep.Failed>(run.shower.awaitEnd())
            assertEquals(before, a.statementIds())
        }
    }

    @Test
    fun `the owner is not prompted after losing the purchase while showing the code`() = pairingTest { relay, scope ->
        val purchase = PairingPurchase(Premium.PURCHASED)
        val a = showingDevice()
        val b = ReadingVault("B", relay)
        val password = ScriptedPassword(PASSWORD_A)
        val run = Pairing(a, b, relay, scope, passwordA = password, purchasedA = purchase)
        val code = run.code()
        purchase.status.value = Premium.NONE
        scope.person(run.shower)
        scope.person(run.reader)
        run.read(code)
        assertPremiumRequired(run.shower)
        assertEquals(0, password.asked.get())
        assertIs<EnrollmentStep.Failed>(run.reader.awaitEnd())
        assertNothingOn(b)
    }

    @Test
    fun `a purchase lost by the owner before signing leaves both devices unchanged`() = pairingTest { relay, scope ->
        for (guest in listOf(null, "Ann")) {
            val purchase = PairingPurchase(Premium.PURCHASED)
            val a = showingDevice(type = NativeAccountType.Shareable)
            val b = ReadingVault("B", relay)
            val before = a.statementIds()
            val approval = ScriptedPassword(PASSWORD_A) { purchase.status.value = Premium.NONE }
            val run = Pairing(a, b, relay, scope, passwordA = approval, purchasedA = purchase, guest = guest)
            scope.person(run.shower)
            scope.person(run.reader)
            run.read()
            assertPremiumRequired(run.shower)
            assertIs<EnrollmentStep.Failed>(run.reader.awaitEnd())
            assertEquals(before, a.statementIds())
            assertNothingOn(b)
        }
    }

    @Test
    fun `a purchase lost during owner approval stops the reader before wrapping keys`() = pairingTest { relay, scope ->
        for (guest in listOf(null, "Ann")) {
            val purchase = PairingPurchase(Premium.PURCHASED)
            val a = showingDevice(type = NativeAccountType.Shareable)
            val b = ReadingVault("B", relay, getPurchased = purchase)
            val approval = ScriptedPassword(PASSWORD_A) { purchase.status.value = Premium.NONE }
            val run = Pairing(a, b, relay, scope, passwordA = approval, guest = guest)
            scope.person(run.shower)
            scope.person(run.reader)
            run.read()
            val step = withTimeout(PAIRING_TIMEOUT) {
                run.reader.step.first {
                    it is EnrollmentStep.Failed || it is EnrollmentStep.Done || it == EnrollmentStep.Transferring
                }
            }
            assertEquals(KeyguardPairingError.RELAY_PREMIUM_REQUIRED, assertIs<EnrollmentStep.Failed>(step).reason)
            assertNothingOn(b)
        }
    }
}

/** The local password is requested after both sides approved the digits. */
class NativeAccountPairingPromptTest {
    @Test
    fun `a reader disconnect during the password prompt ends as a network error`() = pairingTest { relay, scope ->
        val a = showingDevice()
        val b = ReadingVault("B", relay)
        val before = a.statementIds()
        val waiting = WaitingPassword()
        val run = Pairing(a, b, relay, scope, passwordA = waiting.password)
        scope.person(run.shower)
        scope.person(run.reader)
        run.read()
        waiting.awaitOpen()
        run.reader.cancel()
        val failure = assertIs<EnrollmentStep.Failed>(run.shower.awaitEnd())
        assertEquals(KeyguardPairingError.NETWORK, failure.reason)
        waiting.awaitDismissed()
        assertEquals(before, a.statementIds())
        assertNothingOn(b)
    }

    @Test
    fun `a local password prompt timing out has its own error`() = pairingTest { relay, scope ->
        val a = showingDevice()
        val b = ReadingVault("B", relay)
        val before = a.statementIds()
        val waiting = WaitingPassword()
        val run = Pairing(
            a,
            b,
            relay,
            scope,
            passwordA = waiting.password,
            timings = TEST_PAIRING_TIMINGS.copy(passwordIdleMs = 1_000L),
        )
        scope.person(run.shower)
        scope.person(run.reader)
        run.read()
        waiting.awaitOpen()
        val failure = assertIs<EnrollmentStep.Failed>(run.shower.awaitEnd())
        val cause = assertIs<NativePairingException>(failure.cause)
        assertEquals(NativePairingException.Reason.PASSWORD_TIMEOUT, cause.reason)
        waiting.awaitDismissed()
        assertEquals(1, waiting.password.asked.get())
        assertIs<EnrollmentStep.Failed>(run.reader.awaitEnd())
        assertEquals(before, a.statementIds())
        assertNothingOn(b)
    }
}

/** One pairing between the device [a] that shows the code and the vault [b] that reads it. */
private class Pairing(
    val a: SyncDevice,
    val b: ReadingVault,
    relay: TestRelay,
    val scope: CoroutineScope,
    passwordA: ScriptedPassword = ScriptedPassword(PASSWORD_A),
    passwordB: ScriptedPassword = ScriptedPassword(PASSWORD_B),
    timings: NativePairingTimings = TEST_PAIRING_TIMINGS,
    changed: NativeAccountChanged = a.sessions,
    readerScope: CoroutineScope = scope,
    purchasedA: GetPurchased = pairingPurchase,
    /** The person [a] invites, or null to add [b] as a device of its own person. */
    guest: String? = null,
    relayToken: NativeRelayTokenPrompt? = null,
) {
    val retries = mutableListOf<Boolean>()
    val shower = testPairings(a.manager, a.clock, changed, relay, timings, a.sessions, purchasedA)
        .signingPairing(a.accountId, guest, "B", scope, { _, retry ->
            retries += retry
            passwordA.prompt()?.let(NativeApproval::Password)
        })
        .also { it.showCode() }

    private val purpose = if (guest == null) PairingPurpose.AddDevice else PairingPurpose.Invite
    val reader = b.pairings.read(purpose, "A", passwordB.prompt, readerScope, relayToken)

    suspend fun code(): String = shower.awaitCode()

    /** B reads [code], by default the one A shows. */
    suspend fun read(code: String? = null) {
        reader.scanCode()
        withTimeout(PAIRING_TIMEOUT) { reader.step.first { it == EnrollmentStep.Scanning } }
        reader.submitCode(code ?: code())
    }
}

private inline fun pairingTest(crossinline block: suspend (TestRelay, CoroutineScope) -> Unit) = realTime {
    val relay = TestRelay()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
        block(relay, scope)
    } finally {
        scope.cancel()
    }
}

/** Checks that [pairing] ends because its device has no purchase for the hosted relay. */
private suspend fun assertPremiumRequired(pairing: KeyguardPairing) {
    val failed = assertIs<EnrollmentStep.Failed>(pairing.awaitEnd())
    assertEquals(KeyguardPairingError.RELAY_PREMIUM_REQUIRED, failed.reason)
}

/** Checks that [b] holds nothing of a pairing: no account, no keys, no row of a native table. */
private fun assertNothingOn(b: ReadingVault) {
    assertEquals(emptyList(), b.tokens(), "$b")
    listOf("account", "nativeStatement", "nativeAccountState", "nativePeer").forEach {
        assertEquals(0L, b.driver.count(it), "$b: $it")
    }
}

/**
 * The most loads of the showing device's statements in one pairing: where it reads what it
 * shows, and after it took the new `deviceAdd`.
 */
private const val SHOWER_LOADS = 2
