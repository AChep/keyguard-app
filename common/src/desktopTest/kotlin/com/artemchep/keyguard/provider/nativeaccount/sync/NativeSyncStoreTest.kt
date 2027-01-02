package com.artemchep.keyguard.provider.nativeaccount.sync

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import com.artemchep.keyguard.feature.nativeaccount.account.privatePartOf
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.chain.collectionOfAuth
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.BundleEntry
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.give.GiveQuestions
import com.artemchep.keyguard.feature.nativeaccount.give.planHandOver
import com.artemchep.keyguard.feature.nativeaccount.give.privatePartOfHeader
import com.artemchep.keyguard.feature.nativeaccount.give.slice
import com.artemchep.keyguard.feature.nativeaccount.item.Shown
import com.artemchep.keyguard.feature.nativeaccount.keep.UtcDay
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.pass.HeaderFacts
import com.artemchep.keyguard.feature.nativeaccount.pass.ItemAnswer
import com.artemchep.keyguard.feature.nativeaccount.pass.rebuild
import com.artemchep.keyguard.feature.nativeaccount.write.WritePlace
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.nativeaccount.CountingDriver
import com.artemchep.keyguard.provider.nativeaccount.NativeTestAccount
import com.artemchep.keyguard.provider.nativeaccount.TEST_NOW
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeKeptCopies
import com.artemchep.keyguard.provider.nativeaccount.newItemId
import com.artemchep.keyguard.provider.nativeaccount.newTestNativeAccount
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutbox
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutboxKind
import com.artemchep.keyguard.provider.nativeaccount.value
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NativeOutboxStoreTest {
    @Test
    fun `the outbox's rows go with the account`() {
        val account = newTestNativeAccount()
        account.database.transaction {
            NativeOutbox(account.database, account.accountId)
                .add(Id.of(ByteArray(32) { 1 }), NativeOutboxKind.ENTRY, Id.of(ByteArray(32) { 2 }), 0L)
        }
        assertEquals(1L, account.count("nativeOutbox"))
        account.database.accountQueries.deleteByAccountId(account.accountId)
        assertEquals(0L, account.count("nativeOutbox"))
    }
}

/**
 * The sync store: the plan of each query giving and taking read by,
 * and the store's answers to `give.GiveQuestions` against the same answers worked out from the
 * loaded holdings.
 */
@Suppress("TooManyFunctions") // One test for each query's plan, and the store's answers.
class NativeSyncStoreTest {
    /**
     * A driver that records each query it runs while [recording], with the values bound to it:
     * the statements the store runs, as it runs them.
     */
    private class RecordingDriver(private val inner: SqlDriver) : SqlDriver by inner {
        var recording = false
        var queryReads = 0
        var blobReads = 0
        var entryReads = 0
        val statements = LinkedHashMap<String, List<Any?>>()
        val payloadOffsets = mutableListOf<Long?>()

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> {
            if (!recording) return inner.executeQuery(identifier, sql, mapper, parameters, binders)
            val values = bound(parameters, binders)
            statements.putIfAbsent(sql, values)
            if ("LEFT JOIN nativePayload AS p" in sql) {
                // The position switch and offset follow the four sealed-size bindings.
                payloadOffsets += if (values[4] == 1L) values[5] as Long else null
            }
            queryReads++
            if ("FROM nativeEntry" in sql) entryReads++
            return inner.executeQuery(identifier, sql, { cursor ->
                mapper(object : SqlCursor by cursor {
                    override fun getBytes(index: Int): ByteArray? {
                        blobReads++
                        return cursor.getBytes(index)
                    }
                })
            }, parameters, binders)
        }

        override fun execute(
            identifier: Int?,
            sql: String,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<Long> {
            if (recording) statements.putIfAbsent(sql, bound(parameters, binders))
            return inner.execute(identifier, sql, parameters, binders)
        }

        private fun bound(
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): List<Any?> {
            val values = arrayOfNulls<Any?>(parameters)
            val statement = object : SqlPreparedStatement {
                override fun bindBytes(
                    index: Int,
                    bytes: ByteArray?,
                ) = values.set(index, bytes)
                override fun bindLong(
                    index: Int,
                    long: Long?,
                ) = values.set(index, long)
                override fun bindDouble(
                    index: Int,
                    double: Double?,
                ) = values.set(index, double)
                override fun bindString(
                    index: Int,
                    string: String?,
                ) = values.set(index, string)
                override fun bindBoolean(
                    index: Int,
                    boolean: Boolean?,
                ) = values.set(index, boolean)
            }
            binders?.invoke(statement)
            return values.toList()
        }

        /** The plan SQLite makes of [sql] with [values] bound. */
        fun plan(
            sql: String,
            values: List<Any?>,
        ): List<String> = inner.executeQuery(
            identifier = null,
            sql = "EXPLAIN QUERY PLAN $sql",
            mapper = { cursor ->
                val rows = mutableListOf<String>()
                while (cursor.next().value) rows += cursor.getString(3).orEmpty()
                QueryResult.Value(rows)
            },
            parameters = values.size,
        ) {
            values.forEachIndexed { index, value ->
                when (value) {
                    is ByteArray -> bindBytes(index, value)
                    is Long -> bindLong(index, value)
                    is Double -> bindDouble(index, value)
                    is String -> bindString(index, value)
                    is Boolean -> bindBoolean(index, value)
                    else -> bindBytes(index, null)
                }
            }
        }.value
    }

    @Test
    fun blockedMessageKeysAreVerifiedThroughTheOutboxPrimaryKey() {
        val driver = RecordingDriver(openDriver())
        val account = newTestNativeAccount(driver = driver)
        val key = ByteArray(32)
        driver.recording = true
        account.database.nativeOutboxQueries.getPendingKeys(account.accountId, listOf(key), listOf(key)).executeAsList()
        val (sql, args) = driver.statements.entries.single()
        val plan = driver.plan(sql, args)
        assertTrue(
            plan.any { "SEARCH nativeOutbox " in it && "accountId=? AND receiver=? AND kind=? AND objectId=?" in it },
            plan.toString(),
        )
    }

    @Test
    fun `transfer details start from the receiver or giver and seek only queued entries`() {
        val driver = RecordingDriver(openDriver())
        val account = newTestNativeAccount(driver = driver)
        val db = account.database
        val key = ByteArray(32)
        driver.recording = true
        db.nativeOutboxQueries.getReceiverTotals(account.accountId, key).executeAsOne()
        db.nativeOutboxQueries.getSendingKeys(key, account.accountId, key, 31).executeAsList()
        db.nativeInboxQueries.getPeerWaitKinds(account.accountId, key).executeAsList()
        db.nativeIntakeQueries.getByPerson(account.accountId, key, 0).executeAsList()
        val plans = driver.statements.mapValues { (sql, args) -> driver.plan(sql, args) }
        val outbox = plans.filterKeys { "FROM nativeOutbox" in it }
        assertEquals(2, outbox.size)
        for (steps in outbox.values) {
            val first = steps.first()
            assertTrue(first.startsWith("SEARCH o ") && "accountId=? AND receiver=?" in first, first)
        }
        val keys = outbox.entries.single { "nativeEntry" in it.key }.value
        assertTrue(keys.any { "SEARCH e " in it && "accountId=? AND entryId=?" in it }, keys.toString())
        assertTrue(keys.any { "SEARCH v " in it && "accountId=? AND viewId=?" in it }, keys.toString())
        val all = plans.values.flatten()
        assertTrue(all.any { "SEARCH w " in it && "accountId=? AND giver=?" in it }, all.toString())
        assertTrue(
            all.any { "SEARCH i " in it && "accountId=? AND giver=? AND kind=? AND objectId=?" in it },
            all.toString(),
        )
        assertTrue(
            all.any { "SEARCH nativeIntake " in it && "accountId=? AND person=? AND day=?" in it },
            all.toString(),
        )
    }

    @Test
    fun `a batch writes mixed verdicts including unread headers in separate groups`() {
        val driver = CountingDriver(openDriver())
        val account = newTestNativeAccount(driver = driver)
        val place = WritePlace.Collection(account.collection)
        val facts = listOf(
            HeaderFacts(true, true, EntryVerdict.Counts),
            HeaderFacts.Unread,
            HeaderFacts(true, false, EntryVerdict.Void),
        )
        val headers = List(6) { index ->
            account.write(place, newItemId(), time(index), listOf(value("/type", "\"Login\""))).single()
        }
        account.database.transaction {
            val store = account.store()
            val expected = headers.mapIndexed { i, entry -> entry.id to facts[i % facts.size] }.toMap()
            driver.changedFactWrites = 0
            store.writeFacts(expected)
            assertEquals(facts.size, driver.changedFactWrites)
            assertEquals(expected, store.heldHeaders().associate { it.header.id to it.facts })
            assertEquals(setOf(headers[0].id, headers[3].id), store.countingEnds(store.chains().single()).toSet())
        }
    }

    @Test
    fun `an ask batch crosses the parameter limit without clearing another collection's item`() {
        val driver = CountingDriver(openDriver())
        val account = newTestNativeAccount(driver = driver)
        val items = List(501) { ItemKey(account.collection, newItemId()) }
        val unplaced = ItemKey(null, items.first().item)
        val untouched = ItemKey(account.account, items.first().item)
        val previous = ItemAnswer(emptyMap(), setOf(account.account), emptyMap())
        val clear = ItemAnswer(emptyMap(), emptySet(), emptyMap())
        account.database.transaction {
            val store = account.store()
            store.writeAsks((items + unplaced + untouched).associateWith { previous }, all = true)
            driver.askDeletes = 0
            val changed = (items + unplaced).associateWith { clear }.toMutableMap()
            changed[items.last()] = previous.copy(lacking = setOf(account.collection))
            store.writeAsks(changed, all = false)
            assertEquals(3, driver.askDeletes)
            assertEquals(
                mapOf(untouched to setOf(account.account), items.last() to setOf(account.collection)),
                store.lacking(),
            )
        }
    }

    @Test
    fun `state chain and end lookups use only the chain indexes and the tip itself`() {
        val driver = RecordingDriver(openDriver())
        val account = newTestNativeAccount(driver = driver)
        val place = WritePlace.Collection(account.collection)
        val headers = List(8) { index ->
            account.write(place, newItemId(), time(index), listOf(value("/type", "\"Login\""))).single()
        }
        account.rebuild()
        val store = account.store()
        driver.recording = true
        assertEquals(headers.size.toLong(), store.headerCount())
        val chain = store.chains().single()
        assertEquals(headers.last().id, store.countingEnds(chain).single())
        driver.recording = false
        assertEquals(3, driver.queryReads)
        assertEquals(3, driver.blobReads, "Only the device, authority and end ids should cross the cursor.")
        val plans = driver.statements.flatMap { (sql, args) -> driver.plan(sql, args) }
        assertEquals(2, plans.count { "SEARCH nativeEntryChain " in it }, plans.toString())
        assertEquals(1, plans.count { "SEARCH nativeCountingEnd " in it }, plans.toString())
        val entries = plans.filter { " nativeEntry " in it }
        assertEquals(1, entries.size, plans.toString())
        assertTrue("entryId=?" in entries.single(), entries.toString())
        // The original header lookup skipped entries without a decoded change.
        driver.execute(null, "UPDATE nativeEntry SET what = NULL WHERE entryId = ?", 1) {
            bindBytes(0, headers.last().id.toByteArray())
        }
        assertEquals(emptyList(), store.countingEnds(chain))
    }

    @Test
    fun `history seeks the receipt cursor without opening entries or sorting the item`() {
        val driver = RecordingDriver(openDriver())
        val account = newTestNativeAccount(driver = driver)
        val item = newItemId()
        account.write(WritePlace.Collection(account.collection), item, time(1), listOf(value("/name", "\"Name\"")))
        account.rebuild()
        driver.recording = true
        val rows = account.database.nativeEntryQueries.getItemHistory(
            account.accountId,
            account.collection.toByteArray(),
            item.toByteArray(),
            Long.MAX_VALUE,
            byteArrayOf(),
            31,
        ).executeAsList()
        driver.recording = false
        assertEquals(1, rows.size)
        assertEquals(2, driver.blobReads, "Only the entry and device ids should cross the cursor.")
        val (sql, bindings) = driver.statements.entries.single()
        val plan = driver.plan(sql, bindings).joinToString()
        assertTrue("SEARCH nativeEntry USING INDEX idx_nativeEntry_history" in plan, plan)
        assertTrue("collection=?" in plan && "item=?" in plan && "receivedAt" in plan, plan)
        assertFalse("TEMP B-TREE" in plan, plan)
    }

    @Test
    fun `rebuilding each item seeks its headers by collection and item`() {
        val driver = RecordingDriver(openDriver())
        val account = newTestNativeAccount(driver = driver)
        val place = WritePlace.Collection(account.collection)
        val fields = listOf(value("/type", "\"Login\""), value("/name", "\"Name\""))
        val headers = List(3) { index ->
            account.write(place, newItemId(), time(index + 1), fields).single()
        }
        // A prior erasure timer may be cancelled. This winner must take the indexed fallback.
        driver.execute(null, "UPDATE nativePayload SET dueSince = 1 WHERE entryId = ?", 1) {
            bindBytes(0, headers.last().id.toByteArray())
        }
        driver.recording = true
        account.rows().rebuildBatched(TEST_NOW) {}
        driver.recording = false
        val (sql, bindings) = driver.statements.entries.single { "LEFT JOIN nativePayload" in it.key }
        val plan = driver.plan(sql, bindings).joinToString()
        assertTrue("COVERING INDEX idx_nativeEntry_item" in plan && "collection=?" in plan && "item=?" in plan, plan)
        assertTrue("SEARCH candidate USING INTEGER PRIMARY KEY (rowid=?)" in plan, plan)
        assertTrue("SEARCH actual USING COVERING INDEX" in plan && "entryId=?" in plan, plan)
        assertTrue("SEARCH p USING INTEGER PRIMARY KEY (rowid=?)" in plan, plan)
        assertEquals(headers.map { it.change.item }, bindings.takeLast(headers.size).map { Id.of(it as ByteArray) })
        assertFalse(driver.statements.keys.any { "GROUP BY collection, item" in it })
        assertEquals(3L, account.count("cipher"))
        assertFalse(driver.statements.keys.any { "UPDATE cipher SET dataRevCounter" in it })
        val (opening, values) = driver.statements.entries.single { "p.bytes AS payload" in it.key }
        assertEquals(headers.last().id, Id.of(values.last() as ByteArray))
        val seeks = driver.plan(opening, values)
        assertEquals(2, seeks.count { "SEARCH" in it && "accountId=?" in it && "entryId=?" in it }, seeks.toString())
    }

    @Test
    fun `a rebuild checks both ids and stops predicting positions after a gap`() {
        val driver = RecordingDriver(openDriver())
        val account = newTestNativeAccount(driver = driver)
        val other = newTestNativeAccount(driver = driver, schema = false)
        val place = WritePlace.Collection(account.collection)
        val fields = listOf(value("/type", "\"Login\""), value("/name", "\"Name\""))
        account.database.transaction {
            val headers = List(513) { account.write(place, newItemId(), time(it + 1), fields).single() }
            // The first batch establishes a nonzero offset. In the second,
            // one prediction finds the same id in a different account.
            driver.execute(null, "UPDATE nativePayload SET rowid = rowid + 2000", 0)
            driver.execute(null, "UPDATE nativePayload SET accountId = ? WHERE entryId = ?", 2) {
                bindString(0, other.accountId)
                bindBytes(1, headers[256].id.toByteArray())
            }
            // Another finds the next item's payload. The final gap in this
            // batch disables the hint for the last batch.
            driver.execute(null, "UPDATE nativePayload SET rowid = -rowid WHERE entryId IN (?, ?)", 2) {
                bindBytes(0, headers[257].id.toByteArray())
                bindBytes(1, headers[511].id.toByteArray())
            }
            driver.execute(null, "UPDATE nativePayload SET rowid = rowid - 1 WHERE entryId = ?", 1) {
                bindBytes(0, headers[258].id.toByteArray())
            }
        }
        driver.recording = true
        account.rows().rebuildBatched(TEST_NOW) {}
        driver.recording = false
        assertEquals(listOf(null, 2000L, null), driver.payloadOffsets)
        assertEquals(1L, account.count("nativeAsk"))
        assertEquals(512L, account.count("cipher"))
        account.checkAgainstRebuild(TEST_NOW)
    }

    @Test
    fun `a device still has a header beside it when the first row is undecoded`() {
        val driver = RecordingDriver(openDriver())
        val account = newTestNativeAccount(driver = driver)
        val place = WritePlace.Collection(account.collection)
        val fields = listOf(value("/type", "\"Login\""))
        val first = account.write(place, newItemId(), time(1), fields).single()
        val second = account.write(place, newItemId(), time(2), fields).single()
        account.driver.execute(null, "UPDATE nativeEntry SET what = NULL WHERE entryId = ?", 1) {
            bindBytes(0, first.id.toByteArray())
        }
        assertEquals(second.id, account.store().anyHeaderOf(first.device)?.header?.id)
        account.driver.execute(null, "UPDATE nativeEntry SET item = NULL", 0)
        assertEquals(null, account.store().anyHeaderOf(first.device))
        // Neither the session cache nor the removal check can ignore undecoded headers.
        driver.recording = true
        assertEquals(2L, account.store().headerCount())
        val queries = account.database.nativeEntryQueries
        assertTrue(queries.hasDeviceEntries(account.accountId, first.device.toByteArray()).executeAsOne())
        driver.recording = false
        driver.statements.forEach { (sql, bindings) ->
            val plan = driver.plan(sql, bindings).joinToString()
            if ("FROM nativeEntryChain" in sql) {
                assertTrue("SEARCH nativeEntryChain USING INDEX" in plan, plan)
            } else {
                assertTrue("SEARCH nativeEntry USING COVERING INDEX" in plan, plan)
            }
        }
    }

    @Test
    fun `a kept copy advances by row number and seeks entries by id`() {
        val driver = RecordingDriver(openDriver())
        val account = newTestNativeAccount(driver = driver)
        val queries = account.database.nativeCopyQueries
        val id = account.collection.toByteArray()
        driver.recording = true
        queries.getCopyCandidates(account.accountId, 5L, 512L).executeAsList()
        queries.getCopyMemberships(account.accountId, id, listOf(id)).executeAsList()
        val positions = (1L..512L).toList()
        queries.getCopyChanges(account.accountId, positions).executeAsList()
        account.database.nativePayloadQueries.clearRebuiltTimers(account.accountId, positions)
        queries.getNextCopyRange(account.accountId, id, 65_536L).executeAsOneOrNull()
        queries.insertCopyRange(account.accountId, id, id, id, 65_536L, listOf(id))
        queries.getCopyChains(account.accountId, id).executeAsList()
        queries.getCopyFlagPage(account.accountId, id, id, id, 512L).executeAsList()
        queries.hasLongCopyChain(account.accountId, 16_384L).executeAsOne()
        driver.recording = false
        val plans = driver.statements.map { (sql, values) -> driver.plan(sql, values).joinToString() }
        assertEquals(9, plans.size)
        assertTrue("rowid>?" in plans[0] && "TEMP B-TREE" !in plans[0], plans[0])
        assertTrue("entryId=?" in plans[1], plans[1])
        for (plan in plans.subList(2, 4)) {
            assertTrue("rowid=?" in plan, plan)
            assertFalse("TEMP B-TREE" in plan, plan)
        }
        assertTrue("entryId>?" in plans[4], plans[4])
        assertTrue("rowid=?" in plans[5] && "entryId>?" in plans[5], plans[5])
        assertTrue("entryId=?" in plans[5], plans[5])
        assertTrue("rowid=?" in plans[6], plans[6])
        assertTrue("COVERING INDEX" in plans[6], plans[6])
        assertTrue("entryId>?" in plans[7] && "COVERING INDEX" in plans[7], plans[7])
        assertFalse("TEMP B-TREE" in plans[7], plans[7])
        assertTrue("COVERING INDEX idx_nativeEntry_chain" in plans[8], plans[8])
        assertFalse("TEMP B-TREE" in plans[8], plans[8])
    }

    @Test
    fun `unchecked statements, the outbox in order and the waits of an object are read by an index`() {
        val driver = RecordingDriver(openDriver())
        val account = newTestNativeAccount(driver = driver)
        driver.recording = true
        account.database.nativeStatementQueries.getUnchecked(account.accountId).executeAsList()
        val id = ByteArray(32) { 1 }
        NativeOutbox(account.database, account.accountId).rows(Id.of(id), limit = 512)
        account.database.nativeInboxQueries.getWaits(account.accountId, id, "entry", id).executeAsList()
        driver.recording = false
        val plans = driver.statements.map { (sql, values) -> driver.plan(sql, values).joinToString() }
        assertEquals(3, plans.size)
        assertTrue("INDEX idx_nativeStatement_unchecked" in plans[0], plans[0])
        assertTrue("INDEX idx_nativeOutbox_age" in plans[1] && "TEMP B-TREE" !in plans[1], plans[1])
        assertTrue("objectId=?" in plans[2], plans[2])
    }

    @Test
    fun `the clock scans and marks only the indexed due range`() {
        val driver = RecordingDriver(openDriver())
        val account = newTestNativeAccount(driver = driver)
        val store = account.store()
        driver.recording = true
        account.database.transaction {
            val day = UtcDay.of(TEST_NOW)
            store.forEachDue(day) { _, _, _ -> error("An empty account has no timers") }
            store.recordFoundDue(day)
        }
        driver.recording = false
        val queries = driver.statements.filterKeys { "nativePayload" in it }
        assertEquals(2, queries.size)
        for ((sql, bindings) in queries) {
            val plan = driver.plan(sql, bindings).joinToString()
            assertTrue("idx_nativePayload_due" in plan, plan)
        }
    }

    @Test
    fun `the signature re-check seeks the unchecked headers by their own index`() {
        val driver = RecordingDriver(openDriver())
        val account = newTestNativeAccount(driver = driver)
        val place = WritePlace.Collection(account.collection)
        val fields = listOf(value("/type", "\"Login\""), value("/name", "\"Name\""))
        repeat(3) { account.write(place, newItemId(), time(it + 1), fields) }
        val store = account.store()
        driver.recording = true
        account.database.transaction { store.checkUncheckedSignatures() }
        driver.recording = false
        val (sql, bindings) = driver.statements.entries
            .single { "FROM nativeEntry" in it.key && "signed IS NULL" in it.key }
        val plan = driver.plan(sql, bindings).joinToString()
        assertTrue("idx_nativeEntry_unchecked" in plan, plan)
    }

    @Test
    fun `store summaries read only the binary fields they need`() {
        val driver = RecordingDriver(openDriver())
        val account = newTestNativeAccount(driver = driver)
        val db = account.database
        val id = account.accountId
        val store = account.store()
        val copies = NativeKeptCopies(db, store)
        val key = store.storedKeys().single()
        val first = Id.of(ByteArray(32) { 1 })
        val last = Id.of(ByteArray(32) { -1 })
        val item = newItemId()
        val entry = first.toByteArray()
        val collection = last.toByteArray()
        assertFalse(copies.any())
        assertFalse(store.holdsKey(last, key.key))
        db.nativeCopyQueries.insertCopy(id, collection, entry, null)
        db.nativeCopyQueries.insertCopy(id, collection, collection, null)
        db.nativeCopyQueries.insertCopy(id, entry, collection, null)
        db.nativePeerQueries.recordMet(accountId = id, deviceId = entry, lastMet = 42L)
        db.nativeAskQueries.insert(id, collection, item.toByteArray(), "header", entry)
        db.nativeAskQueries.insert(id, collection, item.toByteArray(), "payload", collection)

        driver.recording = true
        fun reads(block: () -> Unit): Int {
            driver.blobReads = 0
            block()
            return driver.blobReads
        }
        assertEquals(0, reads { assertTrue(store.holdsKey(key.collection, key.key)) })
        assertEquals(0, reads { assertTrue(copies.any()) })
        assertEquals(2, reads { assertEquals(listOf(first, last), copies.collections().toList()) })
        assertEquals(1, reads { assertEquals(42L, db.nativePeerQueries.getByAccountId(id).executeAsOne().lastMet) })
        assertEquals(3, reads { assertEquals(mapOf(ItemKey(last, item) to setOf(first)), store.lacking()) })
        assertEquals(1, reads { assertEquals(listOf(last), store.notReceived()) })
    }

    @Test
    fun `retention reads only memberships of this account including changes in the transaction`() {
        val driver = RecordingDriver(openDriver())
        val account = newTestNativeAccount(driver = driver)
        val other = newTestNativeAccount(driver = driver, schema = false)
        val copies = NativeKeptCopies(account.database, account.store())
        val queries = account.database.nativeCopyQueries
        val id = account.accountId
        val collection = account.collection.toByteArray()
        val place = WritePlace.Collection(account.collection)
        fun entry(index: Int) = account.write(place, newItemId(), time(index), listOf(value("/type", "\"Login\"")))
            .single().id
        val held = entry(0)
        val header = entry(1)
        val blob = Id.of(ByteArray(32) { 1 })
        val foreign = Id.of(ByteArray(32) { 2 })
        val erased = setOf(held, header)

        account.database.transaction {
            val loss = held.toByteArray()
            queries.insertCopy(other.accountId, collection, loss, null)
            queries.insertEntry(other.accountId, collection, loss, header.toByteArray(), 1L, 1L)
            queries.insertBlob(other.accountId, collection, loss, foreign.toByteArray())
            driver.recording = true
            assertEquals(erased, copies.erasedBytes(erased).bytesGone)
            assertEquals(1, driver.queryReads, "An account without copies needs one check for the whole batch.")
            driver.recording = false

            queries.insertCopy(id, collection, loss, null)
            queries.insertEntry(id, collection, loss, header.toByteArray(), 1L, 0L)
            queries.insertBlob(id, collection, loss, blob.toByteArray())
            assertEquals(erased, copies.erasedBytes(erased).bytesGone)

            val next = header.toByteArray()
            queries.insertCopy(id, collection, next, null)
            queries.insertEntry(id, collection, next, held.toByteArray(), 1L, 1L)
            queries.insertBlob(id, collection, next, blob.toByteArray())
            driver.recording = true
            assertEquals(setOf(held), copies.erasedBytes(erased).bytesKept)
            assertTrue(copies.holdsBlob(blob))
            assertFalse(copies.holdsBlob(foreign))
            assertEquals(setOf(blob), copies.blobsKept())
            assertEquals(1, driver.blobReads, "Only the distinct retained blob ID should cross the cursor.")
        }
    }

    @Test
    fun `storing a payload reads the header once`() {
        val driver = RecordingDriver(openDriver())
        val account = newTestNativeAccount(driver = driver)
        val place = WritePlace.Collection(account.collection)
        val values = listOf(value("/type", "\"Login\""))
        val entry = account.write(place, newItemId(), time(0), values).single().id
        val store = account.store()
        val payload = checkNotNull(store.payloadBytes(entry))
        driver.recording = true
        account.database.transaction { store.storePayload(entry, payload, TEST_NOW) }
        driver.recording = false
        assertEquals(1, driver.entryReads)
        assertEquals(values, store.payloadValues(entry))
    }

    @Test
    fun `the questions of giving and of what waits read by an index`() {
        val driver = RecordingDriver(openDriver())
        val account = newTestNativeAccount(driver = driver)
        val place = WritePlace.Collection(account.collection)
        val items = List(3) { newItemId() }
        items.forEachIndexed { index, item ->
            account.write(place, item, time(index), listOf(value("/type", "\"Login\""), value("/name", "\"$index\"")))
        }
        account.write(place, items[1], time(30), listOf(value("/notes", "\"Gone\"")), withPayload = false)
        account.rebuild()
        driver.recording = true
        account.database.transaction {
            val store = account.store()
            // The questions of giving, a plan and its slice, and the ends.
            store.chains().forEach { chain ->
                store.countingEnds(chain)
                store.wholeEnds(chain)
                store.links(chain)
                store.chain(chain)
            }
            store.anyHeaderOf(account.account)
            store.lacking()
            store.notReceived()
            store.namedInPrivatePart()
            val peer = Id.parseHex(checkNotNull(account.token.device))
            val plan = planHandOver(store, peer, Ends.None)
            plan.slice(store)
            val held = store.heldHeaders()
            held.forEach { store.payload(it.header.id) }
            account.checkCutQueries(peer, store.person, held.first().header.id)
            // An arrival: its objects held already, its payload matched by its hash, and what waits.
            // Entry ids are hashes. The first header can be the one missing its payload.
            val (header, payload) = held.firstNotNullOf { row ->
                store.payloadBytes(row.header.id)?.let { row.header.id to it }
            }
            val bundle = Bundle(
                entries = listOf(BundleEntry(PublicBytes(checkNotNull(store.headerBytes(header))))),
                payloads = listOf(PublicBytes(payload)),
            )
            val arrivals = NativeArrivals(account.primitives)
            val removals = noSessionRemovals(account.database)
            val read = arrivals.read(bundle)
            arrivals.takeIn(account.database, account.accountId, peer, read, emptySet(), TEST_NOW, removals)
        }
        driver.recording = false
        val plans = driver.statements
            .filterKeys { sql -> NATIVE_TABLE.containsMatchIn(sql) }
            .mapValues { (sql, values) -> driver.plan(sql, values) }
        assertTrue(plans.size > MANY_STATEMENTS, "Only ${plans.size} statements were run.")
        plans.forEach { (sql, plan) ->
            assertTrue(plan.none { it.startsWith("SCAN") && "INDEX" !in it }, "$sql reads a table whole:\n$plan")
        }
        // The indexes each question was made for are among those the store's statements read.
        val read = plans.values.flatten().joinToString("\n")
        listOf(
            "idx_nativeEntry_chain",
            "idx_nativeAsk_item",
            "idx_nativeEntry_payloadHash",
            "sqlite_autoindex_nativeEntryNames_1",
        ).forEach { index -> assertTrue(index in read, "No statement read $index:\n$read") }
        // The lost-device timers' read goes through the writer's chains, not the item index.
        val timers = plans.filterKeys { "+item AS item" in it }.values.single()
        assertTrue(timers.any { "idx_nativeEntry_chain" in it }, "The timers' read:\n$timers")
    }

    @Test
    fun `each question of giving gives what it gives over the loaded holdings`() {
        val account = newTestNativeAccount()
        val place = WritePlace.Collection(account.collection)
        val items = List(3) { newItemId() }
        items.forEachIndexed { index, item ->
            val parts = listOf(value("/type", "\"Login\""), value("/name", "\"Item $index\""))
            account.write(place, item, time(index), parts)
        }
        repeat(5) { index ->
            account.write(place, items[0], time(10 + index), listOf(value("/notes", "\"Note $index\"")))
        }
        // A value not received, which the device asks its peers for.
        account.write(place, items[1], time(30), listOf(value("/notes", "\"Gone\"")), withPayload = false)
        account.rebuild()

        account.database.transaction {
            val store = account.store()
            val holdings = store.holdings()
            val outcome = rebuild(holdings)
            val chains = holdings.headers.values.map { it.chain }.toSet()
            assertEquals(chains, store.chains().toSet())
            chains.forEach { chain ->
                val counting = holdings.headers.values
                    .filter { it.chain == chain && outcome.headers[it.id]?.verdict == EntryVerdict.Counts }
                val named = counting.mapNotNull { it.prev }.toSet()
                assertEquals(
                    counting.filter { it.id !in named }.map { it.id }.toSet(),
                    store.countingEnds(chain).toSet(),
                )
                // Its links: each header the store reads, with its `prev`.
                assertEquals(
                    holdings.headers.values.filter { it.chain == chain }.associate { it.id to it.prev },
                    store.links(chain),
                )
            }
            holdings.headers.values.forEach { header ->
                assertEquals(header.device, store.anyHeaderOf(header.device)?.header?.device)
            }
            assertEquals(
                outcome.items.mapValues { it.value.lacking }.filterValues { it.isNotEmpty() },
                store.lacking(),
            )
            val notReceived = outcome.items.values
                .flatMap { it.fields.values }
                .mapNotNull { (it.shown as? Shown.NotReceived)?.entry }
                .toSet()
            assertTrue(notReceived.isNotEmpty())
            assertEquals(notReceived, store.notReceived().toSet())
        }
    }

    @Test
    fun `what the store answers of the private part is what the scan reads`() {
        val account = newTestNativeAccount()
        val place = WritePlace.Collection(account.collection)
        val items = List(3) { newItemId() }
        // Headers of the private part, and entries of the collection that name them.
        val private = items.map { item ->
            account.write(WritePlace.PrivatePart, item, time(0), listOf(value("/favorite", "true"))).single()
        }
        items.forEachIndexed { index, item ->
            val parts = listOf(value("/type", "\"Login\""), value("/name", "\"Item $index\""))
            account.write(place, item, time(10 + index), parts, alsoNames = private.take(index + 1).map { it.id })
        }
        account.rebuild()
        account.database.transaction {
            val store = account.store()
            val expected = store.scanPrivateNames()
            assertEquals(6, expected.values.sumOf { it.size })
            assertEquals(expected, store.namedInPrivatePart())
        }
    }

    private companion object {
        private fun time(index: Int): ULong = 1_794_960_000_000uL + index.toULong()

        /** A statement of the native account's tables. */
        val NATIVE_TABLE = Regex("\\bnative[A-Z]\\w*")

        /** Fewer statements than this would not be the questions of giving, a slice and an arrival. */
        const val MANY_STATEMENTS = 15
    }
}

/** Reference walk for the indexed query and its timing comparison. */
internal fun GiveQuestions.scanPrivateNames(): Map<ItemKey, Set<Id>> {
    val statements = statements()
    val holdings = giverState().holdings
    val out = LinkedHashMap<ItemKey, MutableSet<Id>>()
    chains()
        .filter { holdings.privatePartOf(holdings.collectionOfAuth(it.auth)) != null }
        .flatMap(::chain)
        .forEach { held ->
            naming(held.header.id)
                .filter { it.facts?.readable == true && holdings.privatePartOfHeader(it.header) == null }
                .forEach { out.getOrPut(statements.itemOf(it.header)) { LinkedHashSet() } += held.header.id }
        }
    return out
}

private fun NativeTestAccount.checkCutQueries(
    device: Id,
    person: Id,
    entry: Id,
) {
    val queries = database.nativeEntryQueries
    val writer = device.toByteArray()
    val owner = person.toByteArray()
    val authorities = queries.getCutAuthorities(accountId, writer, owner).executeAsList()
    assertEquals(listOf(collection), authorities.map(Id::of))
    val items = queries.getCutItems(accountId, listOf(entry.toByteArray())).executeAsList()
    val timers = queries.getReplacementItems(accountId, writer, owner).executeAsList()
    assertTrue(Id.of(items.single()) in timers.map { Id.of(checkNotNull(it.item)) })
    // The writer wrote one of the items twice: the timers' read gives each item once.
    val pairs = timers.map { Id.of(checkNotNull(it.collection)) to Id.of(checkNotNull(it.item)) }
    assertEquals(pairs.distinct(), pairs)
}
