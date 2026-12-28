package com.artemchep.keyguard.provider.nativeaccount

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pass.HeldHeader
import com.artemchep.keyguard.feature.nativeaccount.pass.rebuild
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountRows
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSave
import com.artemchep.keyguard.provider.nativeaccount.share.addItemWithFiles
import com.artemchep.keyguard.provider.nativeaccount.share.heldBlobs
import com.artemchep.keyguard.provider.nativeaccount.share.hostCreate
import com.artemchep.keyguard.provider.nativeaccount.share.hostGrant
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeChangedChains
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeHanding
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.handOverByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.settle
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A save never loads the account: a save of one part reads a number of headers bounded by the
 * item, whatever the account holds. Counted at the database, every row of `nativeEntry` a
 * query hands back.
 */
class NativeAccountSaveLocalityTest {
    @Test
    fun `a cold statement load reads the stored bytes only once`() {
        val driver = CountingDriver(openDriver())
        val account = newTestNativeAccount(driver = driver)
        driver.statementLoads = 0
        driver.statementLookups = 0
        assertTrue(account.store().statements().statements.size >= 3)
        assertEquals(1, driver.statementLoads)
        assertEquals(0, driver.statementLookups)
    }

    @Test
    fun `a wide entry reads its winning header once and checks each other collection once`() {
        val driver = CountingDriver(openDriver())
        val device = firstDevice(driver = driver, type = AccountType.Shareable)
        val collections = List(6) { device.hostCreate("Collection $it") }
        fun save(width: Int): Pair<Int, Int> {
            val row = noteRow("Measured").copy(
                fields = List(width) {
                    BitwardenCipher.Field("Field $it", "Value", type = BitwardenCipher.Field.Type.Text)
                },
            )
            device.saved(NativeChange.NewItem(row, collections.max().toString()))
            // Isolate projection from the cost of writing a longer chain on the second save.
            return device.locked { database ->
                val store = device.store()
                val all = rebuild(store.holdings())
                val id = checkNotNull(ItemIds.item(row.cipherId))
                val one = all.copy(items = all.items.filterKeys { it.item == id })
                assertEquals(1, one.items.size)
                driver.headers = 0
                driver.itemLookups = 0
                database.transaction { NativeAccountRows(database, store, device.primitives).writeOutcome(one) }
                driver.headers to driver.itemLookups
            }
        }
        val narrow = save(1)
        val wide = save(60)
        assertEquals(narrow, wide)
        // Its private view, plus one lookup per other collection.
        assertEquals(collections.size, wide.second)
        device.checkAgainstRebuild()
    }

    @Test
    fun `a batch of new items probes each other collection once`() {
        val driver = CountingDriver(openDriver())
        val device = firstDevice(driver = driver, type = AccountType.Shareable)
        val collections = List(6) { device.hostCreate("Collection $it") }
        val rows = List(32) { noteRow("Item $it") }
        device.saved(*rows.map { NativeChange.NewItem(it, collections.max().toString()) }.toTypedArray())
        device.locked { database ->
            val store = device.store()
            val all = rebuild(store.holdings())
            val ids = rows.map { ItemIds.item(it.cipherId) }.toSet()
            val batch = all.copy(items = all.items.filterKeys { it.item in ids })
            assertEquals(rows.size, batch.items.size)
            driver.itemLookups = 0
            database.transaction { NativeAccountRows(database, store, device.primitives).writeOutcome(batch) }
            assertEquals(rows.size + collections.size - 1, driver.itemLookups)
        }
        device.checkAgainstRebuild()
    }

    @Test
    fun `a deep item reads payload states and timers with its headers`() {
        val driver = CountingDriver(openDriver())
        val account = newTestNativeAccount(driver = driver)
        val row = noteRow("Measured")
        account.add(row)
        repeat(32) { account.saved(notes(row.cipherId, "Edit $it")) }
        // Measure the incremental save separately from the fixture's reference rebuild.
        val save = NativeSave(listOf(notes(row.cipherId, "Last")))
        driver.metadataLookups = 0
        account.counts(account.saver.save(account.database, account.accountId, save, account.now))
        assertTrue(driver.metadataLookups < 5, "Read metadata ${driver.metadataLookups} times")
        account.checkAgainstRebuild(account.now)
    }

    @Test
    fun `a note edit opens winning history in batches and falls back for a large value`() {
        val driver = CountingDriver(openDriver())
        val account = newTestNativeAccount(driver = driver)
        val id = loginRow("Measured").also { account.add(it) }.cipherId
        fun save(change: NativeChange) {
            val request = NativeSave(listOf(change))
            account.counts(account.saver.save(account.database, account.accountId, request, account.now))
        }
        repeat(70) { i ->
            val row = checkNotNull(account.cipher(id)).data_
            val next = row.copy(
                login = checkNotNull(row.login).copy(password = "fixture-$i", passwordRevisionDate = account.now),
                passwordHistory = row.passwordHistory + BitwardenCipher.Login.PasswordHistory(
                    password = "old-$i",
                    lastUsedDate = account.now,
                ),
            )
            val paths = setOf("/login/password", "/login/passwordRevisionDate", "/passwordHistory")
            save(NativeChange.Rows(row, next, paths))
        }
        driver.metadataLookups = 0
        driver.payloadOpens = 0
        driver.pointHeaders = 0
        driver.keyReads = 0
        val large = "x".repeat(8192)
        save(notes(id, large))
        assertTrue(driver.metadataLookups < 5, "Metadata reads: ${driver.metadataLookups}")
        assertTrue(driver.payloadOpens in 2..6, "Payload reads: ${driver.payloadOpens}")
        assertTrue(driver.pointHeaders < 12, "Header reads: ${driver.pointHeaders}")
        assertTrue(driver.keyReads < 12, "Key reads: ${driver.keyReads}")
        val result = checkNotNull(account.cipher(id)).data_
        assertEquals(70, result.passwordHistory.size)
        assertEquals(large, result.notes)
        account.checkAgainstRebuild(account.now)
    }

    @Test
    fun `received chain ends advance without scans and recover when a gap closes`() {
        val driver = CountingDriver(openDriver())
        val a = firstDevice()
        val b = pairDevice(a, "B", driver)
        settle(listOf(a, b))
        val handing = NativeHanding(b.primitives)
        val chains = NativeChangedChains(b.accountId)
        fun checkView(
            appended: List<HeldHeader>?,
            scans: Int,
        ) = b.locked { db ->
            db.transaction {
                val full = checkNotNull(handing.view(db, b.accountId, a.device, b.now))
                driver.endReads = 0
                val cached = checkNotNull(handing.viewAt(db, b.accountId, a.device, b.now, chains, appended))
                assertEquals(full.ends, cached.view.ends)
                assertEquals(scans, driver.endReads)
            }
        }
        repeat(3) {
            a.saved(NativeChange.NewItem(noteRow("Row $it")))
            val bundle = handOverByHand(a, b).bundles.single()
            checkView(checkNotNull(takeByHand(b, a, bundle).appended), if (it == 0) 1 else 0)
        }
        a.saved(NativeChange.NewItem(noteRow("Fourth")))
        val earlier = handOverByHand(a, b).bundles.single()
        a.saved(NativeChange.NewItem(noteRow("Fifth")))
        val both = handOverByHand(a, b).bundles.single()
        val later = both.copy(entries = both.entries.filterNot { it in earlier.entries })
        assertEquals(1, later.entries.size)
        // A missing predecessor leaves the entry in the inbox. No chain has changed yet.
        val waiting = takeByHand(b, a, later)
        assertTrue(b.inboxCount() > 0)
        assertEquals(emptyList(), waiting.appended)
        checkView(waiting.appended, 0)
        val filled = takeByHand(b, a, earlier)
        assertEquals(0L, b.inboxCount())
        assertEquals(null, filled.appended)
        checkView(filled.appended, 1)
    }

    @Test
    fun `a listing hint opens just one held payload per piece despite intervening edits`() {
        val driver = CountingDriver(openDriver())
        val host = firstDevice(driver = driver, type = AccountType.Shareable)
        val work = host.hostCreate("Work")
        val file = host.addItemWithFiles("File", work, "scan" to ByteArray(128))
        repeat(32) { host.saved(notes(file.cipherId, "Edit $it")) }
        host.locked {
            val store = host.store()
            val blob = Id.parseHex(host.heldBlobs().single())
            driver.payloadOpens = 0
            driver.metadataLookups = 0
            assertTrue(store.listedBlobSizes(blob).isNotEmpty())
            assertTrue(driver.payloadOpens in 1..2)
            assertEquals(0, driver.metadataLookups)
            val hint = checkNotNull(store.firstListing(blob, null) { true })
            driver.payloadOpens = 0
            repeat(16) { assertEquals(hint, host.store().firstListing(blob, hint) { true }) }
            assertEquals(16, driver.payloadOpens)
            assertEquals(null, store.firstListing(blob, hint) { false })
        }
    }

    @Test
    fun `a session reuses only a verified listing for the same entry and file`() {
        val driver = CountingDriver(openDriver())
        val host = firstDevice(driver = driver, type = AccountType.Shareable)
        val work = host.hostCreate("Work")
        host.addItemWithFiles("File", work, "a" to byteArrayOf(1), "b" to byteArrayOf(2))
        val (first, second) = host.heldBlobs().map(Id::parseHex)
        val snapshot = NativeAccountStore.BlobStatements(host.accountId)
        fun store() = host.store().also { snapshot.load(it) }
        host.locked { database ->
            database.transaction {
                val hint = checkNotNull(store().firstListing(first, null) { true })
                driver.payloadOpens = 0
                assertEquals(hint, store().firstListing(first, hint) { true })
                assertEquals(null, store().firstListing(first, hint) { false })
                assertEquals(0, driver.payloadOpens)
                assertEquals(hint, store().firstListing(second, hint) { true })
                assertEquals(1, driver.payloadOpens)
                database.nativeAccountStateQueries.raiseStateNumber(host.accountId)
                assertEquals(hint, store().firstListing(second, hint) { true })
                assertEquals(2, driver.payloadOpens)
            }
        }
    }

    @Test
    fun `one change shares chain reads but peers see only their own collections`() {
        val driver = CountingDriver(openDriver())
        val host = firstDevice(driver = driver, type = AccountType.Shareable)
        val common = host.hostCreate("Shared")
        val work = host.hostCreate("Work")
        val a = inviteGuest(host, "A")
        val b = inviteGuest(host, "B")
        host.hostGrant(common, a.person, GrantLevel.View)
        host.hostGrant(common, b.person, GrantLevel.View)
        host.hostGrant(work, a.person, GrantLevel.View)
        val row = noteRow("Shared")
        host.saved(NativeChange.NewItem(row, common.toString()), NativeChange.NewItem(noteRow("Work"), work.toString()))
        val handing = NativeHanding(host.primitives)
        val change = NativeChangedChains(host.accountId)
        fun ends(
            peer: Id,
            shared: NativeChangedChains? = change,
        ) = host.locked { db ->
            db.transactionWithResult {
                checkNotNull(handing.viewAt(db, host.accountId, peer, host.now, shared)).view.ends
            }
        }
        val expected = ends(b.device, null)
        driver.endReads = 0
        val full = ends(a.device)
        val reads = driver.endReads
        assertTrue(reads > 0)
        assertTrue(full != expected)
        assertEquals(expected, ends(b.device))
        assertEquals(reads, driver.endReads)
        host.saved(notes(row.cipherId, "New header"))
        assertEquals(ends(b.device, null), ends(b.device))
        host.hostGrant(work, b.person, GrantLevel.View)
        val current = ends(b.device, null)
        driver.endReads = 0
        assertEquals(current, ends(b.device))
        assertEquals(reads, driver.endReads)
    }

    @Test
    fun `a save of one part reads headers bounded by the item, not the account`() {
        val driver = CountingDriver(openDriver())
        val account = newTestNativeAccount(driver = driver)
        val small = readsOfOnePartSave(account, driver, items = 5)
        val large = readsOfOnePartSave(account, driver, items = 60)
        println("Headers read by a save of one part: $small with 5 other items, $large with 60.")
        assertEquals(small, large)
        assertTrue(small < 20, "A save of one part reads a few headers of its item, not $small.")
    }

    /** Adds [items] items of three entries each, then counts the headers a save of one part reads. */
    private fun readsOfOnePartSave(
        account: NativeTestAccount,
        driver: CountingDriver,
        items: Int,
    ): Int {
        repeat(items) { index ->
            val row = noteRow("Other $index")
            account.add(row)
            repeat(2) { account.saved(notes(row.cipherId, "$it")) }
        }
        val row = noteRow("Measured")
        account.add(row)
        account.saved(notes(row.cipherId, "a"))
        driver.headers = 0
        val save = NativeSave(listOf(notes(row.cipherId, "b")))
        account.counts(account.saver.save(account.database, account.accountId, save, account.now))
        val read = driver.headers
        account.checkAgainstRebuild(account.now)
        return read
    }
}

private fun notes(
    cipherId: String,
    notes: String,
) = NativeChange.Parts(cipherId, listOf(NativePartChange.Set("/notes", text(notes))))

/** TEST ONLY: counts entry rows, payload opens and folder lookups at the SQL driver. */
internal class CountingDriver(private val delegate: SqlDriver) : SqlDriver by delegate {
    var headers = 0
    var statementLoads = 0
    var statementLookups = 0
    var itemLookups = 0
    var endReads = 0
    var metadataLookups = 0
    var folderReads = 0
    var folderScans = 0
    var payloadOpens = 0
    var keyReads = 0
    var sealedHeaderReads = 0
    var askDeletes = 0
    var pointHeaders = 0
    var fullRebuildReads = 0
    var rebuildItemReads = 0
    var rebuildTimerReads = 0
    var inlineHeaders = 0
    var inlinePayloads = 0
    var changedFactWrites = 0
    var cipherRevisionUpdates = 0
    var cipherUpdates = 0
    var fullCipherReads = 0
    var viewUpdates = 0
    var timerResetBatches = 0
    var copyRowInserts = 0
    var copyChangeReads = 0
    var copyFlagReads = 0
    var copyChainJoins = 0
    var copyChainLookups = 0
    var rebuildChainPages = 0
    var revisionAdvances = 0

    /** `getRebuildCount`: the first read of `rebuildAdaptive`, which the reference check never makes. */
    var rebuildCostProbes = 0

    override fun execute(
        identifier: Int?,
        sql: String,
        parameters: Int,
        binders: (SqlPreparedStatement.() -> Unit)?,
    ): QueryResult<Long> {
        if ("DELETE FROM nativeAsk" in sql) askDeletes++
        if ("UPDATE nativeEntry SET readable" in sql) changedFactWrites++
        if ("UPDATE cipher SET dataRevCounter" in sql) cipherRevisionUpdates++
        if ("UPDATE cipher SET folderId" in sql) cipherUpdates++
        if ("UPDATE nativeView" in sql) viewUpdates++
        if ("UPDATE nativePayload" in sql && "rowid IN" in sql) timerResetBatches++
        if ("INSERT INTO nativeCopyRow" in sql) copyRowInserts++
        if ("UPDATE nativeAccountState SET revision = revision +" in sql) revisionAdvances++
        return delegate.execute(identifier, sql, parameters, binders)
    }

    override fun <R> executeQuery(
        identifier: Int?,
        sql: String,
        mapper: (SqlCursor) -> QueryResult<R>,
        parameters: Int,
        binders: (SqlPreparedStatement.() -> Unit)?,
    ): QueryResult<R> {
        countEntryReads(sql)
        countOtherReads(sql)
        countCopyReads(sql)
        if (FULL_ROWS.containsMatchIn(sql)) fullRebuildReads++
        if ("SELECT count(*) FROM (SELECT 1 FROM nativeEntry" in sql) rebuildCostProbes++
        val history = "LEFT JOIN nativePayload AS p" in sql
        if (history) rebuildItemReads++
        if ("SELECT rowid AS position, entryId, dueSince, dueRows, lastFoundDue" in sql) rebuildTimerReads++
        val counts = HEADERS.containsMatchIn(sql)
        return delegate.executeQuery(
            identifier = identifier,
            sql = sql,
            mapper = { cursor -> mapper(if (counts) CountingCursor(cursor, history) else cursor) },
            parameters = parameters,
            binders = binders,
        )
    }

    private fun countEntryReads(sql: String) {
        if ("FROM nativeStatement" in sql) {
            if (sql.trimEnd().endsWith("accountId == ?")) statementLoads++
            if (sql.trimEnd().endsWith("statementId == ?")) statementLookups++
        }
        if ("FROM nativeEntry" in sql && ("item == ?" in sql || "SELECT DISTINCT item" in sql)) itemLookups++
        if ("FROM nativeCountingEnd" in sql) endReads++
        if ("FROM nativePayload" in sql && ("SELECT state" in sql || "SELECT dueRows" in sql)) metadataLookups++
    }

    private fun countOtherReads(sql: String) {
        if ("FROM folder" in sql) {
            folderReads++
            if ("folderId == ?" !in sql) folderScans++
        }
        if ("p.bytes AS payload" in sql) payloadOpens++
        if ("SELECT secret" in sql && "FROM nativeKey" in sql) keyReads++
        if ("SELECT bytes" in sql && "FROM nativeEntry" in sql) sealedHeaderReads++
        if ("nativeEntry.bytes" in sql && "entryId == ?" in sql) pointHeaders++
        if ("cipher.data," in sql && "FROM cipher" in sql) fullCipherReads++
    }

    private fun countCopyReads(sql: String) {
        if ("SELECT rowid AS position, entryId, dev, auth, prev, gen, what, time" in sql) copyChangeReads++
        if ("e.rowid AS position, c.signed, c.payload" in sql) copyFlagReads++
        if ("LEFT JOIN nativeCopyEntry c" in sql) copyChainJoins++
        if ("SELECT DISTINCT dev, auth FROM nativeEntry NOT INDEXED" in sql) copyChainLookups++
        if ("SELECT rowid AS position, entryId, prev, gen, signed" in sql) rebuildChainPages++
    }

    private inner class CountingCursor(
        private val cursor: SqlCursor,
        private val history: Boolean,
    ) : SqlCursor by cursor {
        // The sealed columns of NativeEntry.getRebuildItem, after lastFoundDue.
        override fun getBytes(index: Int): ByteArray? = cursor.getBytes(index)?.also {
            if (history && index == 17) inlineHeaders++
            if (history && index == 18) inlinePayloads++
        }

        override fun next(): QueryResult<Boolean> = cursor.next().also { if (it.value) headers++ }
    }

    private companion object {
        // SQLDelight expands a wildcard into a list of table-qualified column names.
        val FULL_ROWS = Regex(
            """SELECT\s+(?:\*|\w+\.\w+, [^\n]+)\s+FROM\s+(nativeEntry|cipher|folder|collection)\s+WHERE\s+""" +
                """accountId\s*==?\s*\?(\s+ORDER BY entryId)?\s*$""",
        )
        val HEADERS = Regex("""FROM\s+nativeEntry\b(?!Names)""")
    }
}
