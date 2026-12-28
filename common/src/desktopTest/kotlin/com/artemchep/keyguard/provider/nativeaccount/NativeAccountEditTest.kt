package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.common.exception.NativeSaveRefusedException
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.model.create.StaleEditException
import com.artemchep.keyguard.common.model.icon.EntryImage
import com.artemchep.keyguard.common.service.editor.DraftTarget
import com.artemchep.keyguard.common.service.editor.EditorDraftStore
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.ElementId
import com.artemchep.keyguard.core.store.bitwarden.KeePassIcon
import com.artemchep.keyguard.core.store.bitwarden.withoutElementIds
import com.artemchep.keyguard.feature.confirmation.organization.FolderInfo
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadFile
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadRef
import com.artemchep.keyguard.provider.bitwarden.usecase.FavouriteCipherByIdImpl
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRefusal
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The edit screen through `AddCipher` on an item of a native account: a new item is the
 * request's row, and an edit signs exactly the parts that the form as saved changes against the
 * form as the item opens it, read back from the stored bytes. Each call ends with the fixture's
 * check against a rebuild.
 */
@Suppress("TooManyFunctions") // One test for each kind of edit.
class NativeAccountEditTest {
    private val writers = NativeWritersHarness()
    private val harness = writers.harness
    private val account = harness.account
    private val ids = ItemIds(account.primitives)

    /** A login with every kind of member, in the account. */
    private fun stored(transform: (BitwardenCipher) -> BitwardenCipher = { it }): BitwardenCipher =
        harness.add(transform(fullRow(ids, CLOCK)))

    /** Edits [row] as the form does with [edit], and gives what it signed. */
    private fun edit(
        row: BitwardenCipher,
        edit: CreateRequest.() -> CreateRequest,
    ) = runBlocking {
        val request = writers.edited(writers.secretOf(row.cipherId), edit)
        harness.signed { writers.save(row.cipherId, request) }
    }

    @Test
    fun `a new item is the request's row, and each element has an id`() = runBlocking<Unit> {
        val source = fullRow(ids, CLOCK).withoutElementIds()
        val request = writers.created(source)
        lateinit var cipherId: String
        val signed = harness.signed { cipherId = writers.save(null, request) }
        val row = harness.stored(cipherId)

        assertEquals(2, signed.size, "The item's entry and its view's.")
        assertEquals(source.name, row.name)
        assertEquals(source.notes, row.notes)
        assertEquals(source.login!!.username, row.login!!.username)
        assertEquals(source.login!!.password, row.login!!.password)
        assertEquals(source.login!!.totp, row.login!!.totp)
        assertEquals(source.login!!.uris.map { it.uri }, row.login!!.uris.map { it.uri })
        assertEquals(
            source.login!!.fido2Credentials.map { it.credentialId },
            row.login!!.fido2Credentials.map { it.credentialId },
        )
        assertEquals(source.fields, row.fields)
        assertEquals(source.tags, row.tags)
        assertEquals(source.links, row.links)
        assertEquals(true, row.favorite)
        assertNotNull(row.login!!.passwordRevisionDate)
        val elementIds = row.fields.map { it.elementId } +
            row.login!!.uris.map { it.elementId } +
            row.login!!.fido2Credentials.map { it.elementId }
        assertTrue(elementIds.none { it.isEmpty() }, "Each element has an id.")
        assertEquals(elementIds.size, elementIds.map { it.value }.toSet().size, "No id twice.")
    }

    @Test
    fun `an edit that changes nothing signs nothing`() {
        val row = stored()
        val revision = checkNotNull(account.cipher(row.cipherId)).dataRevCounter
        assertEquals(emptyList(), edit(row) { this })
        assertEquals(revision, checkNotNull(account.cipher(row.cipherId)).dataRevCounter)
    }

    @Test
    fun `what the edit code attaches to an item its user left alone is not signed`() {
        // A hidden field with no name reads as changed to the edit code on every save, which
        // makes an earlier password of it. It does so for the item untouched too: no edit.
        val row = stored {
            val unnamed = BitwardenCipher.Field(value = "secret", type = BitwardenCipher.Field.Type.Hidden)
            it.copy(fields = it.fields + unnamed)
        }
        assertEquals(emptyList(), edit(row) { this })
        edit(row) { copy(title = "Bank 2") }
            .assertParts(setOf("/name"))
        assertEquals(row.passwordHistory.size, harness.stored(row.cipherId).passwordHistory.size)
    }

    @Test
    fun `an image and its fallback survive edits and can be reset`() {
        val row = stored()
        val png = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGMQDJ35HwADeQH/CRbg0gAAAABJRU5ErkJggg=="
        val image = EntryImage(png = png)
        edit(row) { copy(customIcon = KeePassIcon.HomeBanking, iconImage = image) }
            .assertParts(setOf("/customIcon", "/iconImage"))
        edit(row) { copy(title = "Renamed") }.assertParts(setOf("/name"))
        val saved = harness.stored(row.cipherId)
        assertEquals(KeePassIcon.HomeBanking, saved.customIcon)
        assertEquals(image, saved.iconImage)
        edit(row) { copy(customIcon = KeePassIcon.Key) }.assertParts(
            setOf("/iconImage"),
            deleted = setOf("/customIcon"),
        )
        assertEquals(null, harness.stored(row.cipherId).customIcon)
        assertEquals(EntryImage.None, harness.stored(row.cipherId).iconImage)
    }

    @Test
    fun `one text changed signs that part`() {
        val row = stored()
        edit(row) { copy(title = "Bank 2", note = "Branch 13") }
            .assertParts(setOf("/name", "/notes"))
        assertEquals("Bank 2", harness.stored(row.cipherId).name)
    }

    @Test
    fun `fields changed, added and taken out are those elements`() {
        val row = stored()
        val (pin, question) = row.fields
        edit(row) {
            copy(
                fields = persistentListOf(
                    fields[1].copy(value = "B"),
                    DSecret.Field(name = "New", value = "x", type = DSecret.Field.Type.Text),
                ),
            )
        }.assertParts(
            // A hidden field taken out goes into the history, as the form does it.
            set = setOf("/fields/${question.elementId}", "/fields/+", "/passwordHistory/+"),
            deleted = setOf("/fields/${pin.elementId}"),
            known = drawnIds(row),
        )
        val after = harness.stored(row.cipherId)
        assertEquals(listOf("Q" to "B", "New" to "x"), after.fields.map { it.name to it.value })
        assertEquals(question.elementId.value, after.fields.first().elementId.value, "An edited element keeps its id.")
    }

    @Test
    fun `addresses changed, added and taken out are those elements`() {
        val row = stored()
        val (first, second) = row.login!!.uris
        edit(row) {
            copy(
                uris = persistentListOf(
                    uris[0].copy(uri = "https://c.example"),
                    DSecret.Uri(uri = "https://d.example"),
                ),
            )
        }.assertParts(
            set = setOf("/login/uris/${first.elementId}", "/login/uris/+"),
            deleted = setOf("/login/uris/${second.elementId}"),
            known = drawnIds(row),
        )
        val after = harness.stored(row.cipherId)
        assertEquals(listOf("https://c.example", "https://d.example"), after.login!!.uris.map { it.uri })
    }

    @Test
    fun `passkeys changed, added and taken out are those elements`() {
        val row = stored { full ->
            val passkey = full.login!!.fido2Credentials.single()
            full.copy(
                login = full.login!!.copy(
                    fido2Credentials = listOf(
                        passkey,
                        passkey.copy(credentialId = "cred-2", elementId = ElementId(ids.drawn(CLOCK))),
                    ),
                ),
            )
        }
        val (first, second) = row.login!!.fido2Credentials
        edit(row) {
            val kept = fido2Credentials[0].copy(userName = "renamed")
            val added = kept.copy(credentialId = "cred-3", elementId = ElementId.Empty)
            copy(fido2Credentials = persistentListOf(kept, added))
        }.assertParts(
            set = setOf("/login/fido2Credentials/${first.elementId}", "/login/fido2Credentials/+"),
            deleted = setOf("/login/fido2Credentials/${second.elementId}"),
            known = drawnIds(row),
        )
        assertEquals(
            listOf("cred", "cred-3"),
            harness.stored(row.cipherId).login!!.fido2Credentials.map { it.credentialId },
        )
    }

    @Test
    fun `tags and links added and taken out are those elements, a tag named as the row holds it`() {
        val linked = harness.add(noteRow("Linked"))
        val row = stored { it.copy(tags = listOf(BitwardenCipher.Tag("Work "), BitwardenCipher.Tag("home"))) }
        val item = checkNotNull(ItemIds.item(row.cipherId))
        val tagId = { name: String -> ids.tag(account.collection, item, name) }
        val oldLink = row.links.single().remoteCipherId
        edit(row) {
            // The form shows the tag trimmed, "Work".
            assertEquals(listOf("Work", "home"), tags)
            copy(
                tags = persistentListOf("home", "travel"),
                links = persistentListOf(DSecret.Link(linked.cipherId)),
            )
        }.assertParts(
            set = setOf("/tags/${tagId("travel")}", "/links/${linked.cipherId}"),
            deleted = setOf("/tags/${tagId("Work ")}", "/links/$oldLink"),
            known = setOf(tagId("travel"), tagId("Work "), linked.cipherId, oldLink),
        )
        val after = harness.stored(row.cipherId)
        assertEquals(listOf("home", "travel"), after.tags.map { it.name })
        assertEquals(listOf(linked.cipherId), after.links.map { it.remoteCipherId })
    }

    @Test
    fun `a list put in another order signs its order only`() {
        val row = stored()
        edit(row) {
            copy(uris = uris.reversed().toPersistentList(), fields = fields.reversed().toPersistentList())
        }.assertParts(setOf("/login/uris", "/fields"), known = drawnIds(row))
        val after = harness.stored(row.cipherId)
        assertEquals(row.login!!.uris.map { it.uri }.reversed(), after.login!!.uris.map { it.uri })
        assertEquals(row.fields.map { it.elementId.value }.reversed(), after.fields.map { it.elementId.value })
    }

    @Test
    fun `a field added and put before the fields that were there signs its order`() {
        val row = stored()
        edit(row) {
            val added = DSecret.Field(name = "New", value = "x", type = DSecret.Field.Type.Text)
            copy(fields = (listOf(added) + fields).toPersistentList())
        }.assertParts(setOf("/fields/+", "/fields"), known = drawnIds(row))
        assertEquals(listOf("New", "PIN", "Q"), harness.stored(row.cipherId).fields.map { it.name })
    }

    @Test
    fun `an address whose text is unchanged keeps its certificates where a restored form lost them`() {
        val row = stored()
        assertTrue(row.login!!.uris.any { it.signatures.isNotEmpty() })
        // A form restored after the app was killed: each address with its id, none with its
        // certificates; its user changed the name only.
        edit(row) {
            copy(title = "Bank 2", uris = uris.map { it.copy(signatures = emptyList()) }.toPersistentList())
        }.assertParts(setOf("/name"))
        assertEquals(
            row.login!!.uris.map { it.uri to it.signatures },
            harness.stored(row.cipherId).login!!.uris.map { it.uri to it.signatures },
        )
    }

    @Test
    fun `an edit of an item deleted for good since fails and makes no item`() = runBlocking<Unit> {
        val row = stored()
        val request = writers.edited(writers.secretOf(row.cipherId)) { copy(title = "Back") }
        account.purge(listOf(checkNotNull(ItemIds.item(row.cipherId))))
        assertEquals(0L, account.count("cipher"))
        val signed = harness.signed {
            assertFailsWith<StaleEditException> { writers.save(row.cipherId, request) }
        }
        assertEquals(emptyList(), signed)
        assertEquals(0L, account.count("cipher"), "No item comes back under a new id.")
    }

    @Test
    fun `a password changed is signed with its date and the earlier password`() {
        val row = stored()
        edit(row) { copy(login = login.copy(password = "new")) }
            .assertParts(
                set = setOf("/login/password", "/login/passwordRevisionDate", "/passwordHistory/+"),
                known = drawnIds(row),
            )
        val after = harness.stored(row.cipherId)
        assertEquals("new", after.login!!.password)
        assertNotEquals(row.login!!.passwordRevisionDate, after.login!!.passwordRevisionDate)
        assertEquals(listOf("old", "pw"), after.passwordHistory.map { it.password })
    }

    @Test
    fun `the favourite and the folder go to the person's view`() {
        val folderId = writers.folder("Work")
        val row = stored()
        edit(row) {
            copy(favorite = false, ownership2 = ownership2!!.copy(folder = FolderInfo.Id(folderId)))
        }.assertParts(setOf("/favorite", "/folderId"))
        val after = harness.stored(row.cipherId)
        assertEquals(false, after.favorite)
        assertEquals(folderId, after.folderId)
    }

    @Test
    fun `a stale native edit keeps its draft until a reviewed save commits`() = runBlocking<Unit> {
        val row = stored()
        val store = EditorDraftStore(harness.manager)
        val target = DraftTarget(row.accountId, "login", cipherId = row.cipherId)
        val draft = assertNotNull(store.open(target, null))
        draft.checkpoint("draft")
        val stale = writers.edited(writers.secretOf(row.cipherId)) {
            copy(title = "Reviewed", draftLease = draft.token)
        }
        edit(row) { copy(note = "Incoming") }
        assertFailsWith<StaleEditException> { writers.save(row.cipherId, stale) }
        val restored = assertNotNull(store.open(target, draft.id))
        assertEquals("draft", restored.restored)
        edit(row) { copy(title = "Reviewed", draftLease = restored.token) }.assertParts(setOf("/name"))
        restored.checkpoint("late")
        assertEquals(null, store.open(target, restored.id)?.restored)
        assertEquals("Incoming", harness.stored(row.cipherId).notes)
    }

    @Test
    fun `an edit on a stale revision fails and writes nothing`() = runBlocking<Unit> {
        val row = stored()
        val opened = writers.secretOf(row.cipherId)
        FavouriteCipherByIdImpl(harness.modifyCipherById)(setOf(row.cipherId), false).bind()
        val revision = checkNotNull(account.cipher(row.cipherId)).dataRevCounter
        val signed = harness.signed {
            assertFailsWith<StaleEditException> {
                writers.save(row.cipherId, writers.edited(opened) { copy(title = "Stale") })
            }
        }
        assertEquals(emptyList(), signed)
        assertEquals(revision, checkNotNull(account.cipher(row.cipherId)).dataRevCounter)
        assertEquals("Bank", harness.stored(row.cipherId).name)
    }

    @Test
    fun `a staged file brought into a native account fails and writes nothing`() = runBlocking<Unit> {
        val row = stored()
        // An upload staged for another provider is not a native blob.
        val attachment = CreateRequest.Attachment.Staged(
            id = "file",
            name = "a.txt",
            keyBase64 = "a2V5",
            file = PendingUploadFile(ref = PendingUploadRef("/tmp/a.bin"), plainSize = 1, encryptedSize = 64),
        )
        val folders = account.count("folder")
        val signed = harness.signed {
            val edit = assertFailsWith<NativeSaveRefusedException> {
                writers.save(
                    row.cipherId,
                    writers.edited(writers.secretOf(row.cipherId)) { copy(attachments = persistentListOf(attachment)) },
                )
            }
            assertEquals(NativeRefusal.FileNotSealed, edit.reason)
            val create = assertFailsWith<NativeSaveRefusedException> {
                val request = writers.created(noteRow("New"), folder = FolderInfo.New("Made for it"))
                writers.save(null, request.copy(attachments = persistentListOf(attachment)))
            }
            assertEquals(NativeRefusal.FileNotSealed, create.reason)
        }
        assertEquals(emptyList(), signed)
        assertEquals(folders, account.count("folder"), "No folder is made for it.")
        assertEquals(1L, account.count("cipher"))
    }

    @Test
    fun `a member the form does not carry survives an edit`() = runBlocking<Unit> {
        val row = stored()
        val question = row.fields[1]
        val value = """{"name":"Q","value":"A","type":"Text","future":{"kept":true}}"""
        account.writtenByNewerBuild(row.cipherId, "/fields/${question.elementId}", value)
        val before = harness.entryIds()
        edit(harness.stored(row.cipherId)) {
            copy(fields = persistentListOf(fields[0], fields[1].copy(value = "B")))
        }.assertParts(setOf("/fields/${question.elementId}"), known = drawnIds(row))
        val entry = (harness.entryIds() - before).single()
        val held = account.payload(Id.parseHex(entry)).getValue("/fields/${question.elementId}")
        val element = kotlinx.serialization.json.Json.parseToJsonElement(held).jsonObject
        assertEquals(JsonPrimitive("B"), element["value"])
        assertEquals(JsonObject(mapOf("kept" to JsonPrimitive(true))), element["future"])
    }

    @Test
    fun `a part a later build added stays where the form edits another of its object`() {
        val row = harness.add(
            noteRow("Identity").copy(
                type = BitwardenCipher.Type.Identity,
                secureNote = null,
                identity = BitwardenCipher.Identity(firstName = "A"),
            ),
        )
        val later = account.writtenByNewerBuild(row.cipherId, "/identity/future", "\"kept\"")
        edit(harness.stored(row.cipherId)) { copy(identity = identity.copy(firstName = "B")) }
            .assertParts(setOf("/identity/firstName"))
        assertEquals("B", harness.stored(row.cipherId).identity!!.firstName)
        assertEquals("\"kept\"", account.payload(later)["/identity/future"])
    }

    private companion object {
        const val CLOCK = 1_794_960_000_000uL
    }
}
