package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.Recovery
import com.artemchep.keyguard.feature.nativeaccount.codec.RecoveryBoxObject
import com.artemchep.keyguard.feature.nativeaccount.codec.RecoveryKit
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.provider.keyguard.session.SerializedTestDatabaseManager
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeAccountRewrapper
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeKeyWrapping
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeKitShowAnswer
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeWaitingKit
import com.artemchep.keyguard.provider.nativeaccount.keys.NoNativeHardwareKey
import com.artemchep.keyguard.provider.nativeaccount.pairing.PASSWORD_A
import com.artemchep.keyguard.provider.nativeaccount.pairing.holds
import com.artemchep.keyguard.provider.nativeaccount.pairing.showingDevice
import com.artemchep.keyguard.provider.nativeaccount.pairing.statementIds
import com.artemchep.keyguard.provider.nativeaccount.sync.laterBuildSettings
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val PASSWORD = "the app password"

/**
 * The code of a recovery kit while it waits on the device that drew it: whether it waits, shown
 * with the app password as it is written on paper, and done with, after which nothing shows it
 * again.
 */
class NativeWaitingKitTest {
    private val wrapping = NativeKeyWrapping(NoNativeHardwareKey())

    private class Waiting(
        val account: NativeTestAccount,
        wrapping: NativeKeyWrapping,
    ) {
        val manager = SerializedTestDatabaseManager(account.database)
        val kits = NativeWaitingKit(manager, testNativeCrypto, wrapping, KIT_CLOCK)
    }

    private fun waiting(type: AccountType = AccountType.Shareable) =
        Waiting(newTestNativeAccount(password = PASSWORD, type = type), wrapping)

    /** The account's own recovery box, as the device keeps it. */
    private fun NativeTestAccount.box(): RecoveryBoxObject {
        val store = com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore(database, token, primitives)
        val bytes = checkNotNull(store.recoveryBoxBytes(account))
        return assertIs<Read.Ok<RecoveryBoxObject>>(RecoveryKit(primitives).readBox(bytes)).value
    }

    @Test
    fun `the code shown is the code the account's box opens under, and a wrong password shows nothing`() = runBlocking {
        listOf(AccountType.Shareable, AccountType.Private).forEach { type ->
            val run = waiting(type)
            val accountId = run.account.token.id
            assertTrue(run.kits.waits(accountId).first(), "$type")
            assertEquals(NativeKitShowAnswer.WrongPassword, run.kits.show(accountId, "not it"))
            val shown = assertIs<NativeKitShowAnswer.Shown>(run.kits.show(accountId, PASSWORD))
            // As the format writes it: 56 characters of base32, in groups of four.
            assertTrue(Regex("[A-Z2-7]{4}(-[A-Z2-7]{4}){13}").matches(String(shown.paper)), "$type")
            assertFalse(String(shown.paper) in shown.toString())
            val kit = RecoveryKit(run.account.primitives)
            val code = checkNotNull(kit.codeOf(shown.paper))
            assertContentEquals(run.account.draft.secrets.kitCode, code)
            // The box the device keeps opens under it, to the person's secrets.
            val genesis = assertIs<Read.Ok<com.artemchep.keyguard.feature.nativeaccount.codec.StatementObject>>(
                Statements(run.account.primitives).read(run.account.draft.account.genesis.bytes),
            ).value
            val recovered = assertIs<Recovery.Recovered>(kit.recover(code, run.account.box(), genesis))
            assertContentEquals(run.account.draft.secrets.personSigningSeed, recovered.secrets.signingSeed)
            assertContentEquals(run.account.draft.secrets.sealingSecret, recovered.secrets.sealingSecret)
            // Showing does not use it up.
            assertTrue(run.kits.waits(accountId).first())
            assertIs<NativeKitShowAnswer.Shown>(run.kits.show(accountId, PASSWORD))
        }
    }

    @Test
    fun `after done nothing waits and nothing can be shown, and the query follows the change`() = runBlocking {
        val run = waiting()
        val accountId = run.account.token.id
        // A screen's query, collecting from before the change.
        val seen = java.util.Collections.synchronizedList(mutableListOf<Boolean>())
        val collecting = launch(Dispatchers.Default) { run.kits.waits(accountId).collect { seen += it } }
        withTimeout(30.seconds) { while (seen.isEmpty()) delay(10) }
        assertTrue(run.kits.done(accountId, saved = false))
        withTimeout(30.seconds) { while (seen.size < 2) delay(10) }
        collecting.cancel()
        assertEquals(listOf(true, false), seen.toList())
        assertFalse(run.kits.waits(accountId).first())
        assertEquals(NativeKitShowAnswer.NoneWaits, run.kits.show(accountId, PASSWORD))
        assertFalse(run.kits.done(accountId, saved = true))
        // Nothing of it is left in the database: not its wrapping, not the code.
        assertEquals(
            null,
            run.account.database.accountQueries.getByAccountId(accountId).executeAsOne().data_
                .let { it as com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken }.kitCode,
        )
        assertFalse(run.account.driver.holds(run.account.draft.secrets.kitCode))
        // The signing seed still opens: done touches the kit's code only.
        val token = run.account.database.accountQueries.getByAccountId(accountId).executeAsOne().data_
            as com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
        checkNotNull(wrapping.openSigningSeed(token, PASSWORD)).close()
    }

    @Test
    fun `a change of the app password leaves the waiting code showable under the new one`() = runBlocking {
        val run = waiting()
        val accountId = run.account.token.id
        val rewrapper = NativeAccountRewrapper(wrapping)
        val prepared = rewrapper.prepare(run.manager, PASSWORD, "the new one")
        rewrapper.stage(run.manager, prepared, "first", "second")
        rewrapper.resolve(run.manager) { "second" }
        assertEquals(NativeKitShowAnswer.WrongPassword, run.kits.show(accountId, PASSWORD))
        val shown = assertIs<NativeKitShowAnswer.Shown>(run.kits.show(accountId, "the new one"))
        val code = checkNotNull(RecoveryKit(run.account.primitives).codeOf(shown.paper))
        assertContentEquals(run.account.draft.secrets.kitCode, code)
    }

    @Test
    fun `a show overtaken by done between its opening and its answer hands out nothing`() = runBlocking {
        val run = waiting()
        val accountId = run.account.token.id
        val holds = AtomicInteger()
        // The second hold of the lock of a show comes after the code was opened, outside the
        // lock: the person lets the code go right before it.
        val overtaken = object : VaultDatabaseManager by run.manager {
            override fun <T> mutate(
                tag: String,
                block: suspend (Database) -> T,
            ): IO<T> = ioEffect {
                if (holds.incrementAndGet() == 2) assertTrue(run.kits.done(accountId, saved = true))
                run.manager.mutate(tag, block).bind()
            }
        }
        val kits = NativeWaitingKit(overtaken, testNativeCrypto, wrapping, KIT_CLOCK)
        assertEquals(NativeKitShowAnswer.NoneWaits, kits.show(accountId, PASSWORD))
        assertTrue(holds.get() >= 2, "The show did not hold the lock again after it opened the code.")
    }

    @Test
    fun `below the minimum a kit's code that waits is still shown and let go, and nothing is signed`() = runBlocking {
        val a = showingDevice(type = AccountType.Shareable)
        takeByHand(a, a, Bundle(statements = listOf(a.laterBuildSettings(2uL))))
        assertTrue(a.locked { a.store().isBelowMinimum() })
        val statements = a.statementIds()
        val kits = NativeWaitingKit(a.manager, testNativeCrypto, wrapping, KIT_CLOCK)
        assertTrue(kits.waits(a.accountId).first())
        assertIs<NativeKitShowAnswer.Shown>(kits.show(a.accountId, PASSWORD_A))
        assertTrue(kits.done(a.accountId, saved = true))
        assertFalse(kits.waits(a.accountId).first())
        assertEquals(statements, a.statementIds(), "Something was signed below the minimum.")
    }

    @Test
    fun `an account that is not there shows nothing and waits for nothing`() = runBlocking {
        val run = waiting()
        assertFalse(run.kits.waits("no such account").first())
        assertEquals(NativeKitShowAnswer.NoAccount, run.kits.show("no such account", PASSWORD))
        assertFalse(run.kits.done("no such account", saved = true))
    }

    @Test
    fun `a code saved is kept as when, one discarded as none, and a second done changes nothing`() = runBlocking {
        fun Waiting.stored() = account.database.accountQueries.getByAccountId(account.token.id).executeAsOne()
            .data_ as com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken

        val saved = waiting()
        assertEquals(null, saved.stored().kitSavedAt)
        assertTrue(saved.kits.done(saved.account.token.id, saved = true))
        assertEquals(null, saved.stored().kitCode)
        assertEquals(KIT_SAVED_AT, saved.stored().kitSavedAt)
        // Nothing waits any more: a discard afterwards does not undo it.
        assertFalse(saved.kits.done(saved.account.token.id, saved = false))
        assertEquals(KIT_SAVED_AT, saved.stored().kitSavedAt)

        val discarded = waiting()
        assertTrue(discarded.kits.done(discarded.account.token.id, saved = false))
        assertEquals(null, discarded.stored().kitCode)
        assertEquals(null, discarded.stored().kitSavedAt)
    }

    private companion object {
        val KIT_SAVED_AT: Instant = Instant.fromEpochMilliseconds(1_790_000_000_000L)

        /** The clock of the kits: always the same moment. */
        val KIT_CLOCK = object : Clock {
            override fun now(): Instant = KIT_SAVED_AT
        }
    }
}
