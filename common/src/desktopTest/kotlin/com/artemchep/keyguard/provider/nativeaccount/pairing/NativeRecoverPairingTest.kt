package com.artemchep.keyguard.provider.nativeaccount.pairing

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.Premium
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.crypto.NativeCipherEncryptor
import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.RecoveryKit
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingPurpose
import com.artemchep.keyguard.feature.nativeaccount.session.CloseWhy
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.keyguard.enroll.EnrollmentStep
import com.artemchep.keyguard.provider.keyguard.enroll.KeyguardPairingError
import com.artemchep.keyguard.provider.keyguard.enroll.KeyguardPairingNotice
import com.artemchep.keyguard.provider.keyguard.session.eventually
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardTransportFactory
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.nativeaccount.history.encryptedHistoryDriver
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountRows
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRefusal
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.share.Cast
import com.artemchep.keyguard.provider.nativeaccount.share.assertHoldsAllOf
import com.artemchep.keyguard.provider.nativeaccount.share.assertHoldsNothingOf
import com.artemchep.keyguard.provider.nativeaccount.share.factsOf
import com.artemchep.keyguard.provider.nativeaccount.share.handOver
import com.artemchep.keyguard.provider.nativeaccount.share.hostCreate
import com.artemchep.keyguard.provider.nativeaccount.share.hostGrant
import com.artemchep.keyguard.provider.nativeaccount.share.hostRemove
import com.artemchep.keyguard.provider.nativeaccount.share.hostRemoveNow
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.kept
import com.artemchep.keyguard.provider.nativeaccount.share.keyCollections
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.share.shareableHost
import com.artemchep.keyguard.provider.nativeaccount.share.state
import com.artemchep.keyguard.provider.nativeaccount.sync.HeldWriteStream
import com.artemchep.keyguard.provider.nativeaccount.sync.MemoryLink
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeAccountChanged
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessionEnd
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessions
import com.artemchep.keyguard.provider.nativeaccount.sync.RunningLink
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.awaitQuiet
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.laterBuildSettings
import com.artemchep.keyguard.provider.nativeaccount.sync.link
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.settle
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.testEnrolment
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.io.encoding.Base64
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Recovering a person with their recovery kit, the two sides as the app runs them: a device
 * of anyone in the account helps (P), and a vault with no account (N) types the kit's code;
 * each on a real database of its own, the code's room on the relay of the linked-devices
 * tests, the persons scripted. Then each way it is refused or breaks, and what each side
 * keeps of it.
 */
@Suppress("TooManyFunctions", "LargeClass") // One function per scenario, and the support of each.
class NativeRecoverPairingTest {
    /** The test participants and their recovery codes, indexed by person. */
    private class KitCast(
        val cast: Cast,
        val kits: Map<Id, ByteArray>,
    )

    /** One recovery: [helper] shows the code, [vault] types [kit] and reads it. */
    private class Recovery(
        val helper: SyncDevice,
        val vault: ReadingVault,
        relay: TestRelay,
        scope: CoroutineScope,
        kit: CharArray,
        val passwordN: ScriptedPassword = ScriptedPassword(PASSWORD_B),
        /** The helper's vault as its pairing sees it. */
        helperDb: VaultDatabaseManager = helper.manager,
        changed: NativeAccountChanged = helper.sessions,
        /** The scope N's pairing runs in. */
        readerScope: CoroutineScope = scope,
        relayToken: NativeRelayTokenPrompt? = null,
    ) {
        val shower = testPairings(
            helperDb,
            helper.clock,
            changed,
            relay,
            sessions = helper.sessions,
            getPurchased = PairingPurchase(Premium.NONE),
        )
            .showRecovery(helper.accountId, "N", scope)
            .also { it.showCode() }

        val reader = vault.pairings.recover(kit, "P", passwordN.prompt, readerScope, relayToken)

        suspend fun code(): String = shower.awaitCode()

        /** N reads [code], by default the one P shows. */
        suspend fun read(code: String? = null) {
            reader.scanCode()
            withTimeout(PAIRING_TIMEOUT) { reader.step.first { it == EnrollmentStep.Scanning } }
            reader.submitCode(code ?: code())
        }
    }

    private inline fun recoverTest(crossinline block: suspend (TestRelay, CoroutineScope) -> Unit) = realTime {
        val relay = TestRelay()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            block(relay, scope)
        } finally {
            scope.cancel()
        }
    }

    /** The kit's [code] as the format writes it on paper. */
    private fun paper(code: ByteArray): CharArray = RecoveryKit(testEnrolment.primitives).paper(code)

    /** Create the shared account and retain each person's recovery kit. */
    private fun kitCast(): KitCast {
        val kits = mutableMapOf<Id, ByteArray>()
        val h1 = shareableHost("H1")
        kits[h1.person] = checkNotNull(h1.testAccount).draft.secrets.kitCode.copyOf()
        val h2 = pairDevice(h1, "H2")
        val family = h1.hostCreate("Family")
        val work = h1.hostCreate("Work")
        val invite = { name: String ->
            var kit: ByteArray? = null
            inviteGuest(h1, name, kit = { kit = it }).also { kits[it.person] = checkNotNull(kit) }
        }
        val a1 = invite("Ann")
        val b1 = invite("Ben")
        val c1 = invite("Cy")
        h1.hostGrant(family, a1.person, GrantLevel.Edit)
        h1.hostGrant(family, b1.person, GrantLevel.View)
        h1.hostGrant(work, c1.person, GrantLevel.Edit)
        handOver(h1, a1)
        val a2 = pairDevice(a1, "A2")
        return KitCast(Cast(h1, h2, a1, a2, b1, c1, family, work), kits)
    }

    @Test
    fun `a recovery kit survives a relay token prompt and the restored device saves its own token`() =
        recoverTest { relay, scope ->
            val helper = shareableHost("H")
            val kit = checkNotNull(helper.testAccount).draft.secrets.kitCode
            val token = helper.token.copy(relayUrl = "wss://relay.example.org", relayAccessToken = "helper-token")
            helper.locked { it.accountQueries.insert(accountId = helper.accountId, data = token) }
            val vault = ReadingVault("N", relay, getPurchased = PairingPurchase(Premium.NONE))
            vault.network.accepts = { it.token == "new-token" }
            val run = Recovery(helper, vault, relay, scope, paper(kit), relayToken = { _, _ -> "new-token" })
            scope.person(run.shower)
            scope.person(run.reader)
            run.read()
            assertIs<EnrollmentStep.Done>(run.reader.awaitEnd())
            assertIs<EnrollmentStep.Done>(run.shower.awaitEnd())
            assertEquals("new-token", vault.tokens().single().relayAccessToken)
        }

    /** Runs a recovery of [kit] next to [helper] onto a new vault, which both sides end as done; the vault. */
    private suspend fun recover(
        helper: SyncDevice,
        kit: ByteArray,
        relay: TestRelay,
        scope: CoroutineScope,
        vault: ReadingVault = ReadingVault("N", relay, getPurchased = PairingPurchase(Premium.NONE)),
    ): ReadingVault {
        val run = Recovery(helper, vault, relay, scope, paper(kit))
        scope.person(run.shower)
        scope.person(run.reader)
        run.read()
        val done = assertIs<EnrollmentStep.Done>(run.reader.awaitEnd(), "N")
        assertEquals(KeyguardPairingNotice.UNHEARD, done.notice)
        assertTrue(vault.tokens().single().installedBeforePeer)
        assertIs<EnrollmentStep.Done>(run.shower.awaitEnd(), "P")
        return vault
    }

    /**
     * [vault] holds the account of [like] as its person: no kit's code waits, the seed opens with
     * the vault's password to the person's own, the box is kept, and [helper] holds its device as
     * an active device of that person.
     */
    private fun assertRecoveredAs(
        vault: ReadingVault,
        like: SyncDevice,
        helper: SyncDevice,
    ): SyncDevice {
        val token = vault.tokens().single()
        assertEquals(like.token.account, token.account)
        assertEquals(like.token.person, token.person)
        assertEquals(NativeAccountToken.Type.Shareable, token.type)
        assertNull(token.kitCode, "A kit's code waits on the device the kit restored.")
        val keys = like.personKeys()
        try {
            checkNotNull(testWrapping.openSigningSeed(token, PASSWORD_B)).use { seed ->
                assertContentEquals(keys.signingSeed, seed.secret)
            }
            assertNull(testWrapping.openSigningSeed(token, PASSWORD_A))
            assertContentEquals(keys.sealingSecret, Base64.decode(token.sealingSecret))
        } finally {
            keys.signingSeed.fill(0)
            keys.sealingSecret.fill(0)
        }
        val device = vault.device()
        assertTrue(device.locked { device.store().keepsRecoveryBox(like.person) })
        assertTrue(helper.state().isActiveDeviceOf(device.device, like.person))
        assertFalse(device.device == like.device)
        device.checkAgainstRebuild()
        helper.checkAgainstRebuild()
        return device
    }

    /** Checks that [vault] holds nothing of a pairing: no account, no keys, no row of a native table. */
    private fun assertNothingOn(vault: ReadingVault) {
        assertEquals(emptyList(), vault.tokens(), "$vault")
        val tables = listOf(
            "account",
            "nativeStatement",
            "nativeAccountState",
            "nativePeer",
            "nativeKey",
            "nativeBox",
        )
        tables.forEach { assertEquals(0L, vault.driver.count(it), "$vault: $it") }
    }

    private fun reasonOf(step: EnrollmentStep): NativePairingException.Reason? =
        ((step as? EnrollmentStep.Failed)?.cause as? NativePairingException)?.reason

    // ---------------------------------------------------------------------------- end to end

    @Test
    fun failedFinalWriteLeavesEnrolmentUnconfirmed() = recoverTest { relay, scope ->
        val host = firstDevice("H", type = AccountType.Shareable)
        val guest = ReadingVault("G", relay)
        val hostDb = FailedFinalWrite(host, guest)
        val kit = paper(checkNotNull(host.testAccount).draft.secrets.kitCode)
        val run = Recovery(host, guest, relay, scope, kit, helperDb = hostDb)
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
    fun `a guest's kit next to a device of the host restores the guest, who syncs, reads, writes and stops`() =
        recoverTest { relay, scope ->
            val (cast, kits) = kitCast().let { it.cast to it.kits }
            settle(cast.devices)
            val ofFamily = noteRow("Of the family")
            cast.h1.saved(NativeChange.NewItem(ofFamily, cast.family.toString()))
            val fromAnn = noteRow("From Ann")
            cast.a1.saved(NativeChange.NewItem(fromAnn, cast.family.toString()))
            val ofWork = noteRow("Of work")
            cast.h2.saved(NativeChange.NewItem(ofWork, cast.work.toString()))
            settle(cast.devices)

            val checks = PairingChecksCrypto()
            val vault = ReadingVault("N", relay, crypto = checks)
            recover(cast.h1, kits.getValue(cast.ann), relay, scope, vault)
            assertEquals(listOf(1, 1), checks.checksOf(cast.h1, cast.h1.device))
            val n = assertRecoveredAs(vault, cast.a1, cast.h1)
            val all = cast.devices + n
            settle(all)
            assertEquals(1, all.map { it.statementIds() }.toSet().size, "The devices hold other statements.")
            // It reads what Ann reads, and nothing else.
            n.assertHoldsAllOf(cast.h1.factsOf(cast.family))
            n.assertHoldsNothingOf(cast.h1.factsOf(cast.work))
            assertEquals(setOf(cast.family), n.keyCollections())
            assertEquals("Of the family", assertNotNull(n.cipher(ofFamily.cipherId)).data_.name)
            assertEquals("From Ann", assertNotNull(n.cipher(fromAnn.cipherId)).data_.name)
            assertNull(n.cipher(ofWork.cipherId))

            // What it writes reaches the others and counts.
            val written = noteRow("From Ann's new device")
            n.saved(NativeChange.NewItem(written, cast.family.toString()))
            settle(all)
            listOf(cast.h1, cast.h2, cast.a1, cast.a2, cast.b1).forEach { device ->
                assertEquals("From Ann's new device", device.cipher(written.cipherId)?.data_?.name, "$device")
            }
            assertNull(cast.c1.cipher(written.cipherId))

            // Removed by its person from another of her devices, it is removed like any device:
            // no device keeps a room with it, and a session with it is closed at once.
            val removal = runBlocking { cast.a1.removeDevice(n.device) }
            val removalId = assertIs<NativeHostAnswer.Signed>(removal).statements.single()
            settle(cast.devices)
            cast.devices.forEach { assertFalse(n.device in it.kept(), "$it keeps a room with the removed device.") }
            runBlocking {
                val counter = AtomicLong()
                val running = link(cast.h1, n, counter)
                awaitQuiet(counter, running)
                assertEquals(NativeSessionEnd.Closed(CloseWhy.Removed), running.ends[cast.h1.name])
                running.jobs.forEach { it.cancelAndJoin() }
            }
            // Once it holds its own removal, as a mailbox item would hand it, it has stopped: it writes nothing.
            val bytes = checkNotNull(cast.a1.locked { cast.a1.store().statementBytes(removalId) })
            n.locked { database ->
                database.transaction {
                    val store = n.store()
                    store.takeStatement(bytes, n.now)
                    NativeAccountRows(database, store, n.primitives).rebuild(n.now)
                }
            }
            assertTrue(n.locked { n.store().isStopped() }, "The removed device has not stopped.")
            val refused = assertIs<NativeSaveAnswer.Refused>(n.save(NativeChange.NewItem(noteRow("After"))))
            assertEquals(NativeRefusal.Stopped, refused.reason)
        }

    @Test
    fun `a guest's kit next to another guest's device restores the guest, who syncs, reads and writes`() =
        recoverTest { relay, scope ->
            val (cast, kits) = kitCast().let { it.cast to it.kits }
            settle(cast.devices)
            val ofWork = noteRow("Of work")
            cast.h1.saved(NativeChange.NewItem(ofWork, cast.work.toString()))
            settle(cast.devices)
            // Cy's kit, next to Ann's device: Ann reads nothing of what Cy reads.
            assertTrue(cast.a1.locked { cast.a1.store().keepsRecoveryBox(cast.cy) })
            val vault = recover(cast.a1, kits.getValue(cast.cy), relay, scope)
            val n = assertRecoveredAs(vault, cast.c1, cast.a1)
            val all = cast.devices + n
            settle(all)
            assertEquals(1, all.map { it.statementIds() }.toSet().size, "The devices hold other statements.")
            n.assertHoldsAllOf(cast.h1.factsOf(cast.work))
            n.assertHoldsNothingOf(cast.h1.factsOf(cast.family))
            assertEquals("Of work", assertNotNull(n.cipher(ofWork.cipherId)).data_.name)
            val written = noteRow("From Cy's new device")
            n.saved(NativeChange.NewItem(written, cast.work.toString()))
            settle(all)
            listOf(cast.h1, cast.h2, cast.c1).forEach { device ->
                assertEquals("From Cy's new device", device.cipher(written.cipherId)?.data_?.name, "$device")
            }
            listOf(cast.a1, cast.a2, cast.b1).forEach { assertNull(it.cipher(written.cipherId), "$it") }
        }

    @Test
    fun `the host's kit next to a guest's device restores the host, who syncs, reads and writes`() =
        recoverTest { relay, scope ->
            val (cast, kits) = kitCast().let { it.cast to it.kits }
            settle(cast.devices)
            val ofFamily = noteRow("Of the family")
            cast.a1.saved(NativeChange.NewItem(ofFamily, cast.family.toString()))
            val ofWork = noteRow("Of work")
            cast.c1.saved(NativeChange.NewItem(ofWork, cast.work.toString()))
            settle(cast.devices)
            val vault = recover(cast.b1, kits.getValue(cast.host), relay, scope)
            val n = assertRecoveredAs(vault, cast.h1, cast.b1)
            val all = cast.devices + n
            settle(all)
            assertEquals(1, all.map { it.statementIds() }.toSet().size, "The devices hold other statements.")
            n.assertHoldsAllOf(cast.h1.factsOf(cast.family))
            n.assertHoldsAllOf(cast.h1.factsOf(cast.work))
            assertEquals(setOf(cast.family, cast.work), n.keyCollections())
            assertNotNull(n.cipher(ofFamily.cipherId))
            assertNotNull(n.cipher(ofWork.cipherId))
            val written = noteRow("From the host's new device")
            n.saved(NativeChange.NewItem(written, cast.work.toString()))
            settle(all)
            listOf(cast.h1, cast.h2, cast.c1).forEach { device ->
                assertEquals("From the host's new device", device.cipher(written.cipherId)?.data_?.name, "$device")
            }
            listOf(cast.a1, cast.a2, cast.b1).forEach { assertNull(it.cipher(written.cipherId), "$it") }
        }

    // ---------------------------------------------------------------------------- the minimum

    /**
     * Runs a recovery of Ann's kit next to [helper], where the minimum rises on it once the digits
     * show and before its person confirms them, by [host]'s later build: the recovery ends as
     * update required on the helper, and nothing of the account reaches the new device.
     */
    private suspend fun assertTooOldBeforeMessageOne(
        helper: SyncDevice,
        host: SyncDevice,
        kit: ByteArray,
        relay: TestRelay,
        scope: CoroutineScope,
    ) {
        val raise = Bundle(statements = listOf(host.laterBuildSettings(2uL)))
        val vault = ReadingVault("N", relay)
        val run = Recovery(helper, vault, relay, scope, paper(kit))
        scope.personAfter(run.shower) { takeByHand(helper, host, raise) }
        scope.person(run.reader)
        run.read()
        val failed = assertIs<EnrollmentStep.Failed>(run.shower.awaitEnd(), "$helper")
        assertEquals(KeyguardPairingError.UPDATE_REQUIRED, failed.reason, "$helper: $failed")
        assertIs<EnrollmentStep.Failed>(run.reader.awaitEnd(), "$helper")
        // Message 1 did not go: the new device installs nothing.
        assertNothingOn(vault)
    }

    @Test
    fun `the minimum rising on the host's helping device after the code was shown ends the recovery as too old`() =
        recoverTest { relay, scope ->
            val (cast, kits) = kitCast().let { it.cast to it.kits }
            settle(cast.devices)
            assertTooOldBeforeMessageOne(cast.h1, cast.h1, kits.getValue(cast.ann), relay, scope)
        }

    @Test
    fun `the minimum rising on a guest's helping device after the code was shown ends the recovery as too old`() =
        recoverTest { relay, scope ->
            val (cast, kits) = kitCast().let { it.cast to it.kits }
            settle(cast.devices)
            assertTooOldBeforeMessageOne(cast.b1, cast.h1, kits.getValue(cast.ann), relay, scope)
        }

    // ---------------------------------------------------------------------------- refused

    @Test
    fun `a wrong code, a code of another account and a code of a removed person restore nobody, and install nothing`() =
        recoverTest { relay, scope ->
            val (cast, kits) = kitCast().let { it.cast to it.kits }
            settle(cast.devices)
            // Ann's device keeps Ben's box from before the host removed him.
            assertTrue(cast.a1.locked { cast.a1.store().keepsRecoveryBox(cast.ben) })
            cast.h1.hostRemove(RemovalTarget.PersonRemove(cast.ben))
            settle(listOf(cast.h1, cast.h2, cast.a1, cast.a2, cast.c1))
            assertEquals(false, cast.a1.state().people[cast.ben])
            val other = checkNotNull(shareableHost("X").testAccount).draft.secrets.kitCode
            val codes = mapOf(
                "a wrong code" to testNativeCrypto.randomBytes(32),
                "a code of another account" to other,
                "a code of a removed person" to kits.getValue(cast.ben),
            )
            // Ben's box opens under the box key of his kit: its associated data ends with its context.
            val benBox = Id.parseHex(cast.a1.token.account).toByteArray() + cast.ben.toByteArray()
            codes.forEach { (what, code) ->
                val before = cast.a1.statementIds()
                val crypto = OpensRecordingCrypto()
                val vault = ReadingVault("N", relay, crypto = crypto)
                val run = Recovery(cast.a1, vault, relay, scope, paper(code))
                scope.person(run.shower)
                scope.person(run.reader)
                run.read()
                val failed = run.reader.awaitEnd()
                assertEquals(NativePairingException.Reason.KIT_RESTORES_NOBODY, reasonOf(failed), what)
                assertIs<EnrollmentStep.Failed>(run.shower.awaitEnd(), what)
                assertNothingOn(vault)
                assertEquals(before, cast.a1.statementIds(), what)
                // No more than that: the same failure for each.
                assertEquals("native_pairing_kit_restores_nobody", (failed as EnrollmentStep.Failed).cause?.message)
                // The helper handed the removed person's box, and it opened on N: the person
                // being removed is what restores nobody, not a box held back.
                val opened = crypto.opened.any { it.endsWith(benBox) }
                assertEquals(what == "a code of a removed person", opened, what)
            }
        }

    @Test
    fun `a mistyped kit's code is refused before anything else`() = recoverTest { relay, scope ->
        val host = firstDevice("H", type = AccountType.Shareable)
        val good = paper(checkNotNull(host.testAccount).draft.secrets.kitCode)
        // One character changed, and something that is no code at all.
        val changed = good.copyOf().also { it[5] = if (it[5] == 'A') 'B' else 'A' }
        listOf(changed, "not a recovery code".toCharArray()).forEach { typed ->
            val vault = ReadingVault("N", relay)
            val password = ScriptedPassword(PASSWORD_B)
            val reader = vault.pairings.recover(typed, "P", password.prompt, scope)
            reader.scanCode()
            assertEquals(NativePairingException.Reason.KIT_MISTYPED, reasonOf(reader.awaitEnd()))
            assertEquals(0, password.asked.get())
            assertEquals(0, vault.network.opened.get())
            assertNothingOn(vault)
        }
    }

    @Test
    fun `a private account shows no recovery code`() = recoverTest { relay, scope ->
        val private = showingDevice("P")
        val network = PairingNetwork(relay)
        val shower = testPairings(private.manager, private.clock, private.sessions, relay, network = network)
            .showRecovery(private.accountId, "N", scope)
            .also { it.showCode() }
        assertEquals(NativePairingException.Reason.NOT_SHAREABLE, reasonOf(shower.awaitEnd()))
        assertEquals(0, network.opened.get())
    }

    @Test
    fun `a code of another purpose is refused before the handshake, and the other pairings refuse a recovery code`() =
        recoverTest { relay, scope ->
            val host = firstDevice("H", type = AccountType.Shareable)
            val kit = paper(checkNotNull(host.testAccount).draft.secrets.kitCode)
            val asked = ScriptedPassword(PASSWORD_B)
            // A code to add an account, and an invitation, read by the way in that recovers.
            val own = showingDevice("A")
            val add = testPairings(own.manager, own.clock, own.sessions, relay)
                .show(own.accountId, "B", ScriptedPassword(PASSWORD_A).prompt, scope)
                .also { it.showCode() }
            val invite = testPairings(host.manager, host.clock, host.sessions, relay)
                .invite(host.accountId, "Ann", "G", ScriptedPassword(PASSWORD_A).prompt, scope)
                .also { it.showCode() }
            val recovery = testPairings(host.manager, host.clock, host.sessions, relay)
                .showRecovery(host.accountId, "N", scope)
                .also { it.showCode() }
            val vaults = mutableListOf<ReadingVault>()
            listOf(add.awaitCode(), invite.awaitCode()).forEach { code ->
                val vault = ReadingVault("N", relay).also { vaults += it }
                val reader = vault.pairings.recover(kit, "P", asked.prompt, scope)
                reader.scanCode()
                reader.submitCode(code)
                assertEquals(KeyguardPairingError.WRONG_KIND, assertIs<EnrollmentStep.Failed>(reader.awaitEnd()).reason)
            }
            // A recovery code, read by the ways in of flows 1 and 2, and by the generic one with no kit.
            val recoveryCode = recovery.awaitCode()
            listOf(PairingPurpose.AddDevice, PairingPurpose.Invite, PairingPurpose.Recover).forEach { purpose ->
                val vault = ReadingVault("O", relay).also { vaults += it }
                val reader = vault.pairings.read(purpose, "P", asked.prompt, scope)
                reader.scanCode()
                reader.submitCode(recoveryCode)
                assertEquals(
                    KeyguardPairingError.WRONG_KIND,
                    assertIs<EnrollmentStep.Failed>(reader.awaitEnd()).reason,
                    "$purpose",
                )
            }
            assertEquals(0, asked.asked.get(), "The password was asked for.")
            vaults.forEach { vault ->
                assertEquals(0, vault.network.opened.get(), "$vault reached the relay.")
                assertNothingOn(vault)
            }
            listOf(add, invite).forEach { it.cancel() }
            // The recovery code is still good for the way in it was made for.
            val vault = ReadingVault("N", relay)
            val reader = vault.pairings.recover(kit, "P", ScriptedPassword(PASSWORD_B).prompt, scope)
            scope.person(recovery)
            scope.person(reader)
            reader.scanCode()
            withTimeout(PAIRING_TIMEOUT) { reader.step.first { it == EnrollmentStep.Scanning } }
            reader.submitCode(recoveryCode)
            assertIs<EnrollmentStep.Done>(reader.awaitEnd())
            assertIs<EnrollmentStep.Done>(recovery.awaitEnd())
        }

    @Test
    fun `a device that holds the account already is refused before the handshake`() = recoverTest { relay, scope ->
        val host = firstDevice("H", type = AccountType.Shareable)
        val kit = checkNotNull(host.testAccount).draft.secrets.kitCode
        val vault = recover(host, kit, relay, scope)
        val opened = vault.network.opened.get()
        val password = ScriptedPassword(PASSWORD_B)
        val run = Recovery(host, vault, relay, scope, paper(kit), passwordN = password)
        run.read()
        assertEquals(NativePairingException.Reason.HELD, reasonOf(run.reader.awaitEnd()))
        run.shower.cancel()
        assertEquals(0, password.asked.get())
        assertEquals(opened, vault.network.opened.get())
        assertEquals(1, vault.tokens().size)
    }

    // ---------------------------------------------------------------------------- secrets

    @Test
    fun `the recovered secrets reach no table before the install, and after it the seed only wrapped`() =
        recoverTest { relay, scope ->
            val host = firstDevice("H", type = AccountType.Shareable)
            val secrets = checkNotNull(host.testAccount).draft.secrets
            val kit = secrets.kitCode.copyOf()
            val all = listOf(secrets.personSigningSeed, secrets.sealingSecret, kit)
            // At each point, how many of them a table holds, as bytes or as Base64 in text.
            val found = java.util.concurrent.ConcurrentHashMap<String, Int>()
            lateinit var vault: ReadingVault
            vault = ReadingVault("N", relay, onOpen = {
                found["before the handshake"] = all.count { vault.driver.holds(it) }
            })
            val run = Recovery(host, vault, relay, scope, paper(kit))
            scope.person(run.shower)
            scope.launch {
                run.reader.step.filterIsInstance<EnrollmentStep.Verify>().first()
                found["at the digits"] = all.count { vault.driver.holds(it) }
                run.reader.approve()
            }
            run.read()
            assertIs<EnrollmentStep.Done>(run.reader.awaitEnd())
            assertIs<EnrollmentStep.Done>(run.shower.awaitEnd())
            assertEquals(mapOf("before the handshake" to 0, "at the digits" to 0), found.toMap())
            // Installed: the seed only wrapped, the kit's code nowhere; the sealing secret is the
            // token's, as every device of a person keeps it.
            assertFalse(vault.driver.holds(secrets.personSigningSeed))
            assertFalse(vault.driver.holds(kit))
            assertContentEquals(secrets.sealingSecret, Base64.decode(vault.tokens().single().sealingSecret))
        }

    @Test
    fun `a recovery that fails at each step leaves nothing of the secrets on the new device`() =
        recoverTest { relay, scope ->
            val host = firstDevice("H", type = AccountType.Shareable)
            val secrets = checkNotNull(host.testAccount).draft.secrets
            val kit = secrets.kitCode.copyOf()
            val code = String(paper(kit))
            val all = listOf(secrets.personSigningSeed, secrets.sealingSecret, kit)

            /** Runs one recovery of [kitCode] that [breaks]; N's last step, N, and a copy of the kit's code. */
            suspend fun failing(
                kitCode: ByteArray,
                password: ScriptedPassword = ScriptedPassword(PASSWORD_B),
                breaks: suspend (Recovery) -> Unit,
            ): Triple<EnrollmentStep, ReadingVault, ByteArray> {
                val vault = ReadingVault("N", relay)
                val used = kitCode.copyOf()
                val run = Recovery(host, vault, relay, scope, paper(kitCode), passwordN = password)
                breaks(run)
                run.read()
                val end = run.reader.awaitEnd()
                run.shower.cancel()
                return Triple(end, vault, used)
            }

            val ends = listOf(
                // N's person says the digits differ; P's does.
                failing(kit) { run ->
                    scope.person(run.shower)
                    scope.person(run.reader, confirm = false)
                },
                failing(kit) { run ->
                    scope.person(run.shower, confirm = false)
                    scope.person(run.reader)
                },
                // N's pairing is cancelled at the digits.
                failing(kit) { run ->
                    scope.person(run.shower)
                    scope.launch {
                        run.reader.step.filterIsInstance<EnrollmentStep.Verify>().first()
                        run.reader.cancel()
                    }
                },
                // No password.
                failing(kit, ScriptedPassword(null)) { },
                // A code that restores nobody here: the box is opened by none.
                failing(testNativeCrypto.randomBytes(32)) { run ->
                    scope.person(run.shower)
                    scope.person(run.reader)
                },
            )
            ends.forEachIndexed { index, (end, vault, used) ->
                assertIs<EnrollmentStep.Failed>(end, "$index")
                assertNothingOn(vault)
                // The secrets of the person, the fixture's kit, and the kit this case typed.
                val usedCode = String(paper(used))
                (all + used).forEach { secret ->
                    assertFalse(vault.driver.holds(secret), "$index: a secret is in a table.")
                    val rendered = "$end ${(end as EnrollmentStep.Failed).cause} ${end.cause?.message}".lowercase()
                    assertFalse(secret.toHexString() in rendered, "$index: a failure names a secret.")
                    assertFalse(code.lowercase() in rendered, "$index: a failure names the kit.")
                    assertFalse(usedCode.lowercase() in rendered, "$index: a failure names the kit typed.")
                }
            }
        }

    // ---------------------------------------------------------------------------- the helper's store

    @Test
    fun `the deviceAdd the helper stores closes a session that has frames waiting`() = recoverTest { relay, scope ->
        val host = firstDevice("H", type = AccountType.Shareable)
        val family = host.hostCreate("Family")
        val other = pairDevice(host, "H2")
        val counter = AtomicLong()
        val link = MemoryLink(counter = counter)
        val held = HeldWriteStream(link.a)
        val running = RunningLink(host, other, link)
        running.jobs += scope.launch { running.ends[host.name] = host.sessions.run(host.accountId, other.device, held) }
        running.jobs += scope.launch {
            running.ends[other.name] = other.sessions.run(other.accountId, host.device, link.b)
        }
        try {
            awaitQuiet(counter, running)
            held.hold()
            host.saved(NativeChange.NewItem(noteRow("Held in the write"), family.toString()))
            withTimeout(PAIRING_TIMEOUT) { held.held.first { it > 0 } }
            val before = link.a.written.get()
            val vault = recover(host, checkNotNull(host.testAccount).draft.secrets.kitCode, relay, scope)
            // The store of N's deviceAdd closed the session, and nothing of it went after.
            withTimeout(PAIRING_TIMEOUT) { running.jobs.first().join() }
            assertEquals(NativeSessionEnd.Restated, running.ends[host.name])
            assertEquals(before, link.a.written.get())
            held.release()
            awaitQuiet(counter)
            assertEquals(before, link.a.written.get(), "The helper wrote to the stream after the deviceAdd was stored.")
            assertTrue(Id.parseHex(checkNotNull(vault.tokens().single().device)) in host.statementIds())
        } finally {
            held.release()
            running.jobs.forEach { it.cancel() }
        }
    }

    @Test
    fun `a removal of the account on the helper while the pairing runs ends it, and nothing goes to the new device`() =
        recoverTest { relay, scope ->
            val host = firstDevice("H", type = AccountType.Shareable)
            val kit = checkNotNull(host.testAccount).draft.secrets.kitCode
            val holds = AtomicInteger()
            lateinit var run: Recovery
            var removal: Deferred<EnrollmentStep>? = null
            // The helper's pairing holds the lock to read before the code, to read what it holds,
            // then to register the writer of message 1. As that hold returns, the account is
            // removed, from a coroutine of its own as the account's screen removes it, and the
            // pairing goes on only once the removal's transaction took the row away: the
            // removal then waits for the pairing, which never gets to write. What the pairing
            // shows as the removal returns is kept.
            val helperDb = object : VaultDatabaseManager by host.manager {
                override fun <T> mutate(
                    tag: String,
                    block: suspend (Database) -> T,
                ) = ioEffect {
                    val result = host.manager.mutate(tag, block).bind()
                    if (tag == NativePairingParts.TAG && holds.incrementAndGet() == 3) {
                        removal = scope.async {
                            removeAccountUseCase(host.manager, host.sessions)(setOf(AccountId(host.accountId))).bind()
                            run.shower.step.value
                        }
                        while (host.database.accountQueries.get().executeAsList().isNotEmpty()) delay(5)
                    }
                    result
                }
            }
            val vault = ReadingVault("N", relay)
            run = Recovery(host, vault, relay, scope, paper(kit), helperDb = helperDb)
            scope.person(run.shower)
            scope.person(run.reader)
            run.read()
            assertEquals(NativePairingException.Reason.STOPPED, reasonOf(run.shower.awaitEnd()))
            assertIs<EnrollmentStep.Failed>(run.reader.awaitEnd())
            val over = withTimeout(PAIRING_TIMEOUT) { checkNotNull(removal).await() }
            assertEquals(NativePairingException.Reason.STOPPED, reasonOf(over), "The removal returned first.")
            assertNothingOn(vault)
            assertEquals(emptyList(), host.database.accountQueries.get().executeAsList())
        }

    @Test
    fun `message 2 not written still ends with the account added, and says the helper may not know of it`() =
        recoverTest { relay, scope ->
            val host = firstDevice("H", type = AccountType.Shareable)
            val before = host.statementIds()
            lateinit var vault: ReadingVault
            // Once the install committed, the network goes away: message 2 does not go out.
            vault = ReadingVault("N", relay, afterMutate = {
                if (vault.tokens().isNotEmpty()) vault.network.closeAll()
            })
            val run = Recovery(host, vault, relay, scope, paper(checkNotNull(host.testAccount).draft.secrets.kitCode))
            scope.person(run.shower)
            scope.person(run.reader)
            run.read()
            val done = assertIs<EnrollmentStep.Done>(run.reader.awaitEnd())
            assertEquals(KeyguardPairingNotice.UNHEARD, done.notice)
            assertIs<EnrollmentStep.Failed>(run.shower.awaitEnd())
            val device = vault.device()
            assertTrue(device.device in device.statementIds())
            assertEquals(before, host.statementIds())
            device.checkAgainstRebuild()
        }

    @Test
    fun cancelBeforeInstallSurvivesReopen() = recoverTest { relay, scope ->
        val dir = createTempDirectory("cancel-recovery").toFile()
        val file = File(dir, "vault.db")
        val host = shareableHost()
        val before = host.statementIds()
        try {
            encryptedHistoryDriver(file).use { driver ->
                Database.Schema.create(driver)
                val vault = ReadingVault("N", relay, driver = driver)
                val kit = paper(checkNotNull(host.testAccount).draft.secrets.kitCode)
                val run = Recovery(host, vault, relay, scope, kit)
                scope.person(run.shower)
                run.read()
                withTimeout(PAIRING_TIMEOUT) { run.reader.step.filterIsInstance<EnrollmentStep.Verify>().first() }
                run.reader.cancel()
                assertIs<EnrollmentStep.Failed>(run.reader.awaitEnd())
                run.shower.cancel()
                assertNothingOn(vault)
            }
            encryptedHistoryDriver(file).use { driver -> assertNothingOn(ReadingVault("N", relay, driver = driver)) }
            assertTrue(before == host.statementIds())
        } finally {
            dir.deleteRecursively()
            host.driver.close()
            host.blobRoot.toFile().deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------------- after the install

    /**
     * A recovery of the host's kit next to [host], where [end] runs on N right after the
     * install's transaction committed, before message 2 goes, in N's pairing: it ends as
     * installed, with the notice that the helper may not know of N, and the account stays.
     */
    private suspend fun endedAfterInstall(
        relay: TestRelay,
        scope: CoroutineScope,
        end: (Recovery, CoroutineScope) -> Unit,
    ) {
        val host = firstDevice("H", type = AccountType.Shareable)
        val before = host.statementIds()
        val dir = createTempDirectory("committed-recovery").toFile()
        val file = File(dir, "vault.db")
        val driver = encryptedHistoryDriver(file).also { Database.Schema.create(it) }
        val readerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        lateinit var run: Recovery
        lateinit var vault: ReadingVault
        var ended = false
        vault = ReadingVault("N", relay, driver = driver, afterMutate = {
            if (!ended && vault.tokens().isNotEmpty()) {
                ended = true
                end(run, readerScope)
            }
        })
        val kit = paper(checkNotNull(host.testAccount).draft.secrets.kitCode)
        run = Recovery(host, vault, relay, scope, kit, readerScope = readerScope)
        try {
            scope.person(run.shower)
            scope.person(run.reader)
            run.read()
            val done = assertIs<EnrollmentStep.Done>(run.reader.awaitEnd())
            assertEquals(KeyguardPairingNotice.UNHEARD, done.notice)
            assertTrue(ended)
            val installed = vault.tokens().single().device
            driver.close()
            encryptedHistoryDriver(file).use { reopened ->
                val device = ReadingVault("N", relay, driver = reopened).device()
                try {
                    assertTrue(installed == device.token.device)
                    assertTrue(device.state().devices[device.device]?.active == true)
                    device.checkAgainstRebuild()
                } finally {
                    device.blobRoot.toFile().deleteRecursively()
                }
            }
            assertTrue(before == host.statementIds())
        } finally {
            run.shower.cancel()
            readerScope.cancel()
            driver.close()
            dir.deleteRecursively()
            host.driver.close()
            host.blobRoot.toFile().deleteRecursively()
        }
    }

    @Test
    fun `a cancel after the install ends the recovery as installed, with the notice, and the account stays`() =
        recoverTest { relay, scope ->
            endedAfterInstall(relay, scope) { run, _ -> run.reader.cancel() }
        }

    @Test
    fun `a scope cancelled after the install ends the recovery as installed, with the notice, and the account stays`() =
        recoverTest { relay, scope ->
            endedAfterInstall(relay, scope) { _, readerScope -> readerScope.cancel() }
        }

    // ---------------------------------------------------------------------------- the helper removed

    /** What is removed of the helper, taken on its device. */
    private enum class Gone { Account, Device, Person }

    /** A host, and a guest's device that helps, whose removals [remove] takes; the guest's [kit]. */
    private class Helping(
        val host: SyncDevice,
        val helper: SyncDevice,
        val kit: ByteArray,
    )

    private fun helping(): Helping {
        val host = shareableHost("H")
        var kit: ByteArray? = null
        val helper = inviteGuest(host, "Ann", kit = { kit = it })
        return Helping(host, helper, checkNotNull(kit))
    }

    /**
     * Removes [gone] of the helper, as it comes to its device: the account from its vault, as
     * the account's screen removes it; the host's `deviceCut` of its device, or `personRemove` of
     * its person, taken on it as its sessions take a statement. Returns once the removal did.
     */
    private suspend fun Helping.remove(gone: Gone) {
        when (gone) {
            Gone.Account ->
                removeAccountUseCase(helper.manager, helper.sessions)(setOf(AccountId(helper.accountId))).bind()

            Gone.Device -> helper.takeFrom(host, host.hostRemoveNow(RemovalTarget.DeviceCut(helper.device)))

            Gone.Person -> helper.takeFrom(host, host.hostRemoveNow(RemovalTarget.PersonRemove(helper.person)))
        }
    }

    /** [this] takes the statement [id] of [other], as its sessions take one that arrives. */
    private suspend fun SyncDevice.takeFrom(
        other: SyncDevice,
        id: Id,
    ) {
        val bytes = checkNotNull(other.locked { other.store().statementBytes(id) })
        sessions.takingRemovals { removals ->
            manager.mutate("take") { database ->
                database.transaction {
                    val store = store()
                    store.takeStatement(bytes, now)
                    NativeAccountRows(database, store, primitives).rebuild(now)
                    removals.statementsTaken(database, store(), now)
                }
            }.bind()
        }
        assertTrue(locked { store().isStopped() }, "$this has not stopped.")
    }

    @Test
    fun `a removal of the helper's account, device or person while it shows its code returns once it is over`() =
        recoverTest { relay, scope ->
            Gone.entries.forEach { gone ->
                val helping = helping()
                val helper = helping.helper
                val shower = testPairings(
                    helper.manager,
                    helper.clock,
                    helper.sessions,
                    relay,
                    sessions = helper.sessions,
                ).showRecovery(helper.accountId, "N", scope).also { it.showCode() }
                shower.awaitCode()
                helping.remove(gone)
                // Over, and ended by the removal, by the time the removal returned.
                val over = shower.step.value
                assertEquals(NativePairingException.Reason.STOPPED, reasonOf(over), "$gone: $over")
            }
        }

    @Test
    fun `a removal of the helper's account, device or person after message 1 went returns once it is over`() =
        recoverTest { relay, scope ->
            Gone.entries.forEach { gone ->
                val helping = helping()
                val kit = paper(helping.kit)
                lateinit var run: Recovery
                lateinit var vault: ReadingVault
                var over: EnrollmentStep? = null
                // N installs once message 1 arrived whole, before it sends message 2: the helper
                // waits for it then, and is removed.
                vault = ReadingVault("N", relay, afterMutate = {
                    if (over == null && vault.tokens().isNotEmpty()) {
                        helping.remove(gone)
                        over = run.shower.step.value
                    }
                })
                run = Recovery(helping.helper, vault, relay, scope, kit)
                scope.person(run.shower)
                scope.person(run.reader)
                run.read()
                assertIs<EnrollmentStep.Done>(run.reader.awaitEnd(), "$gone")
                assertEquals(NativePairingException.Reason.STOPPED, reasonOf(checkNotNull(over)), "$gone: $over")
            }
        }

    // ---------------------------------------------------------------------------- the typed kit

    /** The parts of a pairing of [vault], as its launcher makes them. */
    private fun partsOf(vault: ReadingVault): NativePairingParts {
        val cryptoGenerator = NativeCryptoGenerator()
        return NativePairingParts(
            db = vault.manager,
            crypto = testNativeCrypto,
            enrolment = testEnrolment,
            wrapping = testWrapping,
            changed = { },
            network = vault.network,
            unlocked = Job(),
            transportFactory = KeyguardTransportFactory.RelayOnly,
            cryptoGenerator = cryptoGenerator,
            cipherEncryptor = NativeCipherEncryptor(cryptoGenerator, Base64ServiceImpl()),
            clock = vault.clock,
            sessions = NativeSessions(vault.manager, testNativeCrypto, vault.clock),
            cleanup = pairingCleanup(vault.manager),
            getPurchased = pairingPurchase,
            getAccounts = pairingAccounts,
            getAppLinkThisDevice = pairingDevice,
            timings = TEST_PAIRING_TIMINGS,
        )
    }

    @Test
    fun `the typed kit's bytes are wiped once the pairing's job is over, one that never started too`() =
        recoverTest { relay, _ ->
            val parts = partsOf(ReadingVault("N", relay))
            val password = ScriptedPassword(PASSWORD_B)
            fun reader(
                scope: CoroutineScope,
                kit: ByteArray,
            ) = NativeReaderPairing(
                parts = parts,
                scope = scope,
                purpose = PairingPurpose.Recover,
                peerLabel = "P",
                password = password.prompt,
                kit = NativeKitRead.Code(kit),
            )

            fun ByteArray.wiped() = all { it == 0.toByte() }
            // Made in a scope cancelled already.
            val first = testNativeCrypto.randomBytes(32)
            reader(CoroutineScope(Job().apply { cancel() }), first)
            assertTrue(first.wiped(), "made in a cancelled scope")
            // Made, kept while it may still run, then its scope cancelled before it started.
            val second = testNativeCrypto.randomBytes(32)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            reader(scope, second)
            assertFalse(second.wiped(), "wiped before the pairing could run")
            scope.cancel()
            eventually { second.wiped() }
            // Made, then cancelled by its person before it started.
            val third = testNativeCrypto.randomBytes(32)
            val other = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            reader(other, third).cancel()
            eventually { third.wiped() }
            other.cancel()
            assertEquals(0, password.asked.get())
        }
}

/** The crypto of the tests, which keeps the associated data of each AEAD that opened. */
private class OpensRecordingCrypto : NativeAccountCrypto by testNativeCrypto {
    val opened: MutableList<ByteArray> = java.util.Collections.synchronizedList(mutableListOf())

    override fun xChaCha20Poly1305Open(
        key: ByteArray,
        nonce: ByteArray,
        associatedData: ByteArray,
        ciphertext: ByteArray,
    ): ByteArray? = testNativeCrypto.xChaCha20Poly1305Open(key, nonce, associatedData, ciphertext)
        ?.also { opened += associatedData.copyOf() }
}

/** `true` where [this] ends with [suffix]. */
private fun ByteArray.endsWith(suffix: ByteArray): Boolean =
    size >= suffix.size && copyOfRange(size - suffix.size, size).contentEquals(suffix)
