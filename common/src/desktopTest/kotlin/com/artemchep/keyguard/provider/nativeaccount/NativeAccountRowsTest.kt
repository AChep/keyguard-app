package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.FolderHierarchyMode
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.core.store.bitwarden.ElementId
import com.artemchep.keyguard.core.store.bitwarden.KeePassIcon
import com.artemchep.keyguard.feature.nativeaccount.body.Bodies
import com.artemchep.keyguard.feature.nativeaccount.body.BodyLayout
import com.artemchep.keyguard.feature.nativeaccount.body.FormatNames
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.WritePlace
import com.artemchep.keyguard.provider.keyguard.session.SerializedTestDatabaseManager
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeStrictJson
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeWireElements
import com.artemchep.keyguard.provider.nativeaccount.usecase.SyncByNativeAccountTokenImpl
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * The rows the app reads, by a rebuild of entries written through the writer and the store.
 */
class NativeAccountRowsTest {
    private val account = newTestNativeAccount()
    private val ids = ItemIds(account.primitives)
    private val items = Bodies(BodyLayout.collectionItem(FormatNames.V1), ids)
    private val place = WritePlace.Collection(account.collection)
    private var clock = 1_794_960_000_000uL

    @Test
    fun `an item with every kind of member shows as written, with the person's view and folder`() {
        val folder = newItemId()
        val folderParts = listOf(value("/name", "\"Work\""), value("/hierarchyMode", "\"ParentId\""))
        account.write(WritePlace.PrivatePart, folder, tick(), folderParts)
        account.write(place, ItemIds.CollectionItem, tick(), listOf(value("/name", "\"Personal\"")))

        val item = newItemId()
        val written = fullItem()
        val body = NativeStrictJson.encodeToJsonElement(BitwardenCipher.serializer(), written).jsonObject
        val parts = items.parts(NativeWireElements.bodyToWire(body), account.collection, item, clock)
        assertEquals(emptySet(), parts.unnamed)
        account.write(place, item, tick(), parts.parts)
        val viewTime = tick()
        account.write(
            place = WritePlace.PrivatePart,
            item = ids.view(account.collection, item),
            time = viewTime,
            set = listOf(
                value("/favorite", "true"),
                value("/folderId", "\"${ItemIds.text(folder)}\""),
                value("/ignoredAlerts/duplicate", """{"createdAt":"2026-11-18T00:00:00Z"}"""),
            ),
        )
        account.rebuild()

        val row = checkNotNull(cipherOrNull(item))
        val revisionDate = Instant.fromEpochMilliseconds(viewTime.toLong())
        // A new item's elements get ids drawn when it is written, never the ones its row held.
        assertTrue(elementIds(row).none { it in elementIds(written) }, elementIds(row).toString())
        val expected = written.withElementIdsOf(row).copy(
            accountId = account.accountId,
            cipherId = ItemIds.text(item),
            folderId = ItemIds.text(folder),
            collectionIds = setOf(account.collection.toString()),
            revisionDate = revisionDate,
            service = BitwardenService(
                remote = BitwardenService.Remote(ItemIds.text(item), revisionDate, deletedDate = null),
                version = BitwardenService.VERSION,
            ),
            favorite = true,
            ignoredAlerts = mapOf(
                BitwardenCipher.IgnoreAlertType.DUPLICATE to
                    BitwardenCipher.IgnoreAlertData(Instant.parse("2026-11-18T00:00:00Z")),
            ),
            login = written.login?.copy(passwordStrength = null),
        )
        assertEquals(expected, row)
        assertEquals(written.tags, row.tags)

        val folderRow = account.database.folderQueries.getByFolderId(ItemIds.text(folder)).executeAsOne().data_
        assertEquals("Work", folderRow.name)
        assertEquals(FolderHierarchyMode.ParentId, folderRow.hierarchyMode)
        val collectionRow = account.database.collectionQueries
            .getByCollectionId(account.collection.toString())
            .executeAsOne()
        assertEquals("Personal", collectionRow.data_.name)
    }

    @Test
    fun `values not received, not readable or unknown take nothing else with them`() {
        val item = newItemId()
        val (ok, unknownEnum, unknownMember) = List(3) { ids.drawn(clock) }.sorted()
        val first = account.write(
            place,
            item,
            tick(),
            listOf(
                value("/type", "\"Login\""),
                value("/name", "\"A\""),
                value("/login/username", "\"me\""),
                value("/login/uris/$ok", """{"uri":"https://ok.example"}"""),
                value("/login/uris/$unknownEnum", """{"uri":"https://x.example","match":"Sideways"}"""),
                value("/login/uris/$unknownMember", """{"uri":"https://y.example","future":1}"""),
                value("/futurePart", "\"later\""),
                value("/card/number", "\"4111\""),
            ),
        ).single()
        // Not received: the device holds these headers without their payloads.
        val late = listOf(value("/reprompt", "\"None\""), value("/notes", "\"N\""))
        account.write(place, item, tick(), late, withPayload = false)
        account.write(
            WritePlace.PrivatePart,
            ids.view(account.collection, item),
            tick(),
            listOf(value("/favorite", "true")),
            withPayload = false,
        )
        // An item whose `/type` is not received has no row.
        val waiting = newItemId()
        account.write(place, waiting, tick(), listOf(value("/type", "\"Login\"")), withPayload = false)
        account.write(place, waiting, tick(), listOf(value("/name", "\"Waits\"")))
        // An item whose `/type` this build cannot read has no row either.
        val later = newItemId()
        account.write(place, later, tick(), listOf(value("/type", "\"Spaceship\""), value("/name", "\"Later\"")))
        account.rebuild()

        val row = checkNotNull(cipherOrNull(item))
        assertEquals("A", row.name)
        assertNull(row.notes)
        assertEquals(BitwardenCipher.RepromptType.Password, row.reprompt)
        assertEquals(false, row.favorite)
        assertEquals("me", row.login!!.username)
        assertEquals(listOf(ok, unknownMember), row.login!!.uris.map { it.elementId.value })
        assertEquals(listOf("https://ok.example", "https://y.example"), row.login!!.uris.map { it.uri })
        // A part of another kind's object is held and not shown.
        assertNull(row.card)
        assertNull(cipherOrNull(waiting))
        assertNull(cipherOrNull(later))

        // What the row does not show stays in the account, as received.
        account.database.transaction {
            val values = checkNotNull(account.store().payloadValues(first.id)).associate { it.path to it.value }
            assertEquals("""{"uri":"https://y.example","future":1}""", values["/login/uris/$unknownMember"])
            assertEquals("\"later\"", values["/futurePart"])
        }
    }

    @Test
    fun `a folder with no name shows no folder, and a purged item has no row`() {
        val nameless = newItemId()
        account.write(WritePlace.PrivatePart, nameless, tick(), listOf(value("/parentId", "\"elsewhere\"")))
        val item = newItemId()
        val kept = newItemId()
        account.write(place, item, tick(), listOf(value("/type", "\"SecureNote\""), value("/name", "\"Gone\"")))
        account.write(place, kept, tick(), listOf(value("/type", "\"SecureNote\""), value("/name", "\"Kept\"")))
        account.write(
            WritePlace.PrivatePart,
            ids.view(account.collection, item),
            tick(),
            listOf(value("/folderId", "\"${ItemIds.text(nameless)}\"")),
        )
        account.rebuild()

        assertNull(account.database.folderQueries.getByFolderId(ItemIds.text(nameless)).executeAsOneOrNull())
        assertNull(checkNotNull(cipherOrNull(item)).folderId)

        account.purge(listOf(item))
        assertNull(cipherOrNull(item))
        assertEquals("Kept", checkNotNull(cipherOrNull(kept)).name)
    }

    @Test
    fun `every row written gets the next revision, and a row that came back a higher one`() {
        val folder = newItemId()
        val item = newItemId()
        account.write(WritePlace.PrivatePart, folder, tick(), listOf(value("/name", "\"Work\"")))
        account.write(place, item, tick(), listOf(value("/type", "\"SecureNote\""), value("/name", "\"Note\"")))
        account.rebuild()
        val first = revisions(item, folder)
        account.rebuild()
        val second = revisions(item, folder)
        first.zip(second).forEach { (before, after) ->
            assertTrue(after > before, "A row written again has a higher revision.")
        }
        assertEquals(second.size, second.toSet().size, "No two writes have one revision.")

        // The folder's name deleted: its row goes. Set again: it comes back, higher.
        account.write(WritePlace.PrivatePart, folder, tick(), emptyList(), deleted = listOf("/name"))
        account.rebuild()
        assertNull(account.database.folderQueries.getByFolderId(ItemIds.text(folder)).executeAsOneOrNull())
        account.write(WritePlace.PrivatePart, folder, tick(), listOf(value("/name", "\"Back\"")))
        account.rebuild()
        val back = account.database.folderQueries.getByFolderId(ItemIds.text(folder)).executeAsOne()
        assertEquals("Back", back.data_.name)
        assertTrue(back.revision > second[1])
    }

    @Test
    fun `the sync rebuilds where the rows model differs, and writes the meta row`() = runTest {
        val item = newItemId()
        account.write(place, item, tick(), listOf(value("/type", "\"SecureNote\""), value("/name", "\"Note\"")))
        account.rebuild()
        val database = account.database
        var now = TEST_NOW
        val sync = SyncByNativeAccountTokenImpl(
            db = SerializedTestDatabaseManager(database),
            crypto = testNativeCrypto,
            clock = object : Clock {
                override fun now(): Instant = now
            },
            blobs = testNativeBlobStore(SerializedTestDatabaseManager(database)),
        )

        // The same model: no rebuild, the meta row only.
        database.cipherQueries.deleteByCipherId(ItemIds.text(item))
        now = TEST_NOW + kotlin.time.Duration.parse("1h")
        sync(account.token).bind()
        assertNull(cipherOrNull(item))
        assertEquals(now, database.metaQueries.getByAccountId(account.accountId).executeAsOne().data_.lastSyncTimestamp)

        // Another model: the sync rebuilds.
        database.nativeAccountStateQueries.updateRowsModel(rowsModel = 0L, accountId = account.accountId)
        now += kotlin.time.Duration.parse("1h")
        sync(account.token).bind()
        assertNotNull(cipherOrNull(item))
        val state = database.nativeAccountStateQueries.getByAccountId(account.accountId).executeAsOne()
        assertEquals(NATIVE_ACCOUNT_ROWS_MODEL, state.rowsModel)
        assertEquals(now, database.metaQueries.getByAccountId(account.accountId).executeAsOne().data_.lastSyncTimestamp)

        // Check both the queued token and the account read again inside the transaction.
        val before = database.metaQueries.getByAccountId(account.accountId).executeAsOne().data_
        now += kotlin.time.Duration.parse("1h")
        database.nativeAccountStateQueries.updateRowsModel(rowsModel = 0L, accountId = account.accountId)
        sync(account.token.copy(format = null)).bind()
        val unsupported = account.token.copy(format = 2uL)
        sync(unsupported).bind()
        database.accountQueries.insert(accountId = account.accountId, data = unsupported)
        sync(account.token).bind()
        assertEquals(0L, database.nativeAccountStateQueries.getByAccountId(account.accountId).executeAsOne().rowsModel)
        assertEquals(before, database.metaQueries.getByAccountId(account.accountId).executeAsOne().data_)
        assertNotNull(cipherOrNull(item))
    }

    private fun revisions(
        item: Id,
        folder: Id,
    ): List<Long> {
        val database = account.database
        return listOf(
            database.cipherQueries.getByCipherId(ItemIds.text(item)).executeAsOne().dataRevCounter,
            database.folderQueries.getByFolderId(ItemIds.text(folder)).executeAsOne().revision,
            database.collectionQueries.getByCollectionId(account.collection.toString()).executeAsOne().revision,
        )
    }

    private fun cipherOrNull(item: Id): BitwardenCipher? = account.database.cipherQueries
        .getByCipherId(ItemIds.text(item))
        .executeAsOneOrNull()
        ?.data_

    private fun tick(): ULong = clock++

    /** A login with every kind of member the stored form has, ids of its own on every element. */
    private fun fullItem(): BitwardenCipher {
        val time = Instant.parse("2026-01-02T03:04:05Z")
        return BitwardenCipher(
            accountId = "",
            cipherId = "",
            revisionDate = time,
            createdDate = time,
            archivedDate = Instant.parse("2026-02-01T00:00:00Z"),
            expiredDate = Instant.parse("2027-01-01T00:00:00Z"),
            service = BitwardenService(),
            name = "Bank",
            notes = "Branch 12",
            favorite = false,
            tags = listOf(BitwardenCipher.Tag("work"), BitwardenCipher.Tag("home")),
            fields = listOf(
                BitwardenCipher.Field("PIN", "1234", type = BitwardenCipher.Field.Type.Hidden, elementId = elementId()),
                BitwardenCipher.Field("Q", "A", type = BitwardenCipher.Field.Type.Text, elementId = elementId()),
            ),
            links = listOf(BitwardenCipher.Link(remoteCipherId = ItemIds.text(newItemId()))),
            attachments = listOf(
                BitwardenCipher.Attachment.Remote(
                    id = ids.drawn(clock),
                    url = "kgblob:" + "0b".repeat(32),
                    fileName = "a.txt",
                    keyBase64 = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=",
                    size = 3,
                ),
            ),
            customIcon = KeePassIcon.World,
            reprompt = BitwardenCipher.RepromptType.None,
            type = BitwardenCipher.Type.Login,
            login = fullLogin(time),
            passwordHistory = listOf(
                BitwardenCipher.Login.PasswordHistory(password = "old", lastUsedDate = time, elementId = elementId()),
            ),
        )
    }

    private fun fullLogin(time: Instant) = BitwardenCipher.Login(
        username = "me",
        password = "pw",
        passwordRevisionDate = time,
        uris = listOf(
            BitwardenCipher.Login.Uri(
                uri = "https://b.example",
                match = BitwardenCipher.Login.Uri.MatchType.Host,
                signatures = listOf(BitwardenCipher.Login.Uri.Signature("AA:BB")),
                elementId = elementId(),
            ),
            BitwardenCipher.Login.Uri(uri = "https://a.example", elementId = elementId()),
        ).reversed(),
        fido2Credentials = listOf(
            BitwardenCipher.Login.Fido2Credentials(
                credentialId = "cred",
                keyType = "public-key",
                keyAlgorithm = "ECDSA",
                keyCurve = "P-256",
                keyValue = "value",
                rpId = "example.com",
                rpName = "Example",
                counter = "0",
                userHandle = "user",
                discoverable = "true",
                creationDate = time,
                elementId = elementId(),
            ),
        ),
        totp = "otpauth://totp/x?secret=ABC",
    )

    private fun elementId() = ElementId(ids.drawn(clock))
}

/** The ids of the elements of every list with drawn ids of [cipher]. */
private fun elementIds(cipher: BitwardenCipher): List<String> = cipher.fields.map { it.elementId.value } +
    cipher.attachments.map { it.id } +
    cipher.passwordHistory.map { it.elementId.value } +
    cipher.login?.uris.orEmpty().map { it.elementId.value } +
    cipher.login?.fido2Credentials.orEmpty().map { it.elementId.value }

/** This row with the ids of the elements of [row], list by list in their order. */
private fun BitwardenCipher.withElementIdsOf(row: BitwardenCipher): BitwardenCipher = copy(
    fields = fields.zip(row.fields) { mine, its -> mine.copy(elementId = its.elementId) },
    attachments = attachments.zip(row.attachments) { mine, its ->
        (mine as BitwardenCipher.Attachment.Remote).copy(id = its.id)
    },
    passwordHistory = passwordHistory.zip(row.passwordHistory) { mine, its ->
        mine.copy(elementId = its.elementId)
    },
    login = login?.copy(
        uris = login!!.uris.zip(row.login!!.uris) { mine, its -> mine.copy(elementId = its.elementId) },
        fido2Credentials = login!!.fido2Credentials.zip(row.login!!.fido2Credentials) { mine, its ->
            mine.copy(elementId = its.elementId)
        },
    ),
)
