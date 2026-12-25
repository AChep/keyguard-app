package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.WritePlace
import com.artemchep.keyguard.provider.bitwarden.usecase.refreshTestCipher
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostSigner
import com.artemchep.keyguard.provider.nativeaccount.save.NativeWorkedOut
import com.artemchep.keyguard.provider.nativeaccount.store.NativeRebuildBudget
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

class NativePrivateRebuildTest {
    private val driver = CountingDriver(openDriver())
    private val account = newTestNativeAccount(driver = driver)
    private val place = WritePlace.Collection(account.collection)
    private val at = TEST_NOW + 2.days
    private var clock = TEST_NOW.toEpochMilliseconds().toULong()

    @Test
    fun unchangedRowsOnlyAdvanceRevisionsAndStaleColumnsAreRepaired() {
        val item = newItemId()
        val id = ItemIds.text(item)
        account.write(place, item, clock++, login("Current"))
        account.rebuild()
        val before = checkNotNull(account.cipher(id))
        driver.fullCipherReads = 0
        driver.viewUpdates = 0
        account.rows().rebuildBatched(at) {}
        assertEquals(0, driver.fullCipherReads)
        assertEquals(0, driver.viewUpdates)
        assertEquals(0, driver.cipherUpdates)
        assertEquals(1, driver.cipherRevisionUpdates)
        // The visible collection draws the first revision of the pass.
        assertEquals(before.copy(dataRevCounter = before.dataRevCounter + 2), account.cipher(id))

        // The serialized model alone cannot tell whether the indexed columns or view agree.
        driver.execute(null, "UPDATE cipher SET folderId = 'stale'", 0)
        driver.execute(null, "UPDATE nativeView SET folderId = 'stale'", 0)
        compare()
        assertNull(account.cipher(id)?.folderId)
        driver.execute(null, "UPDATE cipher SET updatedAt = NULL", 0)
        compare()
        assertEquals(before.updatedAt, checkNotNull(account.cipher(id)).updatedAt)

        account.write(place, item, clock++, listOf(value("/name", text("Changed"))))
        compare()
        assertEquals("Changed", account.cipher(id)?.data_?.name)
    }

    @Test
    fun anotherAccountsCipherKeepsItsDataAndRevision() {
        val other = newTestNativeAccount(name = "Other", driver = driver, schema = false)
        val item = newItemId()
        val id = ItemIds.text(item)
        other.write(WritePlace.Collection(other.collection), item, clock++, login("Theirs"))
        other.rebuild()
        val theirs = checkNotNull(other.cipher(id))
        val state = account.database.nativeAccountStateQueries.getByAccountId(account.accountId)
        val revision = state.executeAsOne().revision
        account.write(place, item, clock++, login("Ours"))
        compare()
        assertEquals(theirs, other.cipher(id))
        // Only the collection drew a revision.
        assertEquals(revision + 1, state.executeAsOne().revision)
    }

    @Test
    fun onlyVisibleOwnersDrawRevisionsAndLosingViewsStayOutOfFolders() {
        val (low, high) = listOf(account.collection, account.createCollection()).sorted()
        val lower = WritePlace.Collection(low)
        val higher = WritePlace.Collection(high)
        val shared = newItemId()
        val fallback = newItemId()
        account.write(higher, shared, clock++, login("Hidden"))
        account.write(higher, fallback, clock++, login("Fallback"))
        account.write(lower, shared, clock++, login("Owner"))
        account.write(lower, fallback, clock++, listOf(value("/type", text("Unknown"))))
        account.write(lower, newItemId(), clock++, login("Missing"), withPayload = false)
        val losingView = ItemIds(account.primitives).view(high, shared)
        account.write(WritePlace.PrivatePart, losingView, clock++, listOf(value("/name", text("View"))))
        account.write(WritePlace.PrivatePart, newItemId(), clock++, listOf(value("/name", text("Folder"))))

        val state = account.database.nativeAccountStateQueries.getByAccountId(account.accountId)
        val first = state.executeAsOne().revision
        compare()
        // Two collection names, one folder, then the lower and higher collection's visible items.
        assertEquals(1L, account.count("folder"))
        val owner = checkNotNull(account.cipher(ItemIds.text(shared)))
        val other = checkNotNull(account.cipher(ItemIds.text(fallback)))
        assertEquals("Owner", owner.data_.name)
        assertEquals("Fallback", other.data_.name)
        assertEquals(first + 4, owner.dataRevCounter)
        assertEquals(first + 5, other.dataRevCounter)
        assertEquals(first + 5, state.executeAsOne().revision)
    }

    @Test
    fun ownersFoldersViewsAndTimersMatchTheReference() {
        val (low, high) = listOf(account.collection, account.createCollection()).sorted()
        val folder = newItemId()
        val personal = WritePlace.PrivatePart
        account.write(personal, folder, clock++, listOf(value("/name", text("Personal"))))
        account.write(place, ItemIds.CollectionItem, clock++, listOf(value("/name", text("Collection"))))
        val shared = newItemId()
        for (collection in listOf(high, low)) {
            val target = WritePlace.Collection(collection)
            account.write(target, shared, clock++, login("Original"))
            account.write(target, shared, clock++, login("Current"))
            val view = ItemIds(account.primitives).view(collection, shared)
            val filed = listOf(value("/favorite", "true"), value("/folderId", text(ItemIds.text(folder))))
            account.write(personal, view, clock++, filed)
        }
        val missing = Id.of(ByteArray(32) { 1 })
        account.write(place, newItemId(), clock++, login("Missing"), withPayload = false, alsoNames = listOf(missing))
        repeat(4) { account.write(place, newItemId(), clock++, login("Item $it")) }
        account.rebuild()
        assertTrue(account.count("nativeAsk") == 2L)
        driver.execute(null, "UPDATE nativeAccountState SET rowsModel = -1", 0)
        driver.execute(null, "UPDATE nativeEntry SET readable = NULL, collection = NULL", 0)
        driver.execute(null, "DELETE FROM nativeAsk", 0)
        compare()
        val cipher = checkNotNull(account.cipher(ItemIds.text(shared))).data_
        assertEquals(setOf(low.toString()), cipher.collectionIds)
        assertEquals(ItemIds.text(folder), cipher.folderId)
        assertTrue(cipher.favorite)
        assertEquals(2L, account.count("nativeAsk"))
        account.purgeRows(listOf(ItemIds.text(shared)), at)
        assertEquals(setOf(high.toString()), account.cipher(ItemIds.text(shared))?.data_?.collectionIds)
        account.checkAgainstRebuild(at)
        account.write(personal, folder, clock++, emptyList(), deleted = listOf("/name"))
        compare()
        assertEquals(0L, account.count("folder"))
        assertEquals(setOf(high.toString()), account.cipher(ItemIds.text(shared))?.data_?.collectionIds)
    }

    @Test
    fun undecodedRowsAreUntouchedAndNullPlacementsAreRepaired() {
        val headers = List(6) { account.write(place, newItemId(), clock++, login("Item $it")).single() }
        fun change(
            index: Int,
            columns: String,
        ) {
            driver.execute(null, "UPDATE nativeEntry SET $columns WHERE entryId = ?", 1) {
                bindBytes(0, headers[index].id.toByteArray())
            }
        }
        change(0, "collection = NULL, readable = NULL")
        change(1, "what = NULL, collection = dev, readable = NULL")
        change(2, "auth = dev")
        change(3, "item = NULL")
        change(4, "time = NULL")
        change(5, "signed = NULL")
        compare()
        assertEquals("Void", account.verdict(headers.last().id))
    }

    @Test
    fun cancellationAtEveryBoundaryRollsBackFactsAsksAndRows() {
        val headers = List(4) { account.write(place, newItemId(), clock++, login("Item $it")).single() }
        // Leave a gap at the start so cancellation also exercises deferred revision updates.
        account.database.nativePayloadQueries.deleteByEntryId(account.accountId, headers.minOf { it.id }.toByteArray())
        driver.execute(null, "UPDATE nativeEntry SET readable = NULL, whole = NULL, verdict = NULL", 0)
        driver.execute(null, "UPDATE nativeAccountState SET rowsModel = -1", 0)
        val before = account.rebuildSnapshot()
        var checkpoints = 0
        account.database.transaction {
            account.rows().rebuildBatched(at) { checkpoints++ }
            rollback()
        }
        assertTrue(checkpoints > 4)
        for (stop in 1..checkpoints) {
            var step = 0
            assertFailsWith<CancellationException> {
                account.rows().rebuildBatched(at) {
                    if (++step == stop) throw CancellationException("Cancelled at $stop")
                }
            }
            assertEquals(before, account.rebuildSnapshot(), "Cancelled at $stop")
        }
        compare()
    }

    @Test
    fun pageBoundariesPreserveLinksAndByIdRows() {
        account.database.transaction {
            val headers = List(513) { account.write(place, newItemId(), clock++, login("Page $it")).single() }
                .sortedBy { it.id }
            // Force the reads and revisions into opposite orders across three batches.
            headers.forEachIndexed { slot, header ->
                driver.execute(null, "UPDATE nativeEntry SET rowid = ? WHERE entryId = ?", 2) {
                    bindLong(0, -1L - slot)
                    bindBytes(1, header.id.toByteArray())
                }
            }
            account.database.nativePayloadQueries.deleteByEntryId(account.accountId, headers.first().id.toByteArray())
        }
        val unread = account.write(place, newItemId(), clock++, login("Unopened"), withPayload = false).single()
        driver.execute(null, "UPDATE nativeEntry SET what = NULL WHERE entryId = ?", 1) {
            bindBytes(0, unread.id.toByteArray())
        }
        driver.execute(null, "UPDATE nativeEntry SET verdict = NULL, readable = NULL", 0)
        driver.rebuildItemReads = 0
        driver.changedFactWrites = 0
        compare()
        assertEquals(1L, account.count("nativeAsk"))
        assertEquals(512L, account.count("cipher"))
        // All 512 rows were inserted in this run. Every revision update repairs the leading gap.
        assertEquals(512, driver.cipherRevisionUpdates)
        assertEquals(3, driver.rebuildItemReads)
        assertEquals(1, driver.changedFactWrites)
        assertNull(account.verdict(unread.id))
        driver.changedFactWrites = 0
        account.rows().rebuildBatched(at) {}
        assertEquals(0, driver.changedFactWrites)
    }

    @Test
    fun malformedChangeRollsBackTheEarlierChainUpdates() {
        account.write(place, newItemId(), clock++, login("Malformed"))
        driver.execute(null, "UPDATE nativeEntry SET what = '{', readable = NULL, collection = NULL", 0)
        val before = account.rebuildSnapshot()
        assertFailsWith<SerializationException> { account.rows().rebuildBatched(at) {} }
        assertEquals(before, account.rebuildSnapshot())
    }

    @Test
    fun headroomChoosesTheLoadingStrategyWithoutChangingTheResult() {
        repeat(5) { account.write(place, newItemId(), clock++, login("Item $it"), withPayload = it != 1) }
        val roomy = NativeRebuildBudget(Long.MAX_VALUE)
        val tight = NativeRebuildBudget(0)
        assertEquals(32L * 1024 * 1024, roomy.batchBytes)
        assertEquals(8L * 1024 * 1024, tight.batchBytes)
        assertEquals(tight.batchBytes, NativeRebuildBudget(null).batchBytes)
        assertEquals(16L * 1024 * 1024, NativeRebuildBudget(40L * 1024 * 1024).batchBytes)
        driver.fullRebuildReads = 0
        val expected = account.database.transactionWithResult {
            account.rows().rebuildAdaptive(at, roomy)
            assertTrue(driver.fullRebuildReads > 0)
            rollback(account.rebuildSnapshot())
        }
        driver.fullRebuildReads = 0
        account.database.transaction { account.rows().rebuildAdaptive(at, tight) }
        assertEquals(0, driver.fullRebuildReads)
        assertEquals(expected, account.rebuildSnapshot())
    }

    @Test
    fun largePayloadPreventsAFullLoadEvenWithFewHeaders() {
        account.write(place, newItemId(), clock++, login("Payload"))
        val budget = NativeRebuildBudget(null)
        assertTrue(budget.fitsInMemory(account.database, account.accountId))
        account.database.transaction {
            driver.execute(null, "UPDATE nativePayload SET bytes = zeroblob(2097152)", 0)
            assertTrue(!budget.fitsInMemory(account.database, account.accountId))
            rollback()
        }
    }

    private fun compare() {
        val expected = account.database.transactionWithResult {
            account.rows().rebuild(at)
            rollback(account.rebuildSnapshot())
        }
        driver.fullRebuildReads = 0
        account.rows().rebuildBatched(at) {}
        assertEquals(0, driver.fullRebuildReads)
        val actual = account.rebuildSnapshot()
        for ((key, rows) in expected) assertEquals(rows, actual[key], key)
    }
}

class NativePagedRebuildTest {
    @Test
    fun reverseHistoryPreservesAsksTimerOnsetsAndRevisionsAcrossPages() {
        val driver = CountingDriver(openDriver())
        val account = newTestNativeAccount(driver = driver)
        val place = WritePlace.Collection(account.collection)
        val at = TEST_NOW + 2.days
        val item = newItemId()
        var clock = TEST_NOW.toEpochMilliseconds().toULong()
        account.write(place, item, clock++, login("Initial"))
        repeat(257) { account.write(place, item, clock++, listOf(value("/name", text("Edit $it")))) }
        account.write(
            place,
            item,
            clock,
            listOf(value("/notes", text("Missing"))),
            withPayload = false,
            alsoNames = listOf(Id.of(ByteArray(32) { 7 })),
        )
        // Whitespace changes the budget estimate without changing the signed values.
        driver.execute(null, "UPDATE nativeEntry SET rowid = -rowid, what = what || printf('%4096s', '')", 0)
        driver.execute(
            null,
            """UPDATE nativePayload SET dueSince = 1, dueRows = '{"Replaced":1}', lastFoundDue = 2""",
            0,
        )
        val budget = NativeRebuildBudget(0)
        val before = account.rebuildSnapshot()
        val expected = account.database.transactionWithResult {
            account.rows().rebuild(at)
            rollback(account.rebuildSnapshot())
        }
        driver.rebuildTimerReads = 0
        assertFailsWith<CancellationException> {
            account.rows().rebuildBatched(at, budget) {
                if (driver.rebuildTimerReads == 1) throw CancellationException()
            }
        }
        assertEquals(before, account.rebuildSnapshot())
        driver.rebuildTimerReads = 0
        driver.rebuildItemReads = 0
        account.rows().rebuildBatched(at, budget) {}
        assertEquals(2, driver.rebuildTimerReads)
        assertEquals(2, driver.rebuildItemReads)
        assertEquals(expected, account.rebuildSnapshot())
        assertEquals(2L, account.count("nativeAsk"))
        assertEquals("Edit 256", account.cipher(ItemIds.text(item))?.data_?.name)

        // The statement pass has no complete history estimate, and must still page.
        driver.rebuildTimerReads = 0
        account.purgeRows(listOf(ItemIds.text(item)), at)
        assertEquals(2, driver.rebuildTimerReads)
        account.checkAgainstRebuild(at)
    }
}

class NativeRebuildPayloadTest {
    private val driver = CountingDriver(openDriver())
    private val account = newTestNativeAccount(driver = driver)
    private val place = WritePlace.Collection(account.collection)
    private var clock = TEST_NOW.toEpochMilliseconds().toULong()

    @Test
    fun localStrengthSurvivesAnUnchangedPasswordOnly() {
        val item = newItemId()
        val id = ItemIds.text(item)
        account.write(place, item, clock++, login("Login") + value("/login/password", text("first")))
        account.rebuild()
        val revision = checkNotNull(account.cipher(id)).dataRevCounter
        val strength = BitwardenCipher.Login.PasswordStrength(password = "first", crackTimeSeconds = 10, version = 1)
        account.workedOut(NativeWorkedOut(id, revision, strength))
        rebuildAndCheck()
        assertEquals(strength, account.cipher(id)?.data_?.login?.passwordStrength)

        account.write(place, item, clock++, listOf(value("/login/password", text("second"))))
        rebuildAndCheck()
        val login = checkNotNull(account.cipher(id)?.data_?.login)
        assertEquals("second", login.password)
        assertNull(login.passwordStrength)
    }

    @Test
    fun localMetadataSurvivesAnUnchangedKeyOnly() {
        val item = newItemId()
        val id = ItemIds.text(item)
        val key = refreshTestCipher(id = id)
        val material = checkNotNull(key.gpgKey)
        val metadata = checkNotNull(material.metadata)
        account.add(key.copy(gpgKey = material.copy(metadata = null)))
        val revision = checkNotNull(account.cipher(id)).dataRevCounter
        account.workedOut(NativeWorkedOut(id, revision, gpgKeyMetadata = metadata))
        rebuildAndCheck()
        assertEquals(metadata, account.cipher(id)?.data_?.gpgKey?.metadata)

        val changed = value("/gpgKey", """{"publicKeyArmored":"other","fingerprint":"ABCD"}""")
        account.write(place, item, clock++, listOf(changed))
        rebuildAndCheck()
        val next = checkNotNull(account.cipher(id)?.data_?.gpgKey)
        assertEquals("ABCD", next.fingerprint)
        assertNull(next.metadata)
    }

    private fun rebuildAndCheck() {
        account.rows().rebuildBatched(TEST_NOW) {}
        account.checkAgainstRebuild(TEST_NOW)
    }

    @Test
    fun smallWinnersShareTheHistoryReadAndLargeOrPreviouslyDueOnesUseTheFallback() {
        val item = newItemId()
        account.write(place, item, clock++, login("Small"))
        val prior = account.write(place, item, clock++, listOf(value("/notes", text("Notes")))).single()
        val large = newItemId()
        account.write(place, large, clock++, login("Large") + value("/notes", text("a".repeat(4096))))
        account.write(place, newItemId(), clock++, login("Missing"), withPayload = false)
        val view = ItemIds(account.primitives).view(account.collection, item)
        account.write(WritePlace.PrivatePart, view, clock++, listOf(value("/favorite", "true")))
        driver.execute(null, "UPDATE nativePayload SET dueSince = 1 WHERE entryId = ?", 1) {
            bindBytes(0, prior.id.toByteArray())
        }
        driver.payloadOpens = 0
        account.rows().rebuildBatched(TEST_NOW) {}
        // Large, previously due, and the private view (read separately from the cipher).
        assertEquals(3, driver.payloadOpens)
        val cipher = checkNotNull(account.cipher(ItemIds.text(item))).data_
        assertTrue(cipher.favorite)
        assertEquals("Notes", cipher.notes)
        assertEquals("a".repeat(4096), account.cipher(ItemIds.text(large))?.data_?.notes)
        account.checkAgainstRebuild(TEST_NOW)
        driver.payloadOpens = 0
        account.rows().rebuildBatched(TEST_NOW) {}
        assertEquals(2, driver.payloadOpens)
    }

    @Test
    fun onlyTheFolderAndCipherPrefetchValuesWhileTheViewStillProducesAsks() {
        val item = newItemId()
        val view = ItemIds(account.primitives).view(account.collection, item)
        val folder = newItemId()
        account.write(place, item, clock++, login("Visible"))
        account.write(WritePlace.PrivatePart, folder, clock++, listOf(value("/name", text("Folder"))))
        account.write(WritePlace.PrivatePart, view, clock++, listOf(value("/favorite", "true")))
        account.write(
            WritePlace.PrivatePart,
            view,
            clock++,
            listOf(value("/folderId", text(ItemIds.text(folder)))),
            withPayload = false,
            alsoNames = listOf(Id.of(ByteArray(32) { 3 })),
        )
        driver.inlineHeaders = 0
        driver.inlinePayloads = 0
        account.rows().rebuildBatched(TEST_NOW) {}
        assertEquals(2, driver.inlineHeaders)
        assertEquals(2, driver.inlinePayloads)
        assertTrue(checkNotNull(account.cipher(ItemIds.text(item))).data_.favorite)
        assertEquals(2L, account.count("nativeAsk"))
        account.checkAgainstRebuild(TEST_NOW)
    }

    @Test
    fun cachedBytesStillHaveToMatchTheirHeaderAndAreDiscardedAfterFailure() {
        val item = newItemId()
        val id = account.write(place, item, clock++, login("Small")).single().id
        val rows = account.rows()
        driver.payloadOpens = 0
        account.database.transaction {
            driver.execute(null, "UPDATE nativePayload SET bytes = zeroblob(32) WHERE entryId = ?", 1) {
                bindBytes(0, id.toByteArray())
            }
            rows.rebuildBatched(TEST_NOW) {}
            assertNull(account.cipher(ItemIds.text(item)))
            assertEquals(0, driver.payloadOpens)
            account.checkAgainstRebuild(TEST_NOW)
            rollback()
        }
        rows.rebuildBatched(TEST_NOW) {}
        assertEquals("Small", account.cipher(ItemIds.text(item))?.data_?.name)
    }
}

class NativePurgeRebuildTest {
    private val driver = CountingDriver(openDriver())
    private val account = newTestNativeAccount(driver = driver)
    private val place = WritePlace.Collection(account.collection)
    private val at = TEST_NOW + 2.days
    private var clock = TEST_NOW.toEpochMilliseconds().toULong()

    @Test
    fun signedPurgeOnlyRevisitsItsItemsWhenTheRowsAreCurrent() {
        val items = List(3) {
            val item = newItemId()
            account.write(place, item, clock++, login("Item $it"))
            ItemIds.text(item)
        }
        account.rebuild()
        val survivor = account.read(items.last())
        driver.fullRebuildReads = 0
        driver.rebuildItemReads = 0
        account.purgeRows(items.take(2), at)
        assertEquals(0, driver.fullRebuildReads)
        assertEquals(2, driver.rebuildItemReads)
        assertEquals(survivor.revision, account.read(items.last()).revision)
        items.take(2).forEach { assertNull(account.cipher(it)) }
        account.checkAgainstRebuild(at)

        driver.execute(null, "UPDATE nativeAccountState SET rowsModel = -1", 0)
        driver.fullRebuildReads = 0
        account.purgeRows(listOf(items.last()), at)
        assertTrue(driver.fullRebuildReads > 0)
        assertNull(account.cipher(items.last()))
        account.checkAgainstRebuild(at)
    }

    @Test
    fun signedPurgeRebuildsIfTheStatementCanAffectAHeader() {
        val item = newItemId()
        account.write(place, item, clock++, login("Removed"))
        val header = account.write(place, newItemId(), clock++, login("Waiting")).single()
        val id = account.purge(listOf(item)).statement.id
        driver.execute(null, "UPDATE nativeEntry SET auth = ?, collection = NULL WHERE entryId = ?", 2) {
            bindBytes(0, id.toByteArray())
            bindBytes(1, header.id.toByteArray())
        }
        driver.fullRebuildReads = 0
        account.database.transaction { account.rows().rebuildAfterStatements(at, listOf(id)) }
        assertTrue(driver.fullRebuildReads > 0)
        account.checkAgainstRebuild(at)
    }
}

private fun NativeTestAccount.purgeRows(
    items: List<String>,
    at: Instant,
) {
    val seed = draft.secrets.personSigningSeed.copyOf()
    try {
        val result = NativeHostSigner(testNativeCrypto)
            .purge(database, accountId, items.map(::read), seed, at)
        assertTrue(result is NativeHostAnswer.Signed)
    } finally {
        seed.fill(0)
    }
}

private fun login(name: String) = listOf(value("/type", text("Login")), value("/name", text(name)))
