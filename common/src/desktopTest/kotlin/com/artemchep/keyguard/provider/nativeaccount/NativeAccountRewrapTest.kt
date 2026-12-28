package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.provider.bitwarden.sync.v2.createUploadTestDatabase
import com.artemchep.keyguard.provider.keyguard.session.SerializedTestDatabaseManager
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostStatements
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeAccountRewrapper
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeKeyWrapping
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeKitShowAnswer
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeWaitingKit
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeWrapPurpose
import com.artemchep.keyguard.provider.nativeaccount.keys.NoNativeHardwareKey
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessions
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * A change of the app password wraps the native accounts' signing seeds and waiting kit codes
 * again around the fingerprint write.
 */
class NativeAccountRewrapTest {
    private val account = newTestNativeAccount(password = "old")
    private val manager = SerializedTestDatabaseManager(account.database)
    private val wrapping = NativeKeyWrapping(NoNativeHardwareKey())
    private val rewrapper = NativeAccountRewrapper(wrapping)

    @Test
    fun `password changes leave unsupported and unmarked native accounts untouched`() = runBlocking {
        val original = token()
        for (format in listOf(null, 2uL)) {
            val unsupported = original.copy(format = format)
            account.database.accountQueries.insert(accountId = original.id, data = unsupported)
            val prepared = rewrapper.prepare(manager, "old", "new")
            assertEquals(emptyList(), prepared.rewraps)
            assertEquals(emptyList(), prepared.stale)
            rewrapper.stage(manager, prepared, "first", "second")
            rewrapper.resolve(manager) { error("No supported accounts have a pending password change") }
            assertEquals(unsupported, token())
        }
    }

    @Test
    fun `the seed opens with the new password and not the old, and a purge works after`() = runBlocking {
        val row = noteRow("Note")
        account.add(row)
        val prepared = rewrapper.prepare(manager, "old", "new")
        assertEquals(emptyList(), prepared.stale)
        assertEquals(listOf(account.accountId), prepared.rewraps.map { it.before.id })
        rewrapper.stage(manager, prepared, "first", "second")
        rewrapper.resolve(manager) { "second" }

        val token = token()
        assertNotNull(wrapping.openSigningSeed(token, "new")).use { opened ->
            assertEquals(account.draft.secrets.personSigningSeed.toList(), opened.secret.toList())
        }
        assertNull(wrapping.openSigningSeed(token, "old"))
        val kit = wrapping.open(
            account = account.account,
            person = account.account,
            purpose = NativeWrapPurpose.KitCode,
            password = "new",
            wrapped = checkNotNull(token.kitCode),
        )
        assertNotNull(kit).use { assertEquals(account.draft.secrets.kitCode.toList(), it.secret.toList()) }

        val host = host(manager)
        val read = listOf(account.read(row.cipherId))
        assertEquals(NativeHostAnswer.WrongPassword, host.purge(account.accountId, read, "old").bind())
        assertIs<NativeHostAnswer.Signed>(host.purge(account.accountId, read, "new").bind())
        account.checkAgainstRebuild(account.now)
        assertNull(account.cipher(row.cipherId))
    }

    @Test
    fun `stale secrets are reported and concurrent replacement aborts staging`() = runBlocking {
        val stale = rewrapper.prepare(manager, "not it", "new")
        assertEquals(listOf(account.accountId), stale.stale)

        val prepared = rewrapper.prepare(manager, "old", "new")
        // Meanwhile the seed is wrapped again by something else.
        val again = checkNotNull(wrapping.rewrap(token(), "old", "other"))
        account.database.accountQueries.insert(accountId = account.accountId, data = again)
        assertFailsWith<IllegalStateException> { rewrapper.stage(manager, prepared, "first", "second") }
        assertNotNull(wrapping.openSigningSeed(token(), "other")).close()
    }

    @Test
    fun `both accounts survive restart at every durable password change boundary`() = runBlocking {
        val other = newTestNativeAccount(password = "old", driver = account.driver, schema = false)
        val accounts = listOf(account, other)
        val prepared = rewrapper.prepare(manager, "old", "new")
        checkRestart(accounts, "first", "old")
        rewrapper.stage(manager, prepared, "first", "second")
        checkRestart(accounts, "first", "old")
        rewrapper.stage(manager, prepared, "first", "second")
        assertFailsWith<IllegalStateException> { rewrapper.resolve(manager) { "unrelated" } }
        accounts.forEach { assertNotNull(token(it.accountId).pendingRewrap) }
        checkRestart(accounts, "second", "new")
        checkRestart(accounts, "second", "new")
    }

    private fun host(db: SerializedTestDatabaseManager) = NativeHostStatements(
        db,
        testNativeCrypto,
        wrapping,
        object : Clock {
            override fun now(): Instant = account.now
        },
        testNativeBlobStore(db),
        NativeSessions(db, testNativeCrypto, Clock.System),
    )

    private suspend fun checkRestart(
        accounts: List<NativeTestAccount>,
        salt: String,
        password: String,
    ) {
        val reopened = SerializedTestDatabaseManager(createUploadTestDatabase(account.driver))
        NativeAccountRewrapper(wrapping).resolve(reopened) { salt }
        val kits = NativeWaitingKit(reopened, testNativeCrypto, wrapping, Clock.System)
        for (a in accounts) {
            val current = token(a.accountId)
            assertNull(current.pendingRewrap)
            val row = noteRow("After restart")
            a.add(row)
            val reads = listOf(a.read(row.cipherId))
            assertIs<NativeHostAnswer.Signed>(host(reopened).purge(a.accountId, reads, password).bind())
            assertNull(a.cipher(row.cipherId))
            val shown = assertIs<NativeKitShowAnswer.Shown>(kits.show(a.accountId, password))
            shown.paper.fill(' ')
        }
    }

    @Test
    fun `a failure on the second account rolls back the whole stage or cleanup`() = runBlocking {
        newTestNativeAccount(password = "old", driver = account.driver, schema = false)
        val prepared = rewrapper.prepare(manager, "old", "new")
        val before = prepared.rewraps.map { it.before }
        assertEquals(2, before.size)
        val failSecond = """
            CREATE TRIGGER failSecond BEFORE UPDATE ON account
            WHEN OLD.accountId = '${before.last().id}'
            BEGIN SELECT RAISE(ABORT, 'second account failed'); END
        """.trimIndent()
        account.driver.execute(null, failSecond, 0)
        assertFails { rewrapper.stage(manager, prepared, "first", "second") }
        assertEquals(before, before.map { token(it.id) })
        account.driver.execute(null, "DROP TRIGGER failSecond", 0)
        rewrapper.stage(manager, prepared, "first", "second")
        val staged = before.map { token(it.id) }
        account.driver.execute(null, failSecond, 0)
        assertFails { rewrapper.resolve(manager) { "second" } }
        assertEquals(staged, before.map { token(it.id) })
        account.driver.execute(null, "DROP TRIGGER failSecond", 0)
        rewrapper.resolve(manager) { "second" }
        before.forEach { assertNull(token(it.id).pendingRewrap) }
    }

    @Test
    fun `a stale kit does not strand a usable signing seed`() = runBlocking {
        val before = token()
        val other = checkNotNull(wrapping.rewrap(before, "old", "other"))
        val mixed = before.copy(kitCode = other.kitCode)
        account.database.accountQueries.insert(accountId = before.id, data = mixed)
        val prepared = rewrapper.prepare(manager, "old", "new")
        assertEquals(listOf(before.id), prepared.stale)
        rewrapper.stage(manager, prepared, "first", "second")
        rewrapper.resolve(manager) { "second" }
        assertEquals(mixed.kitCode, token().kitCode)
        assertNotNull(wrapping.openSigningSeed(token(), "new")).close()
    }

    private fun token(id: String = account.accountId): NativeAccountToken = account.database.accountQueries
        .getByAccountId(id)
        .executeAsOne()
        .data_ as NativeAccountToken
}
