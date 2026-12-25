package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.WritePlace
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Lists element by element: add, change, take out, empty, order;
 * an order with ids the row does not show; the same tag added twice; and a member the build
 * does not know, which a save of its value and of another part leave where it is.
 */
class NativeAccountSaveListsTest {
    private val account = newTestNativeAccount()
    private val ids = ItemIds(account.primitives)

    private val row = loginRow("Login", uris = listOf(uri("https://a.example"), uri("https://b.example")))

    /** The ids the save drew for the two addresses of the new item. */
    private val a: String
    private val b: String

    init {
        account.add(row)
        val uris = checkNotNull(account.cipher(row.cipherId)).data_.login!!.uris
        a = uris.single { it.uri == "https://a.example" }.elementId.value
        b = uris.single { it.uri == "https://b.example" }.elementId.value
    }

    @Test
    fun `add, change, take out, and empty a list`() {
        val added = editUris { it + uri("https://c.example") }
        val addedPath = account.openedWhat(added.single()).set.single()
        assertTrue(addedPath.startsWith("/login/uris/"))
        val c = addedPath.removePrefix("/login/uris/")
        assertEquals(listOf("https://a.example", "https://b.example", "https://c.example"), uris())

        val changed = editUris { values ->
            values.map { if (it.elementId.value == b) it.copy(uri = "https://bb.example") else it }
        }
        assertEquals(listOf("/login/uris/$b"), account.openedWhat(changed.single()).set)
        assertEquals(listOf("https://a.example", "https://bb.example", "https://c.example"), uris())

        val removed = editUris { values -> values.filterNot { it.elementId.value == a } }
        assertEquals(listOf("/login/uris/$a"), account.openedWhat(removed.single()).deleted)
        assertEquals(listOf("https://bb.example", "https://c.example"), uris())

        val emptied = saveParts(NativePartChange.EmptyList("/login/uris"))
        val emptiedPaths = account.openedWhat(emptied.single()).deleted.sorted()
        assertEquals(listOf("/login/uris/$b", "/login/uris/$c").sorted(), emptiedPaths)
        assertEquals(emptyList(), uris())
    }

    @Test
    fun `an order, with a new element named in the same save`() {
        val saved = editUris(ordered = true) { listOf(uri("https://c.example")) + it.reversed() }
        val what = account.openedWhat(saved.single())
        val c = what.set.single { it.startsWith("/login/uris/") }.removePrefix("/login/uris/")
        assertEquals("""["$c","$b","$a"]""", account.payload(saved.single())["/login/uris"])
        assertEquals(listOf("https://c.example", "https://b.example", "https://a.example"), uris())
    }

    @Test
    fun `an order keeps the places of the ids the row does not show`() {
        // An element whose value the device does not hold: there, and not shown.
        val hidden = ids.drawn(3uL)
        account.write(
            WritePlace.Collection(account.collection),
            item(),
            account.now.toEpochMilliseconds().toULong(),
            listOf(value("/login/uris/$hidden", """{"uri":"https://hidden.example"}""")),
            withPayload = false,
        )
        account.rebuild(account.now)
        // The order as it stands: a, b, then hidden by id. The user sees b, a: hidden goes
        // back after the nearest id before it that is still in the list.
        editUris(ordered = true) { it.reversed() }
        val order = account.database.transactionWithResult {
            val store = account.store()
            val answer = com.artemchep.keyguard.feature.nativeaccount.pass.answerItem(
                store,
                com.artemchep.keyguard.feature.nativeaccount.model.ItemKey(account.collection, item()),
            )
            val winner = answer.fields.getValue(FieldPath("/login/uris")).field.winner!!
            checkNotNull(store.payloadValues(winner)).byPath().getValue("/login/uris")
        }
        assertEquals("""["$b","$hidden","$a"]""", order)
        assertEquals(listOf("https://b.example", "https://a.example"), uris())
    }

    @Test
    fun `the same tag added twice is one element`() {
        val before = checkNotNull(account.cipher(row.cipherId)).data_
        val tag = BitwardenCipher.Tag("work")
        val after = before.copy(tags = listOf(tag, tag))
        val first = account.counts(account.save(NativeChange.Rows(before, after, setOf("/tags")))).entries
        val path = account.openedWhat(first.single()).set.single()
        assertEquals("/tags/${ids.tag(account.collection, item(), "work")}", path)
        val second = saveParts(NativePartChange.Set(path, """{"name":"work"}""", whole = true))
        assertEquals(path, account.openedWhat(second.single()).set.single())
        assertEquals(listOf(first.single()), account.openedWhat(second.single()).replaces)
        assertEquals(listOf(BitwardenCipher.Tag("work")), checkNotNull(account.cipher(row.cipherId)).data_.tags)
    }

    @Test
    fun `a member the build does not know survives a save of its value and of another part`() {
        val future = """{"uri":"https://a.example","future":{"x":1}}"""
        account.writtenByNewerBuild(row.cipherId, "/login/uris/$a", future)
        // The value as the model makes it, with one member changed: written over the one held.
        val model = checkNotNull(account.cipher(row.cipherId)).data_.login!!.uris.single { it.elementId.value == a }
        val changed = model.copy(match = BitwardenCipher.Login.Uri.MatchType.Exact)
        val made = json(BitwardenCipher.Login.Uri.serializer(), changed)
        val saved = saveParts(NativePartChange.Set("/login/uris/$a", made))
        val value = account.payload(saved.single()).getValue("/login/uris/$a")
        assertTrue(value.contains("\"future\":{\"x\":1}"), "The member this build does not know stays.")
        assertTrue(!value.contains("elementId"), "An element's value holds no id.")

        saveParts(NativePartChange.Set("/name", text("Renamed")))
        val held = account.database.transactionWithResult {
            val store = account.store()
            checkNotNull(store.payloadValues(saved.single())).byPath().getValue("/login/uris/$a")
        }
        assertEquals(value, held)
        val shown = checkNotNull(account.cipher(row.cipherId)).data_.login!!.uris.first()
        assertEquals(BitwardenCipher.Login.Uri.MatchType.Exact, shown.match)
    }

    private fun item(): Id = ItemIds.item(row.cipherId)!!

    private fun uris(): List<String?> = checkNotNull(account.cipher(row.cipherId)).data_.login!!.uris.map { it.uri }

    private fun editUris(
        ordered: Boolean = false,
        change: (List<BitwardenCipher.Login.Uri>) -> List<BitwardenCipher.Login.Uri>,
    ): List<Id> {
        val before = checkNotNull(account.cipher(row.cipherId)).data_
        val login = checkNotNull(before.login)
        val after = before.copy(login = login.copy(uris = change(login.uris)))
        val scope = setOf("/login/uris")
        val edit = NativeChange.Rows(before, after, scope, ordered = if (ordered) scope else emptySet())
        return account.counts(account.save(edit)).entries
    }

    private fun saveParts(vararg parts: NativePartChange): List<Id> =
        account.counts(account.save(NativeChange.Parts(row.cipherId, parts.toList()))).entries
}
