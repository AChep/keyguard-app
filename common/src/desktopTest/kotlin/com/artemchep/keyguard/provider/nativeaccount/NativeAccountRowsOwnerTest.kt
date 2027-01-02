package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.feature.nativeaccount.body.Bodies
import com.artemchep.keyguard.feature.nativeaccount.body.BodyLayout
import com.artemchep.keyguard.feature.nativeaccount.body.FormatNames
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.codec.BlobRef
import com.artemchep.keyguard.feature.nativeaccount.codec.PayloadValue
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.write.WritePlace
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeStrictJson
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A row's id is one in the whole vault: of the items of one id in several
 * collections the device reads, the lowest collection's that shows is the row, decided from the
 * answers of the run, never from the row in the table.
 */
class NativeAccountRowsOwnerTest {
    private val driver = CountingDriver(openDriver())
    private val account = newTestNativeAccount(driver = driver)
    private val ids = ItemIds(account.primitives)
    private val items = Bodies(BodyLayout.collectionItem(FormatNames.V1), ids)
    private var clock = 1_794_960_000_000uL

    @Test
    fun `one id in two collections shows the lower one's, and the other's once that is deleted for good`() {
        val second = account.createCollection()
        val (lower, higher) = listOf(account.collection, second).sorted()
        val item = newItemId()
        // An entry for the same item id in each collection, each stored as it arrives and
        // taken by a pass.
        val arrive = { name: String, collection: Id ->
            val body = NativeStrictJson.encodeToJsonElement(BitwardenCipher.serializer(), noteRow(name)).jsonObject
            val parts = items.parts(body, collection, item, clock).parts
            arriveParts(collection, item, parts)
        }
        arrive("Higher", higher)
        assertEquals("Higher", cipherOrNull(item)?.name)
        arrive("Lower", lower)
        val shown = checkNotNull(cipherOrNull(item))
        assertEquals("Lower", shown.name)
        assertEquals(setOf(lower.toString()), shown.collectionIds)

        // The lower one deleted for good: the other shows, from the first rebuild on.
        account.purge(listOf(item), of = lower)
        val after = checkNotNull(cipherOrNull(item))
        assertEquals("Higher", after.name)
        assertEquals(setOf(higher.toString()), after.collectionIds)
        account.checkAgainstRebuild(account.now)
    }

    @Test
    fun anIdCollisionOnlyIndexesConflictsOfTheVisibleOwner() {
        val (lower, higher) = listOf(account.collection, account.createCollection()).sorted()
        val id = newItemId()
        val type = value("/type", text("SecureNote"))
        arriveParts(higher, id, listOf(type, value("/name", text("Higher"))))
        val branch = account.database.transactionWithResult {
            val part = value("/notes", text("First"))
            val written = account.write(WritePlace.Collection(higher), id, tick(), listOf(part))
            rollback(written.map { account.entryBytes(it.id) })
        }
        arriveParts(higher, id, listOf(value("/notes", text("Second"))))
        account.arrive(branch)
        val index = account.database.nativeItemConflictQueries.getByAccountId(account.accountId)
        val conflict = index.executeAsOne()
        assertEquals(higher.toString(), conflict.collectionId)
        assertEquals(1L, conflict.fieldCount)

        arriveParts(lower, id, listOf(type, value("/name", text("Lower"))))
        assertEquals("Lower", cipherOrNull(id)?.name)
        assertTrue(index.executeAsList().isEmpty())
        account.purge(listOf(id), of = lower)
        assertEquals("Higher", cipherOrNull(id)?.name)
        assertEquals(conflict, index.executeAsOne())
    }

    @Test
    fun `a blob that one id in two collections lists is of both items`() {
        val second = account.createCollection()
        val item = newItemId()
        val blob = Id.of(testNativeCrypto.randomBytes(32))
        listOf(account.collection, second).forEach { collection ->
            account.write(
                WritePlace.Collection(collection),
                item,
                tick(),
                listOf(value("/type", text("SecureNote")), value(ATTACHMENT, "{}")),
                blobs = mapOf(ATTACHMENT to listOf(BlobRef(blob, 1_024uL))),
            )
        }
        val listed = account.database.transactionWithResult { account.store().blobItems(blob) }
        assertEquals(setOf(ItemKey(account.collection, item), ItemKey(second, item)), listed)
    }

    @Test
    fun `a losing item's optional payload stays closed during rebuild`() {
        val (lower, higher) = listOf(account.collection, account.createCollection()).sorted()
        val item = newItemId()
        val type = listOf(value("/type", text("Login")))
        account.write(WritePlace.Collection(lower), item, tick(), type)
        account.write(WritePlace.Collection(higher), item, tick(), type)
        account.write(WritePlace.Collection(higher), item, tick(), listOf(value("/notes", text("Hidden"))))

        driver.payloadOpens = 0
        account.rebuild()
        assertEquals(setOf(lower.toString()), cipherOrNull(item)?.collectionIds)
        assertEquals(2, driver.payloadOpens, "Only the two type payloads are needed.")
    }

    @Test
    fun `only an unreadable required type changes the owner`() {
        val (lower, higher) = listOf(account.collection, account.createCollection()).sorted()
        val item = newItemId()
        val type = value("/type", text("Login"))
        arriveParts(higher, item, listOf(type))
        arriveParts(lower, item, listOf(value("/type", text("Spaceship"))))
        assertEquals(setOf(higher.toString()), cipherOrNull(item)?.collectionIds)
        arriveParts(lower, item, listOf(type, value("/reprompt", text("Unknown"))))
        assertEquals(setOf(lower.toString()), cipherOrNull(item)?.collectionIds)
        arriveParts(lower, item, listOf(value("/type", text("Spaceship"))))
        assertEquals(setOf(higher.toString()), cipherOrNull(item)?.collectionIds)
    }

    @Test
    fun `of three collections with one id the highest shows once the lowest stops and the middle one never did`() {
        val (lower, middle, higher) = listOf(account.collection, account.createCollection(), account.createCollection())
            .sorted()
        val item = newItemId()
        val login = listOf(value("/type", text("Login")))
        val unknown = listOf(value("/type", text("Spaceship")))
        arriveParts(higher, item, login)
        arriveParts(middle, item, unknown)
        arriveParts(lower, item, login)
        assertEquals(setOf(lower.toString()), cipherOrNull(item)?.collectionIds)
        val revision = checkNotNull(cipherRevision(item))
        // The lowest's stops showing, through the pass a save runs too. The middle one's places
        // the id but shows nothing.
        arriveParts(lower, item, unknown)
        assertEquals(setOf(higher.toString()), cipherOrNull(item)?.collectionIds)
        assertTrue(checkNotNull(cipherRevision(item)) > revision, "The highest's row was not written again.")
    }

    @Test
    fun `a pass only checks named folders once and never borrows another account's folder`() {
        val other = newTestNativeAccount(driver = driver, schema = false)
        val folder = newItemId()
        other.write(WritePlace.PrivatePart, folder, tick(), listOf(value("/name", text("Other"))))
        other.rebuild()
        val keys = List(2) { newItemId() }
        val place = WritePlace.Collection(account.collection)
        keys.forEach { account.write(place, it, tick(), listOf(value("/type", text("Login")))) }
        val bare = account.rebuild()
        driver.folderReads = 0
        account.database.transaction { account.rows().writeOutcome(bare) }
        assertEquals(0, driver.folderReads)

        keys.forEach { item ->
            val view = ids.view(account.collection, item)
            account.write(WritePlace.PrivatePart, view, tick(), listOf(value("/folderId", text(ItemIds.text(folder)))))
        }
        val marked = account.rebuild()
        driver.folderReads = 0
        driver.folderScans = 0
        val updated = marked.items.filterKeys { it.collection == account.collection }
        account.database.transaction { account.rows().writeOutcome(marked.copy(items = updated)) }
        assertEquals(1, driver.folderReads)
        assertEquals(0, driver.folderScans)
        keys.forEach { assertEquals(null, checkNotNull(cipherOrNull(it)).folderId) }
        account.checkAgainstRebuild(account.now)
    }

    private fun arriveParts(
        collection: Id,
        item: Id,
        parts: List<PayloadValue>,
    ) {
        val entries = account.database.transactionWithResult {
            val headers = account.write(WritePlace.Collection(collection), item, tick(), parts)
            rollback(headers.map { account.entryBytes(it.id) })
        }
        account.arrive(entries)
    }

    private fun cipherOrNull(item: Id): BitwardenCipher? = account.database.cipherQueries
        .getByCipherId(ItemIds.text(item))
        .executeAsOneOrNull()
        ?.data_

    private fun cipherRevision(item: Id): Long? = account.database.cipherQueries
        .getByCipherId(ItemIds.text(item))
        .executeAsOneOrNull()
        ?.dataRevCounter

    private fun tick(): ULong = clock++

    private companion object {
        const val ATTACHMENT = "/attachments/0f0e0d0c-0b0a-4908-8706-050403020100"
    }
}
