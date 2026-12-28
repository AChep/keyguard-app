package com.artemchep.keyguard.provider.nativeaccount.pairing

import com.artemchep.keyguard.common.exception.PasswordMismatchException
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.IMPLEMENTED_VERSION
import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.PersonAdd
import com.artemchep.keyguard.feature.nativeaccount.pair.CodeRead
import com.artemchep.keyguard.feature.nativeaccount.pair.NativePairingCode
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingPurpose
import com.artemchep.keyguard.feature.nativeaccount.write.HostStatementWriter
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.feature.nativeaccount.write.Signed
import com.artemchep.keyguard.feature.nativeaccount.write.SignedRemoval
import com.artemchep.keyguard.provider.keyguard.enroll.EnrollmentStep
import com.artemchep.keyguard.provider.keyguard.enroll.KeyguardPairingError
import com.artemchep.keyguard.provider.keyguard.enroll.KeyguardPairingNotice
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.keyguard.transport.RelayRoom
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostSigner
import com.artemchep.keyguard.provider.nativeaccount.host.NativeSealingSources
import com.artemchep.keyguard.provider.nativeaccount.host.NativeSigned
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeWrapPurpose
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeAccountChanged
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.laterBuildSettings
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * Inviting a person into a shareable account, the two sides as the app runs them: the host's
 * device and a vault with no account, each on a real database of its own, the code's room on the
 * relay of the linked-devices tests, and the persons scripted. Then each way it breaks, and what
 * each side keeps of it: nothing, except for a person the host added who has
 * no device yet.
 */
@Suppress("TooManyFunctions") // One function per scenario.
class NativeInvitePairingTest {
    /** One invitation of a person named [name] by the host's device [host], read by the vault [guest]. */
    private class Invitation(
        val host: SyncDevice,
        val guest: ReadingVault,
        relay: TestRelay,
        val scope: CoroutineScope,
        passwordH: ScriptedPassword = ScriptedPassword(PASSWORD_A),
        passwordG: ScriptedPassword = ScriptedPassword(PASSWORD_B),
        // Notified when the account is removed from the host vault.
        changed: NativeAccountChanged = host.sessions,
        name: String = "Ann",
        // The host's vault as its pairing sees it.
        hostDb: VaultDatabaseManager = host.manager,
    ) {
        val shower = testPairings(hostDb, host.clock, changed, relay, sessions = host.sessions)
            .invite(host.accountId, name, "G", passwordH.prompt, scope)
            .also { it.showCode() }

        val reader = guest.pairings.read(PairingPurpose.Invite, "H", passwordG.prompt, scope)

        suspend fun code(): String = shower.awaitCode()

        /** The guest reads [code], by default the one the host shows. */
        suspend fun read(code: String? = null) {
            reader.scanCode()
            withTimeout(PAIRING_TIMEOUT) { reader.step.first { it == EnrollmentStep.Scanning } }
            reader.submitCode(code ?: code())
        }
    }

    private inline fun inviteTest(crossinline block: suspend (TestRelay, CoroutineScope) -> Unit) = realTime {
        val relay = TestRelay()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            block(relay, scope)
        } finally {
            scope.cancel()
        }
    }

    private fun host(): SyncDevice = showingDevice("H", type = AccountType.Shareable)

    /** Checks that [vault] holds nothing of an invitation: no account, no keys, no row of a native table. */
    private fun assertNothingOn(vault: ReadingVault) {
        assertEquals(emptyList(), vault.tokens(), "$vault")
        val tables = listOf(
            "account",
            "nativeStatement",
            "nativeAccountState",
            "nativePeer",
            "nativeKey",
        )
        tables.forEach {
            assertEquals(0L, vault.driver.count(it), "$vault: $it")
        }
    }

    /**
     * What [host] holds beyond [before] is nothing, or the `personAdd` of a person with no device:
     * what an invitation that broke after the host stored it leaves.
     */
    private fun assertAtMostAPersonWithNoDevice(
        host: SyncDevice,
        before: Set<Id>,
    ) {
        val statements = host.locked { host.store().statements().statements }
        val added = statements.keys - before
        assertTrue(added.size <= 1, "$added")
        added.forEach { assertIs<PersonAdd>(statements.getValue(it)) }
        val state = host.state()
        added.forEach { person -> assertTrue(state.devices.values.none { it.person == person }) }
        host.checkAgainstRebuild()
    }

    private fun SyncDevice.state(): AccountState = locked { AccountState.of(store().statementHoldings()) }

    @Test
    fun failedFinalWriteLeavesEnrolmentUnconfirmed() = inviteTest { relay, scope ->
        val host = host()
        val guest = ReadingVault("G", relay)
        val hostDb = FailedFinalWrite(host, guest)
        val run = Invitation(host, guest, relay, scope, hostDb = hostDb)
        scope.person(run.shower)
        scope.person(run.reader)
        run.read()
        val showerEnd = run.shower.awaitEnd()
        val readerEnd = run.reader.awaitEnd()
        assertTrue(hostDb.injected)
        assertIs<EnrollmentStep.Failed>(showerEnd)
        val device = guest.device()
        assertTrue(device.device in device.statementIds())
        assertFalse(device.device in host.statementIds())
        val done = assertIs<EnrollmentStep.Done>(readerEnd)
        assertEquals(KeyguardPairingNotice.UNHEARD, done.notice)
        assertTrue(guest.tokens().single().installedBeforePeer)
    }

    @Test
    fun `the invitee's device ends with the account as a new person, the host's with the person and device`() =
        inviteTest { relay, scope ->
            val host = host()
            val checks = PairingChecksCrypto()
            val guest = ReadingVault("G", relay, crypto = checks)
            val before = host.statementIds()
            val run = Invitation(host, guest, relay, scope)
            scope.person(run.shower)
            scope.person(run.reader)
            run.read()
            assertIs<EnrollmentStep.Done>(run.reader.awaitEnd())
            assertIs<EnrollmentStep.Done>(run.shower.awaitEnd())

            // The guest's token: the account, shareable, its person the new one, its own device.
            val token = guest.tokens().single()
            assertTrue(token.installedBeforePeer)
            assertEquals(host.token.account, token.account)
            assertEquals(NativeAccountToken.Type.Shareable, token.type)
            assertEquals(IMPLEMENTED_VERSION, token.format)
            assertEquals(host.token.relayUrl, token.relayUrl)
            assertFalse(token.person == host.token.person)
            val device = guest.device()
            val person = Id.parseHex(token.person)

            assertEquals(listOf(1, 1), checks.checksOf(host, host.device))
            assertEquals(listOf(1), checks.checksOf(host, person))

            // The host holds the new person, active, and their device; both hold the same statements.
            val hostState = host.state()
            assertEquals(true, hostState.people[person])
            assertEquals(setOf(device.device), hostState.devices.filterValues { it.person == person }.keys)
            assertTrue(hostState.isActiveDeviceOf(device.device, person))
            assertEquals(before + person + device.device, host.statementIds())
            assertEquals(host.statementIds(), device.statementIds())
            assertEquals("Ann", host.locked { host.store().personName(person) })

            // The guest's own name, its recovery box, and a kit's code that opens only with its password.
            assertEquals("Ann", device.locked { device.store().personName(person) })
            assertEquals("Ann", guest.database.profileQueries.getByAccountId(token.id).executeAsOne().data_.name)
            assertTrue(device.locked { device.store().keepsRecoveryBox(person) })
            val kit = assertNotNull(token.kitCode)
            assertNull(testWrapping.open(person, person, NativeWrapPurpose.KitCode, PASSWORD_B, kit))
            val account = Id.parseHex(token.account)
            assertNotNull(testWrapping.open(account, person, NativeWrapPurpose.KitCode, PASSWORD_B, kit))
                .close()
            assertNull(testWrapping.open(account, person, NativeWrapPurpose.KitCode, PASSWORD_A, kit))
            // The seed opens with its password to the key the `personAdd` carries.
            val added = host.locked { host.store().statementBytes(person) }
            val read = (Statements(host.primitives).read(checkNotNull(added)) as Read.Ok).value
            val signKey = (read.fields.kind as PersonAddFields).signKey
            testWrapping.openSigningSeed(token, PASSWORD_B)!!.use { seed ->
                assertEquals(signKey, PublicBytes(testNativeCrypto.ed25519PublicKey(seed.secret)))
            }
            assertNull(testWrapping.openSigningSeed(token, PASSWORD_A))
            // The organization row of the account, which shows no name the guest does not hold.
            val organization = guest.database.organizationQueries.getByAccountId(token.id).executeAsList().single()
            assertEquals(token.account, organization.organizationId)
            host.checkAgainstRebuild()
            device.checkAgainstRebuild()
        }

    @Test
    fun `digits rejected on either side leave nothing on either`() = inviteTest { relay, scope ->
        listOf(true, false).forEach { onHost ->
            val host = host()
            val guest = ReadingVault("G", relay)
            val before = host.statementIds()
            val run = Invitation(host, guest, relay, scope)
            scope.person(run.shower, confirm = !onHost)
            scope.person(run.reader, confirm = onHost)
            run.read()
            assertIs<EnrollmentStep.Failed>(run.shower.awaitEnd())
            assertIs<EnrollmentStep.Failed>(run.reader.awaitEnd())
            assertEquals(before, host.statementIds())
            assertNothingOn(guest)
        }
    }

    @Test
    fun `the minimum rising after the code was shown, before the genesis goes, ends the invitation as too old`() =
        inviteTest { relay, scope ->
            val host = host()
            val guest = ReadingVault("G", relay)
            val before = host.statementIds()
            val raise = Bundle(statements = listOf(host.laterBuildSettings(2uL)))
            val password = ScriptedPassword(PASSWORD_A)
            val run = Invitation(host, guest, relay, scope, passwordH = password)
            // The digits show on both; a later build of the host raises the minimum; then H confirms.
            scope.personAfter(run.shower) { takeByHand(host, host, raise) }
            scope.person(run.reader)
            run.read()
            val failed = assertIs<EnrollmentStep.Failed>(run.shower.awaitEnd())
            assertEquals(KeyguardPairingError.UPDATE_REQUIRED, failed.reason)
            // The genesis did not go: the invitee never answered it, so the host asked for no password.
            assertIs<EnrollmentStep.Failed>(run.reader.awaitEnd())
            assertEquals(0, password.asked.get(), "The genesis went, and the invitee answered it.")
            assertNothingOn(guest)
            val settings = Statements(host.primitives).idOf(raise.statements.single().toByteArray())
            assertEquals(before + settings, host.statementIds(), "The host stored more than the settings.")
        }

    @Test
    fun `a wrong app password on the host's device is asked again, and three end it with nothing stored`() =
        inviteTest { relay, scope ->
            val host = host()
            val guest = ReadingVault("G", relay)
            val password = ScriptedPassword("wrong", PASSWORD_A)
            val run = Invitation(host, guest, relay, scope, passwordH = password)
            scope.person(run.shower)
            scope.person(run.reader)
            run.read()
            assertIs<EnrollmentStep.Done>(run.reader.awaitEnd())
            assertIs<EnrollmentStep.Done>(run.shower.awaitEnd())
            assertEquals(2, password.asked.get())

            val other = ReadingVault("O", relay)
            val before = host.statementIds()
            val wrong = Invitation(host, other, relay, scope, passwordH = ScriptedPassword("wrong"))
            scope.person(wrong.shower)
            scope.person(wrong.reader)
            wrong.read()
            val failed = assertIs<EnrollmentStep.Failed>(wrong.shower.awaitEnd())
            assertIs<PasswordMismatchException>(failed.cause)
            assertIs<EnrollmentStep.Failed>(wrong.reader.awaitEnd())
            assertEquals(before, host.statementIds())
            assertNothingOn(other)
        }

    @Test
    fun `no app password on the invitee's device ends it before the handshake`() = inviteTest { relay, scope ->
        val host = host()
        val guest = ReadingVault("G", relay)
        val before = host.statementIds()
        val run = Invitation(host, guest, relay, scope, passwordG = ScriptedPassword(null))
        run.read()
        assertEquals(KeyguardPairingError.CANCELLED, assertIs<EnrollmentStep.Failed>(run.reader.awaitEnd()).reason)
        run.shower.cancel()
        assertNothingOn(guest)
        assertEquals(before, host.statementIds())
    }

    @Test
    fun `the invitee disconnecting during the host password prompt leaves no person`() = inviteTest { relay, scope ->
        val host = host()
        val guest = ReadingVault("G", relay)
        val before = host.statementIds()
        val waiting = WaitingPassword()
        val run = Invitation(host, guest, relay, scope, passwordH = waiting.password)
        scope.person(run.shower)
        scope.person(run.reader)
        run.read()
        waiting.awaitOpen()
        run.reader.cancel()
        val failure = assertIs<EnrollmentStep.Failed>(run.shower.awaitEnd())
        assertEquals(KeyguardPairingError.NETWORK, failure.reason)
        waiting.awaitDismissed()
        assertEquals(before, host.statementIds())
        assertNothingOn(guest)
    }

    @Test
    fun `the invitee's device gone after message 2 leaves nothing on it`() = inviteTest { relay, scope ->
        val host = host()
        val guest = ReadingVault("G", relay)
        val before = host.statementIds()
        lateinit var run: Invitation
        // The host's person is asked for the password once message 2 arrived: then the invitee's device goes.
        val password = ScriptedPassword(PASSWORD_A, before = { run.reader.cancel() })
        run = Invitation(host, guest, relay, scope, passwordH = password)
        scope.person(run.shower)
        scope.person(run.reader)
        run.read()
        assertIs<EnrollmentStep.Failed>(run.shower.awaitEnd())
        assertIs<EnrollmentStep.Failed>(run.reader.awaitEnd())
        assertNothingOn(guest)
        assertAtMostAPersonWithNoDevice(host, before)
    }

    @Test
    fun `the host's device gone after it stored the personAdd leaves a person with no device`() =
        inviteTest { relay, scope ->
            val host = host()
            val guest = ReadingVault("G", relay)
            val before = host.statementIds()
            lateinit var run: Invitation
            var told = false
            // Told after the transaction that stored the personAdd, before message 3.
            val changed = NativeAccountChanged { accountId ->
                if (!told) {
                    told = true
                    run.shower.cancel()
                }
                host.sessions.changed(accountId)
            }
            run = Invitation(host, guest, relay, scope, changed = changed)
            scope.person(run.shower)
            scope.person(run.reader)
            run.read()
            assertIs<EnrollmentStep.Failed>(run.shower.awaitEnd())
            assertIs<EnrollmentStep.Failed>(run.reader.awaitEnd())
            assertTrue(told)
            assertNothingOn(guest)
            val added = host.statementIds() - before
            assertIs<PersonAdd>(host.locked { host.store().statements().statements.getValue(added.single()) })
            assertAtMostAPersonWithNoDevice(host, before)
        }

    @Test
    fun `an expired code, and a code used a second time, are refused with nothing stored`() =
        inviteTest { relay, scope ->
            val host = host()
            val guest = ReadingVault("G", relay)
            val run = Invitation(host, guest, relay, scope)
            scope.person(run.shower)
            scope.person(run.reader)
            val code = run.code()
            val expiresAt = (NativePairingCode.readText(code) as CodeRead.Ok).code.expiresAt
            // An hour from when it is shown, by default.
            assertEquals(3_600L, expiresAt - host.now.epochSeconds, "the expiry: $expiresAt")

            // Read once it expired: refused before the password, the handshake or a key.
            val late = ReadingVault("L", relay)
            late.now = Instant.fromEpochSeconds(expiresAt) + 1.seconds
            val lateReader = late.pairings.read(PairingPurpose.Invite, "H", ScriptedPassword(PASSWORD_B).prompt, scope)
            lateReader.scanCode()
            lateReader.submitCode(code)
            assertEquals(KeyguardPairingError.EXPIRED, assertIs<EnrollmentStep.Failed>(lateReader.awaitEnd()).reason)
            assertNothingOn(late)

            run.read(code)
            assertIs<EnrollmentStep.Done>(run.reader.awaitEnd())
            assertIs<EnrollmentStep.Done>(run.shower.awaitEnd())
            val after = host.statementIds()

            // A second device with the same code, its clock a second short of the expiry: nobody answers.
            val second = ReadingVault("S", relay)
            second.now = Instant.fromEpochSeconds(expiresAt) - 1.seconds
            val again = second.pairings.read(PairingPurpose.Invite, "H", ScriptedPassword(PASSWORD_B).prompt, scope)
            again.scanCode()
            again.submitCode(code)
            assertEquals(KeyguardPairingError.EXPIRED, assertIs<EnrollmentStep.Failed>(again.awaitEnd()).reason)
            assertNothingOn(second)
            assertEquals(after, host.statementIds())
        }

    @Test
    fun `a private account, and a guest's device, show no invitation`() = inviteTest { relay, scope ->
        val private = showingDevice("P")
        val guest = ReadingVault("G", relay)
        val refused = Invitation(private, guest, relay, scope)
        val failed = assertIs<EnrollmentStep.Failed>(refused.shower.awaitEnd())
        assertEquals(NativePairingException.Reason.NOT_HOST, assertIs<NativePairingException>(failed.cause).reason)
        refused.reader.cancel()

        // A guest, invited, tries to invite in turn.
        val host = host()
        val run = Invitation(host, guest, relay, scope)
        scope.person(run.shower)
        scope.person(run.reader)
        run.read()
        assertIs<EnrollmentStep.Done>(run.reader.awaitEnd())
        assertIs<EnrollmentStep.Done>(run.shower.awaitEnd())
        val asGuest = guest.device()
        val before = asGuest.statementIds()
        val other = ReadingVault("O", relay)
        val byGuest = Invitation(asGuest, other, relay, scope, passwordH = ScriptedPassword(PASSWORD_B))
        val notHost = assertIs<EnrollmentStep.Failed>(byGuest.shower.awaitEnd())
        assertEquals(NativePairingException.Reason.NOT_HOST, assertIs<NativePairingException>(notHost.cause).reason)
        byGuest.reader.cancel()
        assertEquals(before, asGuest.statementIds())
        assertNothingOn(other)
    }

    @Test
    fun `a removal of the person taken before message 3 keeps it from the invitee's device`() =
        inviteTest { relay, scope ->
            val host = host()
            val guest = ReadingVault("G", relay)
            val before = host.statementIds()
            var removed = false
            // Told between the store of the personAdd and message 3: the person is removed, as
            // another device of the host would remove them, by a statement this device takes.
            val changed = NativeAccountChanged { accountId ->
                if (!removed) {
                    removed = true
                    val person = (host.statementIds() - before).single()
                    runBlocking { removePerson(host, person) }
                }
                host.sessions.changed(accountId)
            }
            val run = Invitation(host, guest, relay, scope, changed = changed)
            val code = run.code()
            val secret = (NativePairingCode.readText(code) as CodeRead.Ok).code.secret
            scope.person(run.shower)
            scope.person(run.reader)
            run.read(code)
            val failedH = assertIs<EnrollmentStep.Failed>(run.shower.awaitEnd())
            assertEquals(
                NativePairingException.Reason.PERSON_REMOVED,
                assertIs<NativePairingException>(failedH.cause).reason,
            )
            val failedG = assertIs<EnrollmentStep.Failed>(run.reader.awaitEnd())
            assertTrue(removed)
            assertNothingOn(guest)
            val state = host.state()
            val person = (state.people.keys - Id.parseHex(host.token.person)).single()
            assertEquals(false, state.people[person])
            // Nothing secret in a failure: the seed, the code's secret, the code's text, and the name
            // of its room on the relay. A pairing keeps no queue slot, and has no log to write to.
            val seed = checkNotNull(testWrapping.openSigningSeed(host.token, PASSWORD_A)).use { it.secret.copyOf() }
            listOf(secret, seed).forEach { bytes ->
                assertFalse(guest.driver.holds(bytes))
                listOf(failedH, failedG).forEach { failed ->
                    assertFalse(bytes.toHexString() in "$failed ${failed.cause?.message}".lowercase())
                }
            }
            val room = RelayRoom.forInvite(secret, NativeCryptoGenerator()).id
            listOf(code, room).forEach { text ->
                listOf(failedH, failedG).forEach { failed ->
                    val rendered = "$failed ${failed.cause} ${failed.cause?.message}"
                    assertFalse(text.lowercase() in rendered.lowercase(), "A failure names the code or its room.")
                }
            }
        }

    @Test
    fun `a removal of the account taken before message 3 keeps it from the invitee's device`() =
        inviteTest { relay, scope ->
            val host = host()
            val guest = ReadingVault("G", relay)
            var removed = false
            // Told between the store of the personAdd and message 3: the account is removed from
            // the host's vault, as its screen removes it.
            val changed = NativeAccountChanged { accountId ->
                if (!removed) {
                    removed = true
                    runBlocking {
                        removeAccountUseCase(host.manager, host.sessions)(setOf(AccountId(accountId))).bind()
                    }
                }
            }
            val run = Invitation(host, guest, relay, scope, changed = changed)
            scope.person(run.shower)
            scope.person(run.reader)
            run.read()
            val failedH = assertIs<EnrollmentStep.Failed>(run.shower.awaitEnd())
            assertEquals(
                NativePairingException.Reason.PERSON_REMOVED,
                assertIs<NativePairingException>(failedH.cause).reason,
            )
            assertIs<EnrollmentStep.Failed>(run.reader.awaitEnd())
            assertTrue(removed)
            assertNothingOn(guest)
            assertEquals(emptyList(), host.database.accountQueries.get().executeAsList())
        }

    @Test
    fun `the invitation writes no device or person secrets before installation`() = inviteTest { relay, scope ->
        val host = host()
        val crypto = RecordingCrypto()
        lateinit var guest: ReadingVault
        val dumps = mutableMapOf<String, String>()
        guest = ReadingVault(
            "G",
            relay,
            crypto = crypto,
            onOpen = { dumps["before the handshake"] = guest.driver.dumpHex() },
        )
        val run = Invitation(host, guest, relay, scope)
        scope.person(run.shower)
        scope.launch {
            run.reader.step.filterIsInstance<EnrollmentStep.Verify>().first()
            dumps["at the digits"] = guest.driver.dumpHex()
            run.reader.approve()
        }
        run.read()
        assertIs<EnrollmentStep.Done>(run.reader.awaitEnd())
        assertIs<EnrollmentStep.Done>(run.shower.awaitEnd())
        val atEnd = guest.driver.dumpHex()

        // Include the actual device keys in the scan even if their generator changes.
        val token = guest.tokens().single()
        val keys = token.deviceKeys as NativeAccountToken.DeviceKeys.InVault
        val device = listOf(keys.signingSeed, keys.sessionSecret).map { Base64.decode(it).toHexString() }
        val sealing = Base64.decode(token.sealingSecret)
        val seed = checkNotNull(testWrapping.openSigningSeed(token, PASSWORD_B)).use { it.secret.copyOf() }
        val kit = checkNotNull(
            testWrapping.open(
                Id.parseHex(token.account),
                Id.parseHex(token.person),
                NativeWrapPurpose.KitCode,
                PASSWORD_B,
                checkNotNull(token.kitCode),
            ),
        ).use { it.secret.copyOf() }
        val drawn = crypto.draws.map { it.toHexString() }
        val person = listOf(seed, sealing, kit).map { it.toHexString() }
        assertTrue(drawn.containsAll(person), "The three secrets are the pairing's draws.")
        assertEquals(setOf("before the handshake", "at the digits"), dumps.keys)
        dumps.forEach { (point, dump) ->
            (drawn + device).forEach { secret ->
                assertFalse(secret.uppercase() in dump, "$point: a secret the pairing drew is in a table.")
            }
        }
        // Once installed: the sealing secret is the token's, as a private account keeps it; the seed
        // and the kit's code only wrapped.
        listOf(seed, kit).forEach { assertFalse(it.toHexString().uppercase() in atEnd) }
        listOf(seed, kit).forEach { assertFalse(guest.driver.holds(it)) }
    }

    @Test
    fun `an invitation cancelled at the digits stores no device or person secrets`() = inviteTest { relay, scope ->
        val host = host()
        val crypto = RecordingCrypto()
        val guest = ReadingVault("G", relay, crypto = crypto)
        val run = Invitation(host, guest, relay, scope)
        scope.person(run.shower)
        lateinit var atDigits: String
        scope.launch {
            run.reader.step.filterIsInstance<EnrollmentStep.Verify>().first()
            atDigits = guest.driver.dumpHex()
            run.reader.cancel()
        }
        run.read()
        assertIs<EnrollmentStep.Failed>(run.reader.awaitEnd())
        run.shower.cancel()
        assertNothingOn(guest)
        val afterCancel = guest.driver.dumpHex()
        assertTrue(crypto.draws.isNotEmpty())
        crypto.draws.map { it.toHexString().uppercase() }.forEach { secret ->
            assertFalse(secret in atDigits, "A pairing secret reached a table before installation.")
            assertFalse(secret in afterCancel)
        }
    }

    @Test
    fun `each way in refuses a code of the other's purpose, before the password, with nothing stored or sent`() =
        inviteTest { relay, scope ->
            // An invitation read by the entry that adds an account of one's own.
            val host = host()
            val invited = ReadingVault("G", relay)
            val run = Invitation(host, invited, relay, scope)
            val inviteCode = run.code()
            val asked = ScriptedPassword(PASSWORD_B)
            val asOwn = invited.pairings.read(PairingPurpose.AddDevice, "A", asked.prompt, scope)
            asOwn.scanCode()
            asOwn.submitCode(inviteCode)
            assertEquals(KeyguardPairingError.WRONG_KIND, assertIs<EnrollmentStep.Failed>(asOwn.awaitEnd()).reason)

            // A code to add an account, read by the entry that joins as an invited person.
            val own = showingDevice("A")
            val shower = testPairings(own.manager, own.clock, own.sessions, relay)
                .show(own.accountId, "B", ScriptedPassword(PASSWORD_A).prompt, scope)
                .also { it.showCode() }
            val addCode = shower.awaitCode()
            val other = ReadingVault("B", relay)
            val asInvited = other.pairings.read(PairingPurpose.Invite, "A", asked.prompt, scope)
            asInvited.scanCode()
            asInvited.submitCode(addCode)
            assertEquals(
                KeyguardPairingError.WRONG_KIND,
                assertIs<EnrollmentStep.Failed>(asInvited.awaitEnd()).reason,
            )

            assertEquals(0, asked.asked.get(), "The password was asked for.")
            listOf(invited, other).forEach { vault ->
                assertEquals(0, vault.network.opened.get(), "$vault reached the relay.")
                assertNothingOn(vault)
            }
            // Each code is still good for the entry it was made for.
            scope.person(run.shower)
            scope.person(run.reader)
            run.read(inviteCode)
            assertIs<EnrollmentStep.Done>(run.reader.awaitEnd())
            shower.cancel()
            run.shower.awaitEnd()
        }

    @Test
    fun `message 4 not written still ends with the account added, and says the host may not know of it`() =
        inviteTest { relay, scope ->
            val host = host()
            val before = host.statementIds()
            lateinit var guest: ReadingVault
            // Once the install committed, the network goes away: message 4 does not go out.
            guest = ReadingVault("G", relay, afterMutate = {
                if (guest.tokens().isNotEmpty()) guest.network.closeAll()
            })
            val run = Invitation(host, guest, relay, scope)
            scope.person(run.shower)
            scope.person(run.reader)
            run.read()
            val done = assertIs<EnrollmentStep.Done>(run.reader.awaitEnd())
            assertEquals(KeyguardPairingNotice.UNHEARD, done.notice)
            assertIs<EnrollmentStep.Failed>(run.shower.awaitEnd())
            // What was installed stays: the account, and the device that the host does not know.
            val device = guest.device()
            assertEquals(Id.parseHex(guest.tokens().single().person), device.store().person)
            assertTrue(device.device in device.statementIds())
            assertFalse(device.device in host.statementIds())
            assertAtMostAPersonWithNoDevice(host, before)
            device.checkAgainstRebuild()
        }

    @Test
    fun `a deviceAdd the host holds already ends the invitation as done`() = inviteTest { relay, scope ->
        val host = host()
        val guest = ReadingVault("G", relay)
        var taken = false
        // The invitee's deviceAdd reaches the host before message 4 does.
        val hostDb = object : VaultDatabaseManager by host.manager {
            override fun <T> mutate(
                tag: String,
                block: suspend (Database) -> T,
            ) = ioEffect {
                if (!taken && guest.tokens().isNotEmpty()) {
                    taken = true
                    val joined = guest.device()
                    val bytes = checkNotNull(joined.locked { joined.store().statementBytes(joined.device) })
                    host.locked { database ->
                        database.transactionWithResult {
                            val store = host.store()
                            val answer = store.takeStatement(bytes, host.now, from = joined.device)
                            assertEquals(StatementAnswer.Take, answer)
                        }
                    }
                }
                host.manager.mutate(tag, block).bind()
            }
        }
        val run = Invitation(host, guest, relay, scope, hostDb = hostDb)
        scope.person(run.shower)
        scope.person(run.reader)
        run.read()
        assertIs<EnrollmentStep.Done>(run.reader.awaitEnd())
        assertIs<EnrollmentStep.Done>(run.shower.awaitEnd())
        assertTrue(taken)
        val device = guest.device()
        assertTrue(host.state().isActiveDeviceOf(device.device, device.store().person))
    }

    @Test
    fun `a deviceAdd of a person removed after message 3 went leaves nothing on the host`() =
        inviteTest { relay, scope ->
            val host = host()
            val guest = ReadingVault("G", relay)
            var removedAt: String? = null
            // Once the invitee installed, and before the host takes message 4, the host removes the person.
            val hostDb = object : VaultDatabaseManager by host.manager {
                override fun <T> mutate(
                    tag: String,
                    block: suspend (Database) -> T,
                ) = ioEffect {
                    if (removedAt == null && guest.tokens().isNotEmpty()) {
                        removePerson(host, Id.parseHex(guest.tokens().single().person))
                        removedAt = host.driver.dumpHex()
                    }
                    host.manager.mutate(tag, block).bind()
                }
            }
            val run = Invitation(host, guest, relay, scope, hostDb = hostDb)
            scope.person(run.shower)
            scope.person(run.reader)
            run.read()
            assertIs<EnrollmentStep.Failed>(run.shower.awaitEnd())
            run.reader.awaitEnd()
            val removed = checkNotNull(removedAt)
            assertEquals(removed, host.driver.dumpHex(), "The host kept something of message 4.")
        }

    @Test
    fun `a code used again after its digits were rejected is refused`() = inviteTest { relay, scope ->
        val host = host()
        val guest = ReadingVault("G", relay)
        val before = host.statementIds()
        val run = Invitation(host, guest, relay, scope)
        val code = run.code()
        val expiresAt = (NativePairingCode.readText(code) as CodeRead.Ok).code.expiresAt
        scope.person(run.shower)
        scope.person(run.reader, confirm = false)
        run.read(code)
        assertIs<EnrollmentStep.Failed>(run.reader.awaitEnd())
        assertIs<EnrollmentStep.Failed>(run.shower.awaitEnd())

        // The same code again, its clock a second short of the expiry: nobody answers.
        val second = ReadingVault("S", relay)
        second.now = Instant.fromEpochSeconds(expiresAt) - 1.seconds
        val again = second.pairings.read(PairingPurpose.Invite, "H", ScriptedPassword(PASSWORD_B).prompt, scope)
        scope.person(again)
        again.scanCode()
        again.submitCode(code)
        assertEquals(KeyguardPairingError.EXPIRED, assertIs<EnrollmentStep.Failed>(again.awaitEnd()).reason)
        assertNothingOn(second)
        assertEquals(before, host.statementIds())
    }

    /**
     * The host's `personRemove` of [person], made by the module's writer and taken as the host's
     * statements are, in a transaction that takes a removal: the sessions and what listens are
     * told which devices and people stay active, and it returns once each writer it cancelled is over.
     */
    private suspend fun removePerson(
        host: SyncDevice,
        person: Id,
    ) {
        val signer = NativeHostSigner(testNativeCrypto)
        host.sessions.takingRemovals { removals ->
            host.manager.mutate("remove") { database ->
                database.transaction {
                    val store = host.store()
                    NativeSealingSources(store).use { sources ->
                        val writer = HostStatementWriter(host.primitives)
                        val signed = writer.remove(store, RemovalTarget.PersonRemove(person), host.signer(), sources)
                        val removal = assertIs<Signed.Done<SignedRemoval>>(signed).value
                        val taken = NativeSigned(removal.statement, removal.newKeys)
                        try {
                            check(signer.takeAndRebuild(database, store, taken, host.now))
                        } finally {
                            taken.wipe()
                        }
                        removals.statementsTaken(database, store, host.now)
                    }
                }
            }.bind()
        }
    }
}
