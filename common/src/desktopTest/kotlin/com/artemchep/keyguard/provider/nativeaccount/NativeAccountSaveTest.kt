package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeHandBack
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRefusal
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRowKind
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.save.NativeWorkedOut
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * The save: each kind of change it is given, what the entries it signs
 * set, delete and name as their stored bytes have them, and its three answers. Every save
 * ends with the fixture's check against a rebuild.
 */
@Suppress("TooManyFunctions") // One test for each kind of change, and the rows they share.
class NativeAccountSaveTest {
    private val account = newTestNativeAccount()
    private val ids = ItemIds(account.primitives)
    private val collection = account.collection.toString()

    @Test
    fun `a new item sets every part of its body, an order for each list of two, and its view`() {
        val folderId = newCipherId()
        account.saved(NativeChange.NewFolder(folder(folderId, "Work")))
        val written = fullRow(ids, 1_794_960_000_000uL, folderId = folderId)
        val saved = account.add(written)

        assertEquals(2, saved.entries.size, "One entry in the collection and one for the view.")
        val item = account.openedWhat(saved.entries[0])
        assertEquals(ItemIds.item(written.cipherId), item.item)
        assertEquals(emptyList(), item.deleted)
        assertEquals(emptyList(), item.replaces)
        val values = account.payload(saved.entries[0])
        assertEquals(item.set, values.keys.toList())
        assertEquals(text("Bank"), values["/name"])
        assertEquals(text("pw"), values["/login/password"])
        // The ids the row's elements hold are not taken: each is drawn, the order in them.
        val row = checkNotNull(account.cipher(written.cipherId)).data_
        val uriIds = row.login!!.uris.map { it.elementId.value }
        val given = written.login!!.uris.map { it.elementId.value } +
            written.fields.map { it.elementId.value } +
            written.passwordHistory.map { it.elementId.value }
        assertTrue(values.keys.none { path -> given.any { path.endsWith("/$it") } }, values.keys.toString())
        assertEquals(written.login!!.uris.map { it.uri }, row.login!!.uris.map { it.uri })
        assertEquals(json(ListSerializer(String.serializer()), uriIds), values["/login/uris"])
        assertTrue(uriIds.all { "/login/uris/$it" in values })
        assertTrue(values.keys.none { it.contains("passwordStrength") })
        val view = account.openedWhat(saved.entries[1])
        assertEquals(ids.view(account.collection, ItemIds.item(written.cipherId)!!), view.item)
        assertEquals(listOf("/favorite", "/folderId", "/ignoredAlerts/duplicate"), view.set)

        assertEquals("Bank", row.name)
        assertEquals(true, row.favorite)
        assertEquals(folderId, row.folderId)
        assertEquals(written.tags, row.tags)
        assertEquals(saved.rows.ciphers.getValue(written.cipherId).row, row)
    }

    @Test
    fun `parts of an item, and what the entry sets, deletes and names`() {
        val row = noteRow("Note", notes = "N")
        val first = account.add(row).entries.single()
        val saved = account.counts(
            account.save(
                NativeChange.Parts(
                    row.cipherId,
                    listOf(NativePartChange.Set("/name", text("Renamed")), NativePartChange.Delete("/notes")),
                ),
                reads = listOf(account.read(row.cipherId)),
            ),
        )
        val what = account.openedWhat(saved.entries.single())
        assertEquals(listOf("/name"), what.set)
        assertEquals(listOf("/notes"), what.deleted)
        assertEquals(listOf(first), what.replaces)
        assertEquals(mapOf("/name" to text("Renamed")), account.payload(saved.entries.single()))
        val shown = checkNotNull(account.cipher(row.cipherId))
        assertEquals("Renamed", shown.data_.name)
        assertNull(shown.data_.notes)
        assertEquals(saved.rows.ciphers.getValue(row.cipherId).revision, shown.dataRevCounter)
    }

    @Test
    fun `an item before and after, the change read off the two rows, elements by id`() {
        val row = loginRow("Login", uris = listOf(uri("https://a.example"), uri("https://b.example")))
        account.add(row)
        val before = checkNotNull(account.cipher(row.cipherId)).data_
        val changed = before.login!!.uris.single { it.uri == "https://b.example" }.elementId.value
        val after = before.copy(
            name = "Other",
            notes = "Not meant",
            login = before.login!!.copy(
                uris = before.login!!.uris.map {
                    if (it.elementId.value == changed) it.copy(uri = "https://c.example") else it
                } + uri("https://d.example"),
            ),
        )
        val saved = account.counts(account.save(NativeChange.Rows(before, after, setOf("/name", "/login/uris"))))
        val what = account.openedWhat(saved.entries.single())
        val added = what.set.single { it.startsWith("/login/uris/") && !it.endsWith(changed) }
        assertEquals(listOf("/login/uris/$changed", added, "/name").sorted(), what.set.sorted())
        val shown = checkNotNull(account.cipher(row.cipherId)).data_
        assertEquals("Other", shown.name)
        assertNull(shown.notes, "A part the writer did not mean is not written.")
        assertEquals(
            listOf("https://a.example", "https://c.example", "https://d.example"),
            shown.login!!.uris.map { it.uri },
        )
    }

    @Test
    fun `a copy is made from the values the account holds`() {
        val row = loginRow("Login", uris = listOf(uri("https://a.example"), uri("https://b.example")))
        account.add(row)
        val held = checkNotNull(account.cipher(row.cipherId)).data_.login!!.uris
        val id = held.single { it.uri == "https://a.example" }.elementId.value
        val textOrder = held.reversed().joinToString(",", "[", "]") { text(it.elementId.value) }
        // A member this build does not know, inside an element, and a part a copy never takes.
        account.writtenByNewerBuild(row.cipherId, "/login/uris/$id", """{"uri":"https://a.example","future":1}""")
        account.counts(
            account.save(
                NativeChange.Parts(
                    row.cipherId,
                    listOf(
                        NativePartChange.Set("/movedFrom", text("elsewhere"), whole = true),
                        NativePartChange.Set("/login/uris", textOrder),
                    ),
                ),
            ),
        )
        val copyId = newCipherId()
        val saved = account.counts(
            account.save(NativeChange.Copy(row.cipherId, copyId, listOf(NativePartChange.Set("/name", text("Copy"))))),
        )
        val values = account.payload(saved.entries.single())
        assertEquals(text("Copy"), values["/name"])
        assertNull(values["/movedFrom"])
        val elements = values.filterKeys { it.startsWith("/login/uris/") }
        assertEquals(2, elements.size)
        assertTrue(elements.keys.none { it.endsWith(id) }, "The elements get ids of the new item.")
        assertTrue(elements.values.any { it.contains("\"future\":1") }, "A member this build does not know goes along.")
        val copy = checkNotNull(account.cipher(copyId)).data_
        assertEquals(listOf("https://b.example", "https://a.example"), copy.login!!.uris.map { it.uri })

        // An attachment whose file is not sealed again names the item's own blob: refused.
        account.blobSealed("0a".repeat(32), fileSize = 1)
        val withFile = noteRow("File").copy(
            attachments = listOf(
                BitwardenCipher.Attachment.Remote(
                    id = ids.drawn(3uL),
                    url = "kgblob:" + "0a".repeat(32),
                    fileName = "a",
                    keyBase64 = TEST_FILE_KEY_BASE64,
                    size = 1,
                ),
            ),
        )
        account.add(withFile)
        assertEquals(
            NativeRefusal.BlobOfAnotherItem,
            assertIs<NativeSaveAnswer.Refused>(
                account.save(NativeChange.Copy(withFile.cipherId, newCipherId())),
            ).reason,
        )
    }

    @Test
    fun `a copy carries a part a later build added, and no other path it does not know`() {
        val row = noteRow("Note")
        account.add(row)
        account.writtenByNewerBuild(row.cipherId, "/future/part", text("x"))
        account.writtenByNewerBuild(row.cipherId, "/identity/future", text("y"))
        // Inside a list, and below a part: no part of format 1, whatever builds come later.
        account.writtenByNewerBuild(row.cipherId, "/fields/a/b", text("z"))
        account.writtenByNewerBuild(row.cipherId, "/notes/x", text("w"))

        val saved = account.counts(account.save(NativeChange.Copy(row.cipherId, newCipherId())))
        val values = account.payload(saved.entries.single())
        assertEquals(text("x"), values["/future/part"])
        assertEquals(text("y"), values["/identity/future"])
        assertNull(values["/fields/a/b"])
        assertNull(values["/notes/x"])
    }

    @Test
    fun `a new item writes what it carries, and refuses a path this build knows`() {
        val row = noteRow("Note")
        val saved = account.counts(
            account.save(NativeChange.NewItem(row, carried = mapOf("/future/part" to text("x")))),
        )
        assertEquals(text("x"), account.payload(saved.entries.single())["/future/part"])
        listOf("/name", "/fields/a", "/notes/x").forEach { path ->
            val refused = account.save(NativeChange.NewItem(noteRow("Other"), carried = mapOf(path to text("x"))))
            assertEquals(NativeRefusal.NotAPart, assertIs<NativeSaveAnswer.Refused>(refused).reason, path)
        }
    }

    @Test
    fun `the person's own goes to their view`() {
        val row = noteRow("Note")
        account.add(row)
        val saved = account.counts(
            account.save(NativeChange.View(row.cipherId, listOf(NativePartChange.Set("/favorite", "true")))),
        )
        val what = account.openedWhat(saved.entries.single())
        assertEquals(ids.view(account.collection, ItemIds.item(row.cipherId)!!), what.item)
        assertEquals(listOf("/favorite"), what.set)
        assertEquals(true, checkNotNull(account.cipher(row.cipherId)).data_.favorite)
        val entry = account.database.nativeEntryQueries
            .getByEntryId(account.accountId, saved.entries.single().toByteArray())
            .executeAsOne()
        assertEquals(account.account, Id.of(entry.auth), "Written in the private part, under the person.")
    }

    @Test
    fun `a collection's name`() {
        val saved = account.counts(account.save(NativeChange.CollectionName(collection, "Personal")))
        assertEquals(ItemIds.CollectionItem, account.openedWhat(saved.entries.single()).item)
        val row = account.database.collectionQueries.getByCollectionId(collection).executeAsOne()
        assertEquals("Personal", row.data_.name)
        assertEquals(saved.rows.collections.getValue(collection).revision, row.revision)
    }

    @Test
    fun `what a device works out signs nothing, and is dropped where the row was written since`() {
        val row = loginRow("Login", password = "secret")
        account.add(row)
        val revision = checkNotNull(account.cipher(row.cipherId)).dataRevCounter
        val entries = account.count("nativeEntry")
        val strength = BitwardenCipher.Login.PasswordStrength(password = "secret", crackTimeSeconds = 10, version = 1)
        assertIs<NativeSaveAnswer.Saved>(account.workedOut(NativeWorkedOut(row.cipherId, revision, strength)))
        assertEquals(entries, account.count("nativeEntry"), "It signs nothing.")
        assertEquals(strength, checkNotNull(account.cipher(row.cipherId)).data_.login!!.passwordStrength)

        assertEquals(
            NativeSaveAnswer.HandedBack(listOf(NativeHandBack.RowChanged(NativeRowKind.Cipher, row.cipherId))),
            account.workedOut(NativeWorkedOut(row.cipherId, revision, strength)),
        )
        // The password changed: the strength it had goes with it.
        account.counts(
            account.save(
                NativeChange.Parts(row.cipherId, listOf(NativePartChange.Set("/login/password", text("other")))),
            ),
        )
        assertNull(checkNotNull(account.cipher(row.cipherId)).data_.login!!.passwordStrength)
    }

    @Test
    fun `a member of a newer build that format 1 lacks stays where this build edits another`() {
        val row = sshKeyRow()
        account.add(row)
        account.writtenByNewerBuild(row.cipherId, "/sshKey", """{"privateKey":"a","future":{"x":1}}""")
        val saved = account.counts(
            account.save(
                NativeChange.Parts(row.cipherId, listOf(NativePartChange.Set("/sshKey", """{"privateKey":"b"}"""))),
            ),
        )
        assertEquals(
            parse("""{"privateKey":"b","future":{"x":1}}"""),
            parse(account.payload(saved.entries.single()).getValue("/sshKey")),
        )
        assertEquals("b", checkNotNull(account.cipher(row.cipherId)).data_.sshKey!!.privateKey)
    }

    @Test
    fun `a member format 1 does not name is not signed`() {
        val row = loginRow("Login", uris = listOf(uri("https://a.example")))
        account.add(row)
        val id = checkNotNull(account.cipher(row.cipherId)).data_.login!!.uris.single().elementId.value
        val saved = account.counts(
            account.save(
                NativeChange.Parts(
                    row.cipherId,
                    listOf(
                        NativePartChange.Set("/sshKey", """{"privateKey":"a","extra":1}"""),
                        NativePartChange.Set("/login/uris/$id", """{"uri":"https://b","extra":1}"""),
                        NativePartChange.Set(
                            "/fields/${ids.drawn(1uL)}",
                            """{"name":"n","type":"Text","extra":1}""",
                            whole = true,
                        ),
                    ),
                ),
            ),
        )
        val values = account.payload(saved.entries.single())
        assertEquals(3, values.size)
        assertTrue(values.values.none { it.contains("extra") }, values.toString())
        assertEquals(parse("""{"privateKey":"a"}"""), parse(values.getValue("/sshKey")))
    }

    @Test
    fun `an edit of an SSH key keeps what a newer build wrote in a bookmark it does not change`() {
        val row = sshKeyRow()
        account.add(row)
        account.writtenByNewerBuild(
            row.cipherId,
            "/sshKey",
            """{"privateKey":"a","bookmarks":[{"url":"ssh://a","future":1},{"url":"ssh://b","future":2}]}""",
        )
        val made = """{"privateKey":"a","bookmarks":""" +
            """[{"url":"ssh://a"},{"name":"B","url":"ssh://b"},{"url":"ssh://c"}]}"""
        val saved = account.counts(
            account.save(NativeChange.Parts(row.cipherId, listOf(NativePartChange.Set("/sshKey", made)))),
        )
        assertEquals(
            parse(
                """{"privateKey":"a","bookmarks":[""" +
                    """{"url":"ssh://a","future":1},{"name":"B","url":"ssh://b","future":2},{"url":"ssh://c"}]}""",
            ),
            parse(account.payload(saved.entries.single()).getValue("/sshKey")),
        )
    }

    @Test
    fun `an edit of an address keeps what a newer build wrote in a signature, by its fingerprint`() {
        val row = loginRow("Login", uris = listOf(uri("https://a.example")))
        account.add(row)
        val id = checkNotNull(account.cipher(row.cipherId)).data_.login!!.uris.single().elementId.value
        account.writtenByNewerBuild(
            row.cipherId,
            "/login/uris/$id",
            """{"uri":"https://a.example","signatures":[{"certFingerprintSha256":"AA","future":1}]}""",
        )
        val made = """{"uri":"https://b.example","signatures":""" +
            """[{"certFingerprintSha256":"BB"},{"certFingerprintSha256":"AA"}]}"""
        val saved = account.counts(
            account.save(
                NativeChange.Parts(row.cipherId, listOf(NativePartChange.Set("/login/uris/$id", made))),
            ),
        )
        assertEquals(
            parse(
                """{"uri":"https://b.example","signatures":""" +
                    """[{"certFingerprintSha256":"BB"},{"certFingerprintSha256":"AA","future":1}]}""",
            ),
            parse(account.payload(saved.entries.single()).getValue("/login/uris/$id")),
        )
    }

    @Test
    fun `a save that changes only what format 1 does not name signs nothing`() {
        val row = sshKeyRow()
        account.add(row)
        val entries = account.count("nativeEntry")
        val saved = account.counts(
            account.save(
                NativeChange.Parts(
                    row.cipherId,
                    listOf(NativePartChange.Set("/sshKey", """{"privateKey":"a","extra":1}""")),
                ),
            ),
        )
        assertEquals(emptyList(), saved.entries)
        assertEquals(entries, account.count("nativeEntry"))
    }

    private fun sshKeyRow() = noteRow("Key").copy(
        type = BitwardenCipher.Type.SshKey,
        secureNote = null,
        sshKey = BitwardenCipher.SshKey(privateKey = "a"),
    )

    private fun parse(text: String) = Json.parseToJsonElement(text)

    private fun folder(
        folderId: String,
        name: String,
    ) = BitwardenFolder(
        accountId = "",
        folderId = folderId,
        revisionDate = Instant.fromEpochMilliseconds(0),
        service = BitwardenService(),
        name = name,
    )
}
