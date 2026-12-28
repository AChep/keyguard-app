package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.common.exception.NativeItemChangedException
import com.artemchep.keyguard.common.exception.NativePurgeRefusedException
import com.artemchep.keyguard.common.exception.PasswordMismatchException
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.provider.bitwarden.usecase.RemoveCipherByIdImpl
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostStatements
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeKeyWrapping
import com.artemchep.keyguard.provider.nativeaccount.keys.NoNativeHardwareKey
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessions
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_password_finishing
import com.artemchep.keyguard.res.native_password_repair
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Deleting for good: the command never marks a native row;
 * only the host's `purge`, signed with the app password, deletes it.
 */
class NativeAccountDeleteForGoodTest {
    private val harness = NativeCommandsHarness(newTestNativeAccount(password = PASSWORD))
    private val account = harness.account
    private val remove = RemoveCipherByIdImpl(
        modifyCipherById = harness.modifyCipherById,
        nativeHost = NativeHostStatements(
            db = harness.manager,
            crypto = testNativeCrypto,
            wrapping = NativeKeyWrapping(NoNativeHardwareKey()),
            clock = harness.clock,
            blobs = harness.blobs,
            sessions = NativeSessions(harness.manager, testNativeCrypto, harness.clock),
        ),
        db = harness.manager,
    )

    @Test
    fun `without the password nothing happens to a native row`() = runBlocking {
        val native = harness.add(noteRow("Native"))
        val keePass = harness.addKeePass("keepass", noteRow("KeePass"))
        val statements = account.count("nativeStatement")
        assertEquals(setOf(native.cipherId), remove.nativeOf(setOf(native.cipherId, keePass.cipherId)).bind())

        // The other selected items use their provider's delete operation.
        val signed = harness.signed { remove(setOf(native.cipherId, keePass.cipherId)).bind() }
        assertEquals(emptyList(), signed)
        assertEquals(statements, account.count("nativeStatement"))
        assertEquals(false, harness.stored(native.cipherId).service.deleted)
        val marked = account.database.cipherQueries.getByCipherId(keePass.cipherId).executeAsOne().data_
        assertEquals(true, marked.service.deleted)
    }

    @Test
    fun `a wrong password signs nothing, and the right one purges the row`() = runBlocking {
        val native = harness.add(noteRow("Native"))
        val kept = harness.add(noteRow("Kept"))
        val statements = account.count("nativeStatement")

        val reads = mapOf(native.cipherId to account.read(native.cipherId).revision)
        assertFailsWith<PasswordMismatchException> {
            remove.purge(reads, "wrong").bind()
        }
        assertEquals(statements, account.count("nativeStatement"))
        assertNotNull(account.cipher(native.cipherId))

        remove.purge(reads, PASSWORD).bind()
        account.checkAgainstRebuild(account.now)
        assertEquals(statements + 1, account.count("nativeStatement"), "A purge is held.")
        assertEquals(
            1,
            account.rows("SELECT kind FROM nativeStatement WHERE accountId = ? AND kind = 'purge'", 1).size,
        )
        assertNull(account.cipher(native.cipherId))
        assertNotNull(account.cipher(kept.cipherId))
        Unit
    }

    @Test
    fun `a row written since the screen read it is not deleted`() = runBlocking {
        val native = harness.add(noteRow("Native"))
        val reads = mapOf(native.cipherId to account.read(native.cipherId).revision)
        account.saved(NativeChange.Parts(native.cipherId, listOf(NativePartChange.Set("/name", text("Since")))))
        val statements = account.count("nativeStatement")
        assertFailsWith<NativeItemChangedException> {
            remove.purge(reads, PASSWORD).bind()
        }
        assertEquals(statements, account.count("nativeStatement"))
        assertNotNull(account.cipher(native.cipherId))
        Unit
    }

    @Test
    fun `a stale row of one account deletes nothing of another`() = runBlocking {
        val other = newTestNativeAccount(name = "Other", password = PASSWORD, driver = account.driver, schema = false)
        val first = harness.add(noteRow("First"))
        val second = noteRow("Second").also { other.add(it) }
        // The first account is purged first; the second's row is written since the screen read it.
        val reads = linkedMapOf(
            first.cipherId to account.read(first.cipherId).revision,
            second.cipherId to other.read(second.cipherId).revision,
        )
        other.saved(NativeChange.Parts(second.cipherId, listOf(NativePartChange.Set("/name", text("Since")))))
        val statements = account.count("nativeStatement")
        assertFailsWith<NativeItemChangedException> {
            remove.purge(reads, PASSWORD).bind()
        }
        assertEquals(statements, account.count("nativeStatement"), "The first account signs nothing.")
        assertNotNull(account.cipher(first.cipherId))
        assertNotNull(other.cipher(second.cipherId))
        Unit
    }

    @Test
    fun `a pending or damaged signing key stops the entire selection before the password prompt`() = runBlocking {
        val other = newTestNativeAccount(name = "Other", password = PASSWORD, driver = account.driver, schema = false)
        val first = harness.add(noteRow("First"))
        val second = noteRow("Second").also { other.add(it) }
        val reads = linkedMapOf(
            first.cipherId to account.read(first.cipherId).revision,
            second.cipherId to other.read(second.cipherId).revision,
        )
        val token = checkNotNull(other.database.nativeAccountToken(other.accountId))
        val pending = NativeAccountToken.PendingRewrap("old", "new", token.signingSeed, null)
        listOf(
            token.copy(pendingRewrap = pending) to Res.string.native_password_finishing,
            token.copy(repair = setOf(NativeAccountToken.Secret.SigningSeed)) to Res.string.native_password_repair,
        ).forEach { (blocked, message) ->
            other.database.accountQueries.insert(accountId = blocked.id, data = blocked)
            val before = assertFailsWith<NativePurgeRefusedException> {
                remove.signedPurge.singleAccount(reads.keys).bind()
            }
            assertEquals(message.wrap(), before.title)
            assertFailsWith<NativePurgeRefusedException> { remove.purge(reads, PASSWORD).bind() }
            assertNotNull(account.cipher(first.cipherId))
            assertNotNull(other.cipher(second.cipherId))
        }
    }

    private companion object {
        const val PASSWORD = "app password"
    }
}
