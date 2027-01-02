package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.common.exception.NativeItemChangedException
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.nativeaccount.CountingDriver
import com.artemchep.keyguard.provider.nativeaccount.NATIVE_ACCOUNT_ROWS_MODEL
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountRows
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeConflictIndex
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.testNativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import com.artemchep.keyguard.provider.nativeaccount.text
import com.artemchep.keyguard.provider.nativeaccount.usecase.NativeModelUpgrade
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class NativeConflictIndexTest {
    @Test
    fun independentEditsDoNotCreateAConflict() {
        val a = firstDevice("A")
        val item = noteRow("Travel", notes = "Before")
        a.saved(NativeChange.NewItem(item))
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        a.saved(NativeChange.Parts(item.cipherId, listOf(NativePartChange.Set("/notes", text("A")))))
        b.saved(NativeChange.Parts(item.cipherId, listOf(NativePartChange.Set("/name", text("B")))))
        settle(listOf(a, b))
        assertTrue(a.index().isEmpty())
        assertTrue(b.index().isEmpty())
    }

    @Test
    fun resolvingOneOfSeveralFieldsKeepsOneItemUntilTheLastChoiceCommits() = runBlocking<Unit> {
        val a = firstDevice("A")
        val item = noteRow("Travel", notes = "Before")
        a.saved(NativeChange.NewItem(item))
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val id = item.cipherId
        a.saved(
            NativeChange.Parts(id, listOf(NativePartChange.Delete("/notes"))),
            NativeChange.View(id, listOf(NativePartChange.Set("/favorite", "true"))),
        )
        b.saved(
            NativeChange.Parts(id, listOf(NativePartChange.Set("/notes", text("B")))),
            NativeChange.View(id, listOf(NativePartChange.Set("/favorite", "false"))),
        )
        settle(listOf(a, b))
        val review = testNativeAccountSave(a.manager).review
        val fields = review.conflicts(a.accountId, id)
        assertEquals(setOf("/notes", "/favorite"), fields.map { it.path }.toSet())
        assertEquals(mapOf(id to 2L), a.index())
        assertEquals(a.index(), b.index())

        a.locked { db -> NativeAccountRows(db, a.store(), a.primitives).rebuildBatched(a.now) {} }
        assertEquals(mapOf(id to 2L), a.index())
        val note = review.conflicts(a.accountId, id).single { !it.view }
        review.resolve(a.accountId, note, note.alternatives.single { it.deleted }.entry)
        assertEquals(mapOf(id to 1L), a.index())
        a.checkAgainstRebuild()

        val favorite = review.conflicts(a.accountId, id).single()
        assertTrue(favorite.view)
        review.resolve(a.accountId, favorite, favorite.alternatives.first().entry)
        assertTrue(a.index().isEmpty())
        settle(listOf(a, b))
        assertTrue(b.index().isEmpty())
    }

    @Test
    fun upgradeBackfillsOnlyCommittedRowsWithoutChangingTheProtocol() = runBlocking<Unit> {
        val a = firstDevice("A")
        val id = conflictingNote(a)
        val token = a.token
        val oldModel = NATIVE_ACCOUNT_ROWS_MODEL - 1
        val queries = a.database.nativeItemConflictQueries
        a.locked { db ->
            queries.deleteByAccountId(a.accountId)
            a.store().recordRowsModel(oldModel)
            db.transaction {
                NativeAccountRows(db, a.store(), a.primitives).rebuild(a.now)
                assertEquals(mapOf(id to 1L), a.index())
                rollback()
            }
        }
        assertTrue(a.index().isEmpty())
        assertEquals(oldModel, a.store().rowsModel())
        val review = testNativeAccountSave(a.manager).review
        assertIs<NativeConflictIndex.Checking>(review.index(a.accountId).first())
        assertEquals(1, review.conflicts(a.accountId, id).size)
        val upgrade = NativeModelUpgrade(a.manager, testNativeCrypto, a.clock)
        upgrade.run(token)
        assertEquals(NATIVE_ACCOUNT_ROWS_MODEL, a.store().rowsModel())
        assertEquals(mapOf(id to 1L), a.index())
        val revision = a.cipher(id)?.dataRevCounter
        upgrade.run(token)
        assertEquals(revision, a.cipher(id)?.dataRevCounter)
        val upgraded = assertIs<NativeConflictIndex.Ready>(review.index(a.accountId).first())
        assertEquals(setOf(id), upgraded.items.keys)
        val current = a.database.accountQueries.getByAccountId(a.accountId).executeAsOne().data_
        assertEquals(token.format, assertIs<NativeAccountToken>(current).format)
        a.database.cipherQueries.deleteByCipherId(id)
        assertTrue(a.index().isEmpty())
    }

    @Test
    fun purgeAndDeviceRemovalWithdrawBothTheIndexAndReviewAccess() = runBlocking<Unit> {
        for (remove in listOf(false, true)) {
            val a = firstDevice("A")
            val id = conflictingNote(a)
            val review = testNativeAccountSave(a.manager).review
            val before = assertIs<NativeConflictIndex.Ready>(review.index(a.accountId).first())
            val target = before.items.getValue(id).target
            val seen = review.snapshot(a.accountId, target, refresh = false)
            if (remove) {
                assertIs<NativeHostAnswer.Signed>(a.removeDevice(a.device))
                assertIs<NativeConflictIndex.Restricted>(review.index(a.accountId, includeNames = true).first())
            } else {
                checkNotNull(a.testAccount).purge(listOf(checkNotNull(ItemIds.item(id))))
            }
            assertTrue(a.index().isEmpty())
            assertFalse(review.isCurrent(a.accountId, seen).first())
            assertFailsWith<NativeItemChangedException> { review.snapshot(a.accountId, target, refresh = true) }
        }
    }

    @Test
    fun theListAndIndicatorsDoNotOpenAnyAlternatives() = runBlocking<Unit> {
        val driver = CountingDriver(openDriver())
        val a = firstDevice("A", driver)
        val id = conflictingNote(a)
        val review = testNativeAccountSave(a.manager).review
        driver.payloadOpens = 0
        driver.headers = 0
        driver.inlinePayloads = 0
        driver.metadataLookups = 0
        driver.itemLookups = 0
        driver.fullRebuildReads = 0
        for (includeNames in listOf(false, true)) {
            val result = review.index(a.accountId, includeNames = includeNames).first()
            val row = assertIs<NativeConflictIndex.Ready>(result).items.getValue(id)
            assertEquals(if (includeNames) "Travel" else null, row.name)
            assertFalse("Travel" in result.toString())
        }
        assertEquals(0, driver.payloadOpens)
        assertEquals(0, driver.inlinePayloads)
        assertEquals(0, driver.headers)
        assertEquals(0, driver.metadataLookups)
        assertEquals(0, driver.itemLookups)
        assertEquals(0, driver.fullRebuildReads)
        assertTrue(review.conflicts(a.accountId, id).single().complete)
        assertTrue(driver.payloadOpens > 0)
    }

    @Test
    fun hiddenAndReadOnlyItemsInvalidateTheOpenReviewAndForbidStaleChoices() = runBlocking<Unit> {
        val a = firstDevice("A")
        val id = conflictingNote(a)
        val review = testNativeAccountSave(a.manager).review
        val account = a.accountId
        val summary = assertIs<NativeConflictIndex.Ready>(review.index(account).first())
        assertNull(summary.items.getValue(id).name)
        val updates = review.index(account, includeNames = true).produceIn(this)
        suspend fun next() = withTimeout(30.seconds) { updates.receive() }
        val row = assertIs<NativeConflictIndex.Ready>(next()).items.getValue(id)
        assertEquals(1, row.count)
        assertEquals("Travel", row.name)
        assertNull(row.collection)
        assertTrue(row.target.canEdit)
        val snapshot = review.snapshot(account, row.target, refresh = false)
        val field = snapshot.fields.single()
        val access = review.isCurrent(account, snapshot).produceIn(this)
        suspend fun current() = withTimeout(30.seconds) { access.receive() }
        assertTrue(current())

        val collections = a.database.collectionQueries
        val collection = a.locked { collections.getByCollectionId(row.target.collectionId).executeAsOne() }
        a.locked { collections.insert(collection.data_.copy(readOnly = true), account, row.target.collectionId) }
        assertFalse(current())
        val changed = assertIs<NativeConflictIndex.Ready>(next()).items.getValue(id)
        assertFalse(changed.target.canEdit)
        assertEquals(snapshot.fields, review.snapshot(account, changed.target, refresh = true).fields)
        assertFailsWith<NativeItemChangedException> { review.resolve(account, field, field.alternatives.first().entry) }

        a.locked { collections.insert(collection.data_.copy(hidePasswords = true), account, row.target.collectionId) }
        assertTrue(assertIs<NativeConflictIndex.Ready>(next()).items.isEmpty())
        assertFailsWith<NativeItemChangedException> { review.snapshot(account, row.target, refresh = true) }
        a.locked { collections.insert(collection.data_, account, row.target.collectionId) }
        assertTrue(current())
        assertEquals(row, assertIs<NativeConflictIndex.Ready>(next()).items.getValue(id))

        val profiles = a.database.profileQueries
        val profile = a.locked { profiles.getByAccountId(account).executeAsOne() }
        a.locked { profiles.insert(profile.data_.copy(hidden = true), account, profile.profileId) }
        assertFalse(current())
        assertIs<NativeConflictIndex.Restricted>(next())
        assertFailsWith<NativeItemChangedException> { review.snapshot(account, row.target, refresh = true) }
        assertFailsWith<NativeItemChangedException> { review.resolve(account, field, field.alternatives.first().entry) }
        updates.cancel()
        access.cancel()
    }

    private fun conflictingNote(a: SyncDevice): String {
        val item = noteRow("Travel", notes = "Before")
        a.saved(NativeChange.NewItem(item))
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        for (device in listOf(a, b)) {
            val edit = NativePartChange.Set("/notes", text(device.name))
            device.saved(NativeChange.Parts(item.cipherId, listOf(edit)))
        }
        settle(listOf(a, b))
        return item.cipherId
    }

    private fun SyncDevice.index() = database.nativeItemConflictQueries.getByAccountId(accountId)
        .executeAsList().associate { it.cipherId to it.fieldCount }
}
