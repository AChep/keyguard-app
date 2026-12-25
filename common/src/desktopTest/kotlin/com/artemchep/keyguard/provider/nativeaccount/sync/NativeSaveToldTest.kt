package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSave
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * A save that was committed is told to the account's sessions, also where its caller was
 * cancelled between the commit and the return: else the change would
 * stay stored and no session would hand it on until something else changed.
 */
class NativeSaveToldTest {
    @Test
    fun `a save committed is told though its caller was cancelled before it returned`() = runBlocking {
        val a = firstDevice("A")
        val told = AtomicInteger()
        // The lock's holder commits the block, and the caller is cancelled before it returns.
        val cancelledAfter = object : VaultDatabaseManager by a.manager {
            override fun <T> mutate(
                tag: String,
                block: suspend (Database) -> T,
            ): IO<T> = {
                a.manager.mutate(tag, block).bind()
                throw CancellationException("Cancelled after the commit.")
            }
        }
        val save = NativeAccountSave(cancelledAfter, testNativeCrypto, a.clock, changed = { told.incrementAndGet() })
        val row = noteRow("Saved, then cancelled")
        assertFailsWith<CancellationException> {
            save(a.accountId, NativeSave(listOf(NativeChange.NewItem(row)))).bind()
        }
        assertNotNull(a.cipher(row.cipherId))
        assertEquals(1, told.get())

        // Cancelled before the block ran: nothing is stored, and nobody is told.
        val cancelledBefore = object : VaultDatabaseManager by a.manager {
            override fun <T> mutate(
                tag: String,
                block: suspend (Database) -> T,
            ): IO<T> = { throw CancellationException("Cancelled before the lock.") }
        }
        val other = noteRow("Never saved")
        assertFailsWith<CancellationException> {
            NativeAccountSave(cancelledBefore, testNativeCrypto, a.clock, changed = { told.incrementAndGet() })
                .invoke(a.accountId, NativeSave(listOf(NativeChange.NewItem(other)))).bind()
        }
        assertNull(a.cipher(other.cipherId))
        assertEquals(1, told.get())
    }
}
