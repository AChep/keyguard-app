package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.common.exception.NativeSaveRefusedException
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.nativeaccount.body.BodyNames
import com.artemchep.keyguard.feature.nativeaccount.body.FormatNames
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.body.Shape
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.CreatedCollection
import com.artemchep.keyguard.feature.nativeaccount.write.Signed
import com.artemchep.keyguard.feature.nativeaccount.write.StatementWriter
import com.artemchep.keyguard.feature.nativeaccount.write.WritePlace
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRefusal
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaver
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.error_native_refused_unsupported_type
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * The save's refusals: every reason, each a value and never an exception,
 * and a save of several items that is refused whole. Every save ends with the fixture's check
 * against a rebuild.
 */
@Suppress("TooManyFunctions") // One test for each reason, and the saves they share.
class NativeAccountSaveRefusalTest {
    private val account = newTestNativeAccount()
    private val ids = ItemIds(account.primitives)
    private val collection = account.collection.toString()

    @Test
    fun `refused for each reason, never an exception`() {
        val row = noteRow("Note")
        account.add(row)
        val parts = { list: List<NativePartChange> -> NativeChange.Parts(row.cipherId, list) }

        assertEquals(
            NativeSaveAnswer.Refused(NativeRefusal.PathTwice, "/name"),
            account.save(parts(listOf(NativePartChange.Set("/name", text("A")), NativePartChange.Delete("/name")))),
        )
        assertEquals(
            NativeSaveAnswer.Refused(NativeRefusal.NotAPart, "/login/passwordStrength"),
            account.save(parts(listOf(NativePartChange.Set("/login/passwordStrength", "{}")))),
        )
        assertEquals(
            NativeSaveAnswer.Refused(NativeRefusal.ValueTooLarge, "/notes"),
            account.save(parts(listOf(NativePartChange.Set("/notes", text("x".repeat(300_000)))))),
        )
        assertEquals(
            NativeSaveAnswer.Refused(NativeRefusal.NotAnId, "missing"),
            account.save(NativeChange.Parts("missing", listOf(NativePartChange.Set("/name", text("A"))))),
        )
        val missing = newCipherId()
        assertEquals(
            NativeSaveAnswer.Refused(NativeRefusal.NoSuchRow, missing),
            account.save(NativeChange.Parts(missing, listOf(NativePartChange.Set("/name", text("A"))))),
        )
        assertEquals(
            NativeSaveAnswer.Refused(NativeRefusal.RowExists, row.cipherId),
            account.save(NativeChange.NewItem(noteRow("Again", cipherId = row.cipherId))),
        )
        assertEquals(
            NativeSaveAnswer.Refused(NativeRefusal.NotAnId, "not-a-uuid"),
            account.save(NativeChange.NewItem(noteRow("Bad", cipherId = "not-a-uuid"))),
        )
        val local = noteRow("Local").copy(
            attachments = listOf(BitwardenCipher.Attachment.Local(id = "x", url = "file:///a", fileName = "a")),
        )
        assertEquals(
            NativeSaveAnswer.Refused(NativeRefusal.FileNotSealed, local.cipherId),
            account.save(NativeChange.NewItem(local)),
        )
    }

    @Test
    fun `an attachment that does not name a sealed blob is refused`() {
        val row = noteRow("Note")
        account.add(row)
        val entries = account.count("nativeEntry")
        // The model's form, even of a sealed blob, is not an attachment's: it is never signed.
        val modelForm = json(
            BitwardenCipher.Attachment.serializer(),
            BitwardenCipher.Attachment.Remote(
                id = ids.drawn(1uL),
                url = "kgblob:" + "ab".repeat(32),
                fileName = "a",
                keyBase64 = TEST_FILE_KEY_BASE64,
                size = 2,
            ),
        )
        listOf(
            modelForm,
            attachmentJson(blob = "AB".repeat(32)),
            attachmentJson(blob = "ab".repeat(16)),
            attachmentJson(blob = "ab".repeat(32), key = null),
            attachmentJson(blob = "ab".repeat(32), key = "ab".repeat(16)),
        ).forEach { json ->
            val add = NativePartChange.Set("/attachments/${ids.drawn(1uL)}", json, whole = true)
            val answer = account.save(NativeChange.Parts(row.cipherId, listOf(add)))
            assertEquals(NativeRefusal.FileNotSealed, assertIs<NativeSaveAnswer.Refused>(answer).reason)
        }
        assertEquals(entries, account.count("nativeEntry"))
        // One that names a blob with no row, or a row of another size, is not sealed here.
        val sealed = NativePartChange.Set(
            "/attachments/${ids.drawn(1uL)}",
            attachmentJson(blob = "ab".repeat(32)),
            whole = true,
        )
        assertEquals(
            NativeRefusal.FileNotSealed,
            assertIs<NativeSaveAnswer.Refused>(account.save(NativeChange.Parts(row.cipherId, listOf(sealed)))).reason,
        )
        account.blobSealed("ab".repeat(32), fileSize = 3)
        assertEquals(
            NativeRefusal.FileNotSealed,
            assertIs<NativeSaveAnswer.Refused>(account.save(NativeChange.Parts(row.cipherId, listOf(sealed)))).reason,
        )
        assertEquals(entries, account.count("nativeEntry"))
        // One that names a sealed blob is written.
        account.database.nativeBlobQueries.deleteByBlobId(account.accountId, "ab".repeat(32).hexToByteArray())
        account.blobSealed("ab".repeat(32), fileSize = 2)
        account.counts(account.save(NativeChange.Parts(row.cipherId, listOf(sealed))))
    }

    @Test
    fun `two new items in the same save cannot claim the same blob`() {
        val blob = "01".repeat(32)
        account.blobSealed(blob, fileSize = 2)
        val file = BitwardenCipher.Attachment.Remote(
            id = ids.drawn(1uL),
            url = "kgblob:$blob",
            fileName = "first",
            keyBase64 = TEST_FILE_KEY_BASE64,
            size = 2,
        )
        val first = noteRow("One").copy(attachments = listOf(file))
        val second = noteRow("Two").copy(attachments = listOf(file.copy(id = ids.drawn(2uL), fileName = "second")))
        val answer = account.save(NativeChange.NewItem(first), NativeChange.NewItem(second))
        assertEquals(NativeRefusal.BlobOfAnotherItem, assertIs<NativeSaveAnswer.Refused>(answer).reason)
        assertEquals(0, account.count("cipher"))
    }

    @Test
    fun `refused for a blob of another item, and for a value the device does not hold`() {
        val row = noteRow("Note")
        account.add(row)
        val parts = { list: List<NativePartChange> -> NativeChange.Parts(row.cipherId, list) }

        // A blob another item lists.
        account.blobSealed("01".repeat(32), fileSize = 2)
        val blob = noteRow("Blob").copy(
            attachments = listOf(
                BitwardenCipher.Attachment.Remote(
                    id = ids.drawn(1uL),
                    url = "kgblob:" + "01".repeat(32),
                    fileName = "a",
                    keyBase64 = TEST_FILE_KEY_BASE64,
                    size = 2,
                ),
            ),
        )
        account.add(blob)
        val other = noteRow("Other").copy(attachments = blob.attachments)
        val refused = assertIs<NativeSaveAnswer.Refused>(account.save(NativeChange.NewItem(other)))
        assertEquals(NativeRefusal.BlobOfAnotherItem, refused.reason)
        // A blob named by an id that is not one.
        val short = noteRow("Short").copy(
            attachments = listOf(
                BitwardenCipher.Attachment.Remote(
                    id = ids.drawn(1uL),
                    url = "kgblob:0102",
                    fileName = "a",
                    keyBase64 = TEST_FILE_KEY_BASE64,
                    size = 2,
                ),
            ),
        )
        val notABlob = assertIs<NativeSaveAnswer.Refused>(account.save(NativeChange.NewItem(short)))
        assertEquals(NativeRefusal.FileNotSealed, notABlob.reason)

        // A member changed where the device does not hold the value.
        val key = ItemIds.item(row.cipherId)!!
        account.write(
            WritePlace.Collection(account.collection),
            key,
            account.now.toEpochMilliseconds().toULong(),
            listOf(value("/sshKey", """{"privateKey":"secret","future":1}""")),
            withPayload = false,
        )
        account.rebuild(account.now)
        assertEquals(
            NativeSaveAnswer.Refused(NativeRefusal.ValueNotHeld, "/sshKey"),
            account.save(parts(listOf(NativePartChange.Set("/sshKey", """{"publicKey":"pub"}""")))),
        )
        // A whole new value, or a delete, is written there.
        val whole = NativePartChange.Set("/sshKey", """{"publicKey":"pub"}""", whole = true)
        account.counts(account.save(parts(listOf(whole))))

        // The account is not there.
        assertEquals(
            NativeSaveAnswer.Refused(NativeRefusal.NoAccount),
            account.saver.save(account.database, "missing", NativeSave(emptyList()), account.now),
        )
    }

    @Test
    fun `refused where the device has stopped, holds no device, or holds no key`() {
        val row = noteRow("Note")
        account.add(row)
        val change = NativeChange.Parts(row.cipherId, listOf(NativePartChange.Set("/name", text("A"))))
        // A device this account does not hold acts as one that has stopped.
        withToken(account.token.copy(device = Id.of(ByteArray(32) { 7 }).toString())) {
            assertEquals(NativeSaveAnswer.Refused(NativeRefusal.Stopped), account.save(change))
        }
        withToken(account.token.copy(device = null, deviceKeys = null)) {
            assertEquals(NativeSaveAnswer.Refused(NativeRefusal.NotEnrolled), account.save(change))
        }
        // A token whose device seed is another's: its entries would count on no device.
        val entries = account.count("nativeEntry")
        val keys = account.token.deviceKeys as NativeAccountToken.DeviceKeys.InVault
        val another = keys.copy(signingSeed = Base64.encode(testNativeCrypto.randomBytes(32)))
        withToken(account.token.copy(deviceKeys = another)) {
            assertEquals(NativeSaveAnswer.Refused(NativeRefusal.NotEnrolled), account.save(change))
        }
        assertEquals(entries, account.count("nativeEntry"))
        // Without the key the device reads nothing of the collection either: a new item stands for a change.
        account.driver.execute(null, "DELETE FROM nativeKey", 0)
        account.rebuild(account.now)
        assertEquals(
            NativeSaveAnswer.Refused(NativeRefusal.NoKey),
            account.save(NativeChange.NewItem(noteRow("New"), collection = account.collection.toString())),
        )
    }

    @Test
    fun `a new item names its collection where the device may write to several`() {
        val second = account.database.transactionWithResult {
            val store = account.store()
            val created = assertIs<Signed.Done<CreatedCollection>>(
                StatementWriter(account.primitives)
                    .create(store.statements(), account.signer(), account.genesisOf(store)),
            ).value
            store.takeStatement(created.statement.bytes, account.now)
            store.storeKey(created.statement.statement.id, created.key.id, created.key.secret)
            account.rows(store).rebuild(account.now)
            created.statement.statement.id
        }
        account.checkAgainstRebuild(account.now)
        assertEquals(
            NativeSaveAnswer.Refused(NativeRefusal.CollectionNotNamed),
            account.save(NativeChange.NewItem(noteRow("Where"))),
        )
        val row = noteRow("There")
        account.counts(account.save(NativeChange.NewItem(row, collection = second.toString())))
        assertEquals(setOf(second.toString()), checkNotNull(account.cipher(row.cipherId)).data_.collectionIds)

        // A collection the person has no edit in: none exists in a private account, so a row
        // of a collection that does not exist stands for it.
        val ghost = Id.of(ByteArray(32) { 9 }).toString()
        account.database.collectionQueries.insert(
            collectionId = ghost,
            accountId = account.accountId,
            data = account.database.collectionQueries
                .getByCollectionId(collection)
                .executeAsOne()
                .data_
                .copy(collectionId = ghost),
        )
        val answer = account.saver.save(
            account.database,
            account.accountId,
            NativeSave(listOf(NativeChange.CollectionName(ghost, "Ghost"))),
            account.now,
        )
        assertEquals(NativeSaveAnswer.Refused(NativeRefusal.NoEdit), answer)
        account.database.collectionQueries.deleteByCollectionId(ghost)
    }

    @Test
    fun `a save of several items is written whole or not at all`() {
        val first = noteRow("First")
        val second = noteRow("Second")
        account.add(first)
        account.add(second)
        val entries = account.count("nativeEntry")
        val before = account.snapshot()
        val answer = account.save(
            NativeChange.Parts(first.cipherId, listOf(NativePartChange.Set("/name", text("Changed")))),
            NativeChange.Parts(second.cipherId, listOf(NativePartChange.Set("/notes", text("x".repeat(300_000))))),
        )
        assertEquals(NativeSaveAnswer.Refused(NativeRefusal.ValueTooLarge, "/notes"), answer)
        assertEquals(entries, account.count("nativeEntry"))
        assertEquals(before, account.snapshot())
        assertEquals("First", checkNotNull(account.cipher(first.cipherId)).data_.name)
    }

    @Test
    fun `a kind outside the format is refused at a new item, an edit of its kind and a copy`() {
        // Today the model's kinds are format 1's: a format without one stands for a newer model.
        val narrowed = withoutKind("Environment")
        val note = noteRow("Note")
        account.add(note)
        val entries = account.count("nativeEntry")
        val notInFormat = NativeSaveAnswer.Refused(NativeRefusal.NotInFormat, "/type")

        // A new item, which a copy from another account is too.
        assertEquals(notInFormat, account.saveWith(narrowed, NativeChange.NewItem(environmentRow("Env"))))
        // An edit of its kind, from two rows and as a part.
        val edited = environmentRow("Note", cipherId = note.cipherId)
        val rows = NativeChange.Rows(note, edited, parts = setOf("/type", "/secureNote", "/environment"))
        assertEquals(notInFormat, account.saveWith(narrowed, rows))
        val part = NativePartChange.Set("/type", text("Environment"))
        assertEquals(notInFormat, account.saveWith(narrowed, NativeChange.Parts(note.cipherId, listOf(part))))
        // A copy that sets its kind.
        val copy = NativeChange.Copy(note.cipherId, newCipherId(), parts = listOf(part))
        assertEquals(notInFormat, account.saveWith(narrowed, copy))
        assertEquals(entries, account.count("nativeEntry"))

        // Format 1 holds it; a copy of such an item, made from the values the account holds, is not checked.
        val env = environmentRow("Env")
        account.add(env)
        account.counts(account.saveWith(narrowed, NativeChange.Copy(env.cipherId, newCipherId())))
    }

    @Test
    fun `an enum value outside the format is refused at any depth, named by its path`() {
        val row = noteRow("Note")
        account.add(row)
        val entries = account.count("nativeEntry")
        val field = NativePartChange.Set(
            "/fields/${ids.drawn(1uL)}",
            """{"name":"a","type":"Linked","linkedId":"Login_Unknown"}""",
            whole = true,
        )
        val refused = assertIs<NativeSaveAnswer.Refused>(account.save(NativeChange.Parts(row.cipherId, listOf(field))))
        assertEquals(NativeRefusal.NotInFormat, refused.reason)
        val at = checkNotNull(refused.at)
        assertTrue(at.startsWith("/fields/") && at.endsWith("/linkedId"), at)
        assertEquals(
            NativeSaveAnswer.Refused(NativeRefusal.NotInFormat, "/customIcon"),
            account.save(
                NativeChange.Parts(row.cipherId, listOf(NativePartChange.Set("/customIcon", text("Unknown")))),
            ),
        )
        assertEquals(entries, account.count("nativeEntry"))
    }

    @Test
    fun `a copy keeps a held value with an enum outside the format`() {
        val row = noteRow("Note")
        account.add(row)
        account.writtenByNewerBuild(row.cipherId, "/customIcon", text("Unknown"))
        val field = """{"name":"a","type":"Linked","linkedId":"Login_Unknown"}"""
        account.writtenByNewerBuild(row.cipherId, "/fields/${ids.drawn(1uL)}", field)

        val saved = account.counts(account.save(NativeChange.Copy(row.cipherId, newCipherId())))
        val written = saved.entries.flatMap { account.payload(it).entries }.associate { it.toPair() }
        assertEquals(text("Unknown"), written["/customIcon"])
        assertTrue(written.any { (path, value) -> path.startsWith("/fields/") && value == field })
    }

    @Test
    fun `an ignored alert of a type outside the format is refused, not dropped`() {
        val narrowed = withoutAlert("duplicate")
        val alerts = mapOf(
            BitwardenCipher.IgnoreAlertType.DUPLICATE to BitwardenCipher.IgnoreAlertData(TEST_NOW),
        )
        val notInFormat = NativeSaveAnswer.Refused(NativeRefusal.NotInFormat, "/ignoredAlerts/duplicate")
        assertEquals(
            notInFormat,
            account.saveWith(narrowed, NativeChange.NewItem(noteRow("New").copy(ignoredAlerts = alerts))),
        )
        val note = noteRow("Note")
        account.add(note)
        val entries = account.count("nativeEntry")
        val ignored = note.copy(ignoredAlerts = alerts)
        listOf(setOf("/ignoredAlerts"), setOf("/ignoredAlerts/duplicate")).forEach { parts ->
            assertEquals(notInFormat, account.saveWith(narrowed, NativeChange.Rows(note, ignored, parts)))
        }
        assertEquals(
            notInFormat,
            account.saveWith(narrowed, NativeChange.Copy(note.cipherId, newCipherId(), view = ignored)),
        )
        assertEquals(entries, account.count("nativeEntry"))
        // A change that does not take its part leaves it out.
        account.counts(
            account.saveWith(narrowed, NativeChange.Rows(note, ignored.copy(favorite = true), setOf("/favorite"))),
        )
    }

    @Test
    fun `a value outside the format has a message of its own`() {
        assertEquals(
            TextHolder.Res(Res.string.error_native_refused_unsupported_type),
            NativeSaveRefusedException(NativeRefusal.NotInFormat).title,
        )
    }

    /** Saves [changes] with a saver of [format], then checks against a rebuild. */
    private fun NativeTestAccount.saveWith(
        format: FormatNames,
        vararg changes: NativeChange,
    ): NativeSaveAnswer {
        val at = now
        now += 1.seconds
        val answer = NativeSaver(primitives, format).save(database, accountId, NativeSave(changes.toList()), at)
        checkAgainstRebuild(at)
        return answer
    }

    private fun environmentRow(
        name: String,
        cipherId: String = newCipherId(),
    ) = noteRow(name, cipherId = cipherId).copy(
        type = BitwardenCipher.Type.Environment,
        secureNote = null,
        environment = BitwardenCipher.Environment(document = "A=1"),
    )

    private fun withToken(
        token: NativeAccountToken,
        block: () -> Unit,
    ) {
        account.database.accountQueries.insert(accountId = account.accountId, data = token)
        try {
            block()
        } finally {
            account.database.accountQueries.insert(accountId = account.accountId, data = account.token)
        }
    }
}

/** Format 1 without the kind [kind]: a model with a kind the format does not hold. */
private fun withoutKind(kind: String): FormatNames {
    val v1 = FormatNames.V1
    val names = v1.item
    val kinds = names.kinds - kind
    val type = names.shape.members.getValue("type").copy(shape = Shape.Enum(kinds.keys))
    val item = BodyNames(
        shape = Shape.Object(names.shape.members + ("type" to type)),
        split = names.split,
        naming = names.naming,
        kinds = kinds,
        leftOut = names.leftOut,
    )
    return FormatNames(v1.version, item, v1.view, v1.folder)
}

/** Format 1 without the alert type [type]: a model with an alert the format does not hold. */
private fun withoutAlert(type: String): FormatNames {
    val v1 = FormatNames.V1
    val names = v1.view
    val alerts = names.shape.members.getValue("ignoredAlerts")
    val narrowed = alerts.copy(shape = Shape.Object((alerts.shape as Shape.Object).members - type))
    val view = BodyNames(
        shape = Shape.Object(names.shape.members + ("ignoredAlerts" to narrowed)),
        split = names.split,
        naming = names.naming,
        kinds = names.kinds,
        leftOut = names.leftOut,
    )
    return FormatNames(v1.version, v1.item, view, v1.folder)
}
