package com.artemchep.keyguard.provider.nativeaccount.people

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.provider.keyguard.session.SerializedTestDatabaseManager
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.nativeaccount.history.CountingDriver
import com.artemchep.keyguard.provider.nativeaccount.newTestNativeAccount
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * What a screen reads of an account's people and of this device is read once for each change of
 * the account's statements, and not for a change of another account's, nor for an item saved.
 */
class NativeAccountPeopleLoadsTest {
    /** The people and this device of [accountId], as a screen reads them together. */
    private fun NativeAccountPeople.screen(accountId: String): Flow<Any> = peopleNow(accountId)

    @Test
    fun `the people of an account are read once for each change of its statements`() = runBlocking {
        val driver = CountingDriver(openDriver())
        val x = newTestNativeAccount(name = "X", driver = driver, type = AccountType.Shareable)
        val y = newTestNativeAccount(name = "Y", driver = driver, schema = false, type = AccountType.Shareable)
        val collection = x.createCollection()
        val manager = SerializedTestDatabaseManager(x.database)
        val people = NativeAccountPeople(manager, testNativeCrypto)
        val seen = Channel<Any>(Channel.UNLIMITED)
        val job = launch(Dispatchers.Default) { people.screen(x.accountId).collect { seen.send(it) } }
        withTimeout(10.seconds) { seen.receive() }

        fun loads() = driver.statementLoads.get()

        // Each read of the flow is under the lock: once the reads a change queued took it, they are over.
        suspend fun settle() {
            delay(300.milliseconds)
            manager.mutate("settle") { }.bind()
        }

        // A write under the lock: the loads it makes itself, with no read of the flow between.
        suspend fun write(block: () -> Unit): Long = manager.mutate("test") {
            val before = loads()
            block()
            loads() - before
        }.bind()

        // The reads of the flow that [block] causes, once each it queued is over.
        suspend fun readsOf(block: () -> Unit): Long {
            settle()
            val before = loads()
            val own = write(block)
            settle()
            return loads() - before - own
        }

        val other = readsOf { y.createCollection() }
        val entry = readsOf { x.saved(NativeChange.NewItem(noteRow("Bank"), collection.toString())) }
        val own = readsOf { x.createCollection() }
        job.cancel()
        assertEquals(
            listOf(0L, 0L, 1L),
            listOf(other, entry, own),
            "Reads after a statement of another account, an item saved and a statement of this account.",
        )
    }
}
