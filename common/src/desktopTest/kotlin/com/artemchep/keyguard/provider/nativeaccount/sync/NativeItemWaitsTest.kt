package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.DItemWaits
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeSyncHeadline
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.nativeSyncHeadline
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.outgoingTo
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.codec.Ask
import com.artemchep.keyguard.feature.nativeaccount.codec.AskKind
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.item.Shown
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.pass.answerItem
import com.artemchep.keyguard.feature.nativeaccount.write.WritePlace
import com.artemchep.keyguard.provider.keyguard.session.SerializedTestDatabaseManager
import com.artemchep.keyguard.provider.keyguard.transport.RelayHoldState
import com.artemchep.keyguard.provider.nativeaccount.NativeTestAccount
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.loginRow
import com.artemchep.keyguard.provider.nativeaccount.newItemId
import com.artemchep.keyguard.provider.nativeaccount.newTestNativeAccount
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import com.artemchep.keyguard.provider.nativeaccount.text
import com.artemchep.keyguard.provider.nativeaccount.value
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class NativeItemWaitsTest {
    @Test
    fun missingValuePreventsInSyncUntilTheReplyArrives() = runBlocking<Unit> {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val item = noteRow("Travel", notes = "old note")
        a.saved(NativeChange.NewItem(item))
        settle(listOf(a, b))
        assertEquals("old note", b.cipher(item.cipherId)?.data_?.notes)

        val edit = NativePartChange.Set("/notes", text("new note"))
        a.saved(NativeChange.Parts(item.cipherId, listOf(edit)))
        handOverByHand(a, b).bundles.forEach { bundle ->
            takeByHand(b, a, bundle.copy(entries = bundle.entries.map { it.copy(payload = null) }))
        }
        assertEquals("Travel", b.cipher(item.cipherId)?.data_?.name)
        assertNull(b.cipher(item.cipherId)?.data_?.notes)
        val asks = b.locked { b.store().notReceived() }.map { Ask(AskKind.Payload, it) }
        assertTrue(asks.isNotEmpty())
        val status = b.syncStatus()
        val changes = status.status(b.accountId).map { it.itemWaits }.distinctUntilChanged().produceIn(this)
        val seen = status.await(b) { true }
        assertEquals(seen.itemWaits, withTimeout(30.seconds) { changes.receive() })
        assertTrue(seen.inbox.isEmpty())
        assertTrue(seen.outgoingTo(setOf(a.device)).isEmpty())
        // The fixture has no real relay. Simulate only a running open link.
        val opened = seen.copy(running = true, relay = RelayHoldState.Open(self = "B"))
        val headline = nativeSyncHeadline(
            snapshot = opened,
            stopped = false,
            tooOld = false,
            hasPeers = true,
            outgoing = opened.outgoingTo(setOf(a.device)),
        )
        val waiting = DItemWaits.Waiting(1, false, true, false)
        assertEquals(waiting, seen.itemWaits)
        assertEquals(NativeSyncHeadline.ItemsWaiting(waiting), headline)
        handOverByHand(a, b, asks).bundles.forEach { takeByHand(b, a, it, asks.toSet()) }
        assertTrue(b.locked { b.store().notReceived() }.isEmpty())
        assertEquals("new note", b.cipher(item.cipherId)?.data_?.notes)
        assertEquals(DItemWaits.None, withTimeout(30.seconds) { changes.receive() })
        changes.cancel()
        val complete = opened.copy(itemWaits = DItemWaits.None)
        assertEquals(NativeSyncHeadline.InSync, nativeSyncHeadline(complete, false, false, true, emptyList()))
    }

    @Test
    fun aPasswordIsUnavailableUntilItsNewValueArrivesAndTheLoginStaysOpen() = runBlocking<Unit> {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val login = loginRow("Home Wi-Fi", password = "old")
        a.saved(NativeChange.NewItem(login))
        settle(listOf(a, b))
        val previous = assertNotNull(b.cipher(login.cipherId))
        assertEquals("old", previous.data_.login?.password)
        val edit = NativePartChange.Set("/login/password", text("new"))
        a.saved(NativeChange.Parts(login.cipherId, listOf(edit)))
        handOverByHand(a, b).bundles.forEach { bundle ->
            takeByHand(b, a, bundle.copy(entries = bundle.entries.map { it.copy(payload = null) }))
        }

        val row = assertNotNull(b.cipher(login.cipherId))
        val collection = row.data_.collectionIds.single()
        assertEquals("me", row.data_.login?.username)
        assertNull(row.data_.login?.password)
        val waits = b.syncStatus().itemWaits
        val summary = waits.items(b.accountId).first()
        assertEquals("Home Wi-Fi", summary.items.single().name)
        val stale = waits.detail(b.accountId, login.cipherId, collection, revision = previous.dataRevCounter)
        assertNull(stale.first())
        val changes = waits.detail(b.accountId, login.cipherId, collection).produceIn(this)
        val details = withTimeout(30.seconds) { changes.receive() }
        assertEquals(setOf("/login/password"), details?.missing)
        val asks = b.locked { b.store().notReceived() }.map { Ask(AskKind.Payload, it) }
        handOverByHand(a, b, asks).bundles.forEach { takeByHand(b, a, it, asks.toSet()) }
        assertNull(withTimeout(30.seconds) { changes.receive() })
        changes.cancel()
        assertTrue(waits.canOpen(b.accountId, login.cipherId, collection).first())
        assertEquals("new", b.cipher(login.cipherId)?.data_?.login?.password)
    }

    @Test
    fun aReadableNoteWithAnEarlierDependency() = runBlocking<Unit> {
        val account = newTestNativeAccount()
        val place = WritePlace.Collection(account.collection)
        val item = newItemId()
        val missing = Id.of(ByteArray(32) { 15 })
        account.write(
            place,
            item,
            1_794_960_000_000uL,
            listOf(value("/type", "\"SecureNote\""), value("/name", "\"Travel\"")),
        )
        account.write(
            place,
            item,
            1_794_960_001_000uL,
            listOf(value("/notes", "\"Current note\"")),
            alsoNames = listOf(missing),
        )
        account.rebuild()
        account.database.transaction {
            val store = account.store()
            val row = account.database.cipherQueries.getByCipherId(ItemIds.text(item)).executeAsOne()
            assertEquals("Current note", row.data_.notes)
            assertTrue(store.notReceived().isEmpty())
            assertEquals(setOf(missing), store.lacking()[ItemKey(account.collection, item)])
        }
        val waits = NativeItemWaits(SerializedTestDatabaseManager(account.database), testNativeCrypto)
        assertEquals(DItemWaits.Waiting(1, false, false, false), waits.summary(account.accountId).first())
        val detail = waits.detail(account.accountId, ItemIds.text(item), account.collection.toString()).first()
        assertEquals(NativeWaitingDetail(emptySet(), emptySet(), earlier = true), detail)
    }

    @Test
    fun waitingRecordsFieldsAndVisibleItemsHaveDifferentCounts() = runBlocking<Unit> {
        val account = newTestNativeAccount()
        val place = WritePlace.Collection(account.collection)
        val item = newItemId()
        val unplaced = newItemId()
        val view = ItemIds(account.primitives).view(account.collection, item)
        val t = 1_794_960_000_000uL
        account.write(place, item, t, listOf(value("/type", "\"Login\""), value("/name", "\"Home\"")))
        account.write(
            place,
            item,
            t + 1uL,
            listOf(value("/notes", "\"Current note\""), value("/login/username", "\"home\"")),
            withPayload = false,
        )
        account.write(
            WritePlace.PrivatePart,
            view,
            t + 2uL,
            listOf(value("/favorite", "true")),
            withPayload = false,
        )
        account.write(place, unplaced, t + 3uL, listOf(value("/type", "\"Login\"")), withPayload = false)
        account.write(place, unplaced, t + 4uL, listOf(value("/name", "\"Waiting\"")))
        account.rebuild()
        account.database.transaction {
            val store = account.store()
            val fields = answerItem(store, ItemKey(account.collection, item)).fields.values
            val missing = fields.mapNotNull { it.shown as? Shown.NotReceived }
            assertEquals(2, missing.size)
            val requests = account.database.nativeAskQueries.getByKind(account.accountId, "payload").executeAsList()
            val ids = requests.map { Id.of(it.item) }.toSet()
            assertEquals(setOf(item, view, unplaced), ids)
            val mapping = account.database.nativeViewQueries.getByViewId(account.accountId, view.toByteArray())
                .executeAsOne()
            assertEquals(item, Id.of(mapping.item))
            val ciphers = account.database.cipherQueries
            assertEquals("Home", ciphers.getByCipherId(ItemIds.text(item)).executeAsOne().data_.name)
            assertNull(ciphers.getByCipherId(ItemIds.text(unplaced)).executeAsOneOrNull())
        }
        val waits = NativeItemWaits(SerializedTestDatabaseManager(account.database), testNativeCrypto)
        val result = waits.items(account.accountId).first()
        assertEquals(DItemWaits.Waiting(1, true, true, true), result.summary)
        assertEquals("Home", result.items.single().name)
        val detail = waits.detail(account.accountId, ItemIds.text(item), account.collection.toString()).first()
        assertEquals(setOf("/notes", "/login/username", "/favorite"), detail?.missing)
        assertTrue(assertNotNull(detail).privateChanges)
        val protected = waits.detail(
            account.accountId,
            ItemIds.text(item),
            account.collection.toString(),
            showFields = false,
        ).first()
        assertEquals(NativeWaitingDetail(emptySet(), emptySet(), earlier = false, withheld = true), protected)
        assertFalse("Home" in result.toString())
        assertFalse("/notes" in detail.toString())
    }

    @Test
    fun anAbsentFolderNameIsUnplacedWorkButAnUnmappedFavoriteIsNot() = runBlocking<Unit> {
        val account = newTestNativeAccount()
        val waits = account.waits()
        val place = WritePlace.PrivatePart
        account.write(place, newItemId(), 1_794_960_000_000uL, listOf(value("/favorite", "true")), withPayload = false)
        account.rebuild()
        assertEquals(DItemWaits.None, waits.summary(account.accountId).first())
        account.write(
            place,
            newItemId(),
            1_794_960_001_000uL,
            listOf(value("/name", text("Household"))),
            withPayload = false,
        )
        account.rebuild()
        val list = waits.items(account.accountId).first()
        assertEquals(DItemWaits.Waiting(0, true, false, true), list.summary)
        assertTrue(list.items.isEmpty())
    }

    @Test
    fun theCountAndRowsAgreeAcrossManyBatchesAndMultipleRequestsPerItem() = runBlocking<Unit> {
        val account = newTestNativeAccount()
        val template = assertNotNull(account.cipher(ItemIds.text(account.readableItem()))).data_
        // Populate only the projection and requests the list reads, including a long history gap.
        val items = List(1_025) { newItemId() }
        account.database.transaction {
            for ((index, item) in items.withIndex()) {
                val id = ItemIds.text(item)
                account.database.cipherQueries.insertWithRevision(
                    folderId = null,
                    data = template.copy(cipherId = id),
                    updatedAt = template.revisionDate,
                    revision = index.toLong(),
                    accountId = account.accountId,
                    cipherId = id,
                )
                account.ask(item, "header")
                if (index % 2 == 0) account.ask(item, "payload")
            }
            repeat(256) { index ->
                account.database.nativeAskQueries.insert(
                    account.accountId,
                    account.collection.toByteArray(),
                    items.first().toByteArray(),
                    "header",
                    ByteArray(32) { index.toByte() },
                )
            }
        }
        val waits = account.waits()
        val expected = DItemWaits.Waiting(items.size, false, true, false)
        assertEquals(expected, waits.summary(account.accountId).first())
        val list = waits.items(account.accountId).first()
        assertEquals(expected, list.summary)
        assertEquals(items.size, list.items.size)
        assertEquals(items.map { ItemIds.text(it) }.toSet(), list.items.map { it.id }.toSet())
        assertEquals(513, list.items.count { it.missingValues })
    }

    @Test
    fun anAskAloneInvalidatesTheSummaryAndTheList() = runBlocking<Unit> {
        val account = newTestNativeAccount()
        val item = account.readableItem()
        val changes = account.waits().items(account.accountId).produceIn(this)
        suspend fun next() = withTimeout(30.seconds) { changes.receive() }
        assertEquals(DItemWaits.None, next().summary)
        account.ask(item, "header")
        assertFalse(next().items.single().missingValues)
        account.ask(item, "payload")
        assertTrue(next().items.single().missingValues)
        account.database.nativeAskQueries.deleteByAccountId(account.accountId)
        assertEquals(DItemWaits.None, next().summary)
        changes.cancel()
    }
}

class NativeItemWaitingAccessTest {
    @Test
    fun earlierPrivateReferencesAndUnknownCollectionsAreNotActionable() = runBlocking<Unit> {
        val account = newTestNativeAccount()
        val item = account.readableItem()
        val view = ItemIds(account.primitives).view(account.collection, item)
        account.ask(view, "header", Id.parseHex(account.token.person))
        account.ask(item, "payload", Id.of(ByteArray(32) { 9 }))
        account.ask(item, "payload", null)
        assertEquals(DItemWaits.None, account.waits().summary(account.accountId).first())
    }

    @Test
    fun aHiddenProfileOrAPurgeRevokesAnOpenSelectionDespiteALingeringAsk() = runBlocking<Unit> {
        val account = newTestNativeAccount()
        val item = account.readableItem()
        val id = ItemIds.text(item)
        val collection = account.collection.toString()
        val waits = account.waits()
        account.ask(item, "header")
        val access = waits.canOpen(account.accountId, id, collection).produceIn(this)
        suspend fun next() = withTimeout(30.seconds) { access.receive() }
        assertTrue(next())
        val profiles = account.database.profileQueries
        val profile = profiles.getByAccountId(account.accountId).executeAsOne()
        profiles.insert(profile.data_.copy(hidden = true), profile.accountId, profile.profileId)
        assertFalse(next())
        assertTrue(waits.items(account.accountId).first().restricted)
        assertNull(waits.detail(account.accountId, id, collection).first())
        profiles.insert(profile.data_, profile.accountId, profile.profileId)
        assertTrue(next())
        account.purge(listOf(item))
        account.ask(item, "payload")
        assertFalse(next())
        assertEquals(DItemWaits.None, waits.summary(account.accountId).first())
        access.cancel()
    }

    @Test
    fun aCollisionNeverOpensTheOtherCollection() = runBlocking<Unit> {
        val account = newTestNativeAccount(type = AccountType.Shareable)
        val (first, second) = listOf(account.createCollection(), account.createCollection()).sorted()
        val item = account.readableItem(first)
        account.readableItem(second, item)
        val waits = account.waits()
        account.ask(item, "payload", second)
        assertTrue(waits.items(account.accountId).first().items.isEmpty())
        assertFalse(waits.canOpen(account.accountId, ItemIds.text(item), second.toString()).first())
        account.ask(item, "header", first)
        val visible = waits.items(account.accountId).first().items.single()
        assertEquals(first.toString(), visible.collectionId)
        assertFalse(visible.missingValues)
    }

    @Test
    fun aMissingTypeHasNoSyntheticRowAndErasedBytesAreNotCalledUnreceived() = runBlocking<Unit> {
        val account = newTestNativeAccount()
        val item = newItemId()
        val place = WritePlace.Collection(account.collection)
        val start = 1_794_960_000_000uL
        account.write(place, item, start, listOf(value("/type", text("Login"))), withPayload = false)
        account.rebuild()
        val waits = account.waits()
        val result = waits.items(account.accountId).first()
        assertEquals(DItemWaits.Waiting(0, true, false, false), result.summary)
        assertTrue(result.items.isEmpty())

        val login = account.readableItem()
        val reply = account.write(
            place,
            login,
            start + 100uL,
            listOf(value("/login/password", text("new"))),
            withPayload = false,
        ).single()
        account.rebuild()
        val details = waits.detail(account.accountId, ItemIds.text(login), account.collection.toString())
        assertEquals(setOf("/login/password"), details.first()?.missing)
        account.database.nativePayloadQueries.insert(account.accountId, reply.id.toByteArray(), null, "erased", 1L)
        val erased = details.first()
        assertEquals(setOf("/login/password"), erased?.unavailable)
        assertEquals(emptySet(), erased?.missing)
    }

    @Test
    fun removedAndOutdatedDevicesCannotDiscloseALingeringRequest() = runBlocking<Unit> {
        for (removed in listOf(true, false)) {
            val device = firstDevice("A")
            val account = checkNotNull(device.testAccount)
            val note = noteRow("Private note", notes = "Body")
            device.saved(NativeChange.NewItem(note))
            if (removed) {
                pairDevice(device, "B")
                assertIs<NativeHostAnswer.Signed>(device.removeDevice(device.device))
            } else {
                takeByHand(device, device, Bundle(statements = listOf(device.laterBuildSettings(2uL))))
            }
            account.ask(checkNotNull(ItemIds.item(note.cipherId)), "payload")
            val waits = NativeItemWaits(device.manager, testNativeCrypto)
            val result = waits.items(account.accountId).first()
            assertTrue(result.restricted)
            assertTrue(result.items.isEmpty())
            assertFalse(waits.canOpen(account.accountId, note.cipherId, account.collection.toString()).first())
        }
    }

    @Test
    fun aKeptCopyOrAnUnsupportedFormatCannotBecomeALiveItem() = runBlocking<Unit> {
        val account = newTestNativeAccount()
        val item = account.readableItem()
        account.ask(item, "header")
        val waits = account.waits()
        val cipherId = ItemIds.text(item)
        val collection = account.collection.toString()
        assertTrue(waits.canOpen(account.accountId, cipherId, collection).first())
        account.database.nativeCopyQueries.insertRow(
            account.accountId,
            cipherId,
            account.collection.toByteArray(),
            item.toByteArray(),
        )
        assertEquals(DItemWaits.None, waits.summary(account.accountId).first())
        assertNull(waits.detail(account.accountId, cipherId, collection).first())
        assertFalse(waits.canOpen(account.accountId, cipherId, collection).first())
        account.database.accountQueries.insert(accountId = account.accountId, data = account.token.copy(format = null))
        assertTrue(waits.items(account.accountId).first().restricted)
    }

    @Test
    fun aFailedLocalReadStaysUnknownUntilRetry() = runBlocking<Unit> {
        val account = newTestNativeAccount()
        account.ask(account.readableItem(), "header")
        val db = SerializedTestDatabaseManager(account.database)
        val failing = object : VaultDatabaseManager by db {
            var fail = true

            override fun <T> mutate(
                tag: String,
                block: suspend (Database) -> T,
            ): IO<T> = if (fail) {
                { error("Local read failed") }
            } else {
                db.mutate(tag, block)
            }
        }
        val waits = NativeItemWaits(failing, testNativeCrypto)
        val statuses = waits.summary(account.accountId).produceIn(this)
        val rows = waits.items(account.accountId).produceIn(this)
        withTimeout(30.seconds) {
            assertEquals(DItemWaits.Unavailable, statuses.receive())
            assertEquals(DItemWaits.Unavailable, rows.receive().summary)
            waits.retry(account.accountId)
            assertEquals(DItemWaits.Checking, rows.receive().summary)
            assertEquals(DItemWaits.Unavailable, rows.receive().summary)
            failing.fail = false
            waits.retry(account.accountId)
            assertIs<DItemWaits.Waiting>(statuses.receive())
            assertEquals(DItemWaits.Checking, rows.receive().summary)
            assertEquals("Login name", rows.receive().items.single().name)
        }
        statuses.cancel()
        rows.cancel()
    }
}

private fun NativeTestAccount.waits() = NativeItemWaits(SerializedTestDatabaseManager(database), testNativeCrypto)

private fun NativeTestAccount.readableItem(
    of: Id = collection,
    item: Id = newItemId(),
): Id {
    write(
        WritePlace.Collection(of),
        item,
        1_794_960_000_000uL,
        listOf(value("/type", text("Login")), value("/name", text("Login name"))),
    )
    rebuild()
    return item
}

private fun NativeTestAccount.ask(
    item: Id,
    kind: String,
    of: Id? = collection,
) {
    database.nativeAskQueries.insert(accountId, of?.toByteArray(), item.toByteArray(), kind, ByteArray(32) { 7 })
}
