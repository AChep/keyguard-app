package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.feature.nativeaccount.keep.ErasingRow
import com.artemchep.keyguard.feature.nativeaccount.keep.UtcDay
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pass.ItemAnswer
import com.artemchep.keyguard.provider.keyguard.session.SerializedTestDatabaseManager
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountRows
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeClockPass
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.usecase.SyncByNativeAccountTokenImpl
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * The pass by the clock: a value that was replaced is
 * erased 30 days after, once it was found due on two days in a row, and not before; its bytes
 * go, its row stays, and the item's row is what it was.
 */
class NativeAccountClockTest {
    private val account = newTestNativeAccount()
    private val row = noteRow("Note")
    private lateinit var replaced: Id
    private lateinit var replacedAt: Instant

    init {
        account.add(row)
        replaced = notes("first").single()
        replacedAt = account.now
        notes("second")
    }

    private fun notes(value: String) = account
        .counts(account.save(NativeChange.Parts(row.cipherId, listOf(NativePartChange.Set("/notes", text(value))))))
        .entries

    @Test
    fun `a replaced value is due from the replacing save and clearing its clock writes only once`() {
        assertEquals(replacedAt.toEpochMilliseconds().toString(), payloadColumn("dueSince"))
        account.clock(replacedAt + 29.days)
        assertEquals(UtcDay.of(replacedAt + 29.days).number.toString(), payloadColumn("lastFoundDue"))

        val clear = ItemAnswer(emptyMap(), emptySet(), mapOf(replaced to emptySet()))
        account.database.transaction {
            val store = account.store()
            fun clearClock(): String {
                store.writeErasing(listOf(clear), account.now)
                return account.rows("SELECT changes() FROM account WHERE accountId = ?", 1).single()
            }
            assertEquals("1", clearClock())
            assertEquals("NULL", payloadColumn("dueSince"))
            assertEquals("NULL", payloadColumn("dueRows"))
            assertEquals("NULL", payloadColumn("lastFoundDue"))
            assertEquals("0", clearClock())
        }
    }

    @Test
    fun `erased after thirty days and two days in a row, and not before`() {
        val before = checkNotNull(account.cipher(row.cipherId)).data_
        assertEquals(emptySet(), account.clock(replacedAt + 29.days + 23.hours))
        assertEquals(UtcDay.of(replacedAt + 29.days + 23.hours).number.toString(), payloadColumn("lastFoundDue"))
        assertEquals(setOf(replaced), account.clock(replacedAt + 30.days + 1.minutes))

        assertEquals("erased", payloadColumn("state"))
        assertEquals("NULL", payloadColumn("bytes"))
        assertNull(account.database.transactionWithResult { account.store().payloadValues(replaced) })
        assertEquals(before, checkNotNull(account.cipher(row.cipherId)).data_)
    }

    @Test
    fun `due on one day only, it waits for the next`() {
        assertEquals(emptySet(), account.clock(replacedAt + 31.days))
        assertEquals("held", payloadColumn("state"))
        assertEquals(emptySet(), account.clock(replacedAt + 31.days + 1.hours))
        assertEquals(setOf(replaced), account.clock(replacedAt + 32.days))
    }

    @Test
    fun `the pass by the clock deletes what was taken in on days before yesterday`() {
        val today = UtcDay.of(account.now).number
        val person = Id.of(ByteArray(32) { 7 })
        account.database.transaction {
            listOf(today - 2, today - 1, today).forEach { day ->
                account.database.nativeIntakeQueries.add(account.accountId, person.toByteArray(), day, "entries", 5)
            }
        }
        account.database.transactionWithResult {
            NativeClockPass(account.primitives).run(account.database, account.store(), account.now)
        }
        val days = account.database.nativeIntakeQueries.getByDay(account.accountId, today - 1).executeAsList().size +
            account.database.nativeIntakeQueries.getByDay(account.accountId, today).executeAsList().size
        assertEquals(2, days)
        assertEquals(2L, account.database.nativeIntakeQueries.countByAccountId(account.accountId).executeAsOne())
    }

    @Test
    fun `each row counts from its own onset`() {
        val onset = replacedAt.toEpochMilliseconds()
        assertEquals("""{"Replaced":$onset}""", payloadColumn("dueRows"))
        val clock = NativeClockPass(account.primitives)
        val run = { at: Instant ->
            account.database.transactionWithResult { clock.run(account.database, account.store(), at) }
        }
        assertEquals(emptySet(), run(replacedAt + 29.days))
        // The row that held stops, and another starts: the payload counts from the new one.
        val changedAt = replacedAt + 29.days + 1.hours
        account.database.transaction {
            val answer = ItemAnswer(emptyMap(), emptySet(), mapOf(replaced to setOf(ErasingRow.Purged)))
            account.store().writeErasing(listOf(answer), changedAt)
        }
        assertEquals(changedAt.toEpochMilliseconds().toString(), payloadColumn("dueSince"))
        assertEquals("""{"Purged":${changedAt.toEpochMilliseconds()}}""", payloadColumn("dueRows"))
        for (day in 30..59) {
            assertEquals(emptySet(), run(replacedAt + day.days), "Erased on day $day.")
        }
        assertEquals("held", payloadColumn("state"))
        assertEquals(setOf(replaced), run(changedAt + 31.days))
    }

    @Test
    fun `bulk marking skips erased payloads and covers multiple pages`() {
        val yesterday = replacedAt + 29.days
        val today = replacedAt + 30.days
        account.clock(yesterday)
        account.database.transaction {
            // These rows are due for the first time, while the original can be erased.
            account.driver.execute(
                null,
                "WITH RECURSIVE ids(n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM ids WHERE n < 513) " +
                    "INSERT INTO nativePayload(accountId, entryId, state, receivedAt, dueSince) " +
                    "SELECT ?, randomblob(32), 'held', 0, 0 FROM ids",
                1,
            ) { bindString(0, account.accountId) }
            // Sorting the erased row after the 513 new timers makes a one-page scan fail.
            account.driver.execute(null, "UPDATE nativePayload SET rowid = 10000 WHERE entryId = ?", 1) {
                bindBytes(0, replaced.toByteArray())
            }
            val pass = NativeClockPass(account.primitives)
            assertEquals(setOf(replaced), pass.run(account.database, account.store(), today))
            assertEquals(UtcDay.of(yesterday).number.toString(), payloadColumn("lastFoundDue"))
            val day = UtcDay.of(today).number
            val marked = account.rows(
                "SELECT count(*) FROM nativePayload WHERE accountId = ? AND lastFoundDue = $day AND dueSince = 0",
                1,
            )
            assertEquals("513", marked.single())
            assertEquals(emptySet(), pass.run(account.database, account.store(), today))
            rollback()
        }
    }

    @Test
    fun `a device that is not enrolled erases nothing and records nothing as found due`() {
        listOf(
            account.token.copy(device = null),
            account.token.copy(deviceKeys = null),
        ).forEach { token ->
            account.database.transaction {
                val store = NativeAccountStore(account.database, token, account.primitives)
                val clock = NativeClockPass(account.primitives)
                assertEquals(emptySet(), clock.run(account.database, store, replacedAt + 31.days))
                assertEquals(emptySet(), clock.run(account.database, store, replacedAt + 32.days))
                assertEquals("held", payloadColumn("state"))
                assertEquals("NULL", payloadColumn("lastFoundDue"))
                rollback()
            }
        }
    }

    @Test
    fun `the sync reads the token again under the lock`() = runBlocking {
        var now = replacedAt + 31.days
        val sync = SyncByNativeAccountTokenImpl(
            db = SerializedTestDatabaseManager(account.database),
            crypto = testNativeCrypto,
            clock = object : Clock {
                override fun now(): Instant = now
            },
            blobs = testNativeBlobStore(SerializedTestDatabaseManager(account.database)),
        )
        // The sync was queued with the token of an enrolled device; the vault now holds one
        // without the device's keys.
        val queued = account.token
        account.database.accountQueries.insert(accountId = account.accountId, data = queued.copy(deviceKeys = null))
        sync(queued).bind()
        now = replacedAt + 32.days
        sync(queued).bind()
        assertEquals("held", payloadColumn("state"))
        assertEquals("NULL", payloadColumn("lastFoundDue"))
    }

    @Test
    fun `a device that has stopped erases nothing`() {
        // A device the account does not hold acts as one that has stopped: the rules make
        // nothing due on it. A real removal is not signed by this step's writer yet.
        account.database.transaction {
            val stopped = account.token.copy(device = Id.of(ByteArray(32) { 7 }).toString())
            val store = NativeAccountStore(account.database, stopped, account.primitives)
            NativeAccountRows(account.database, store, account.primitives).rebuild(account.now)
            assertEquals("NULL", payloadColumn("dueSince"))
            val clock = NativeClockPass(account.primitives)
            assertEquals(emptySet(), clock.run(account.database, store, replacedAt + 30.days))
            assertEquals(emptySet(), clock.run(account.database, store, replacedAt + 31.days))
            assertEquals("held", payloadColumn("state"))
            rollback()
        }
    }

    private fun payloadColumn(column: String): String = account.rows(
        "SELECT $column FROM nativePayload WHERE accountId = ? AND hex(entryId) = '${replaced.toString().uppercase()}'",
        1,
    ).single()
}
