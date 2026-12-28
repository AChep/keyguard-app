package com.artemchep.keyguard.feature.nativeaccount.write

import com.artemchep.keyguard.feature.nativeaccount.body.Bodies
import com.artemchep.keyguard.feature.nativeaccount.body.BodyLayout
import com.artemchep.keyguard.feature.nativeaccount.body.FormatNames
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.body.sameJson
import com.artemchep.keyguard.feature.nativeaccount.codec.CollectionKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.CreateFields
import com.artemchep.keyguard.feature.nativeaccount.codec.GenesisFields
import com.artemchep.keyguard.feature.nativeaccount.codec.NameRecords
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeCryptoAdapter
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Recovery
import com.artemchep.keyguard.feature.nativeaccount.codec.RecoveryKit
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.Signatures
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.codec.ok
import com.artemchep.keyguard.feature.nativeaccount.item.Shown
import com.artemchep.keyguard.feature.nativeaccount.model.Account
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A private account on one device, made and changed by the writer with the native library:
 * every object is read back from its bytes by the codec, every signature and seal checked, the
 * statements taken by the rules, and the entries judged by a pass. After each change the body
 * made from the winning values is the one written.
 */
class WriterRoundTripTest {
    private val crypto = NativeCryptoAdapter
    private val primitives = Primitives(crypto)
    private val writer = StatementWriter(primitives)
    private val ids = ItemIds(primitives)
    private val items = Bodies(BodyLayout.collectionItem(FormatNames.V1), ids)
    private val views = Bodies(BodyLayout.view(FormatNames.V1), ids)

    // What the caller draws, and the keys it makes of the seeds.
    private val personSeed = crypto.randomBytes(32)
    private val sealingSecret = crypto.randomBytes(32)
    private val code = crypto.randomBytes(32)
    private val deviceSeed = crypto.randomBytes(32)
    private val person = crypto.personKey(primitives, personSeed)

    private val made = assertIs<Signed.Done<NewAccount>>(
        writer.newPrivateAccount(
            name = "Me",
            secrets = NewAccountSecrets(personSeed, sealingSecret, code, deviceSeed, crypto.randomBytes(32)),
            person = person,
            device = crypto.deviceKey(primitives, deviceSeed),
        ),
    ).value
    private val genesis = Statements(primitives).read(made.genesis.bytes).ok()
    private val genesisFields = genesis.fields.kind as GenesisFields
    private val signer = PersonSigner(person, genesisFields.signKey, genesisFields.sealKey, genesisFields.pqSignKey)
    private val device = WritingDevice(primitives, emptyHoldings(), deviceSeed, sealingSecret)

    @Test
    fun `a private account made and changed by the writer reads back and shows what was written`() {
        checkAccount()
        device.take(made.genesis)
        device.take(made.deviceAdd)
        val collection = makeCollection()
        val item = Id.of(crypto.randomBytes(16))
        val itemKey = ItemKey(collection, item)
        val place = WritePlace.Collection(collection)
        val time = 1_794_816_000_000uL

        // A new item: several fields, the elements of two lists, and an order; each id drawn.
        val given = json(NEW_ITEM)
        val created = device.write(place, item, time, items.parts(given, collection, item, time).parts, emptyList())
            .single()
        val first = device.body(itemKey, items)
        val u1 = uriId(first, "https://a.example")
        assertTrue(listOf(u1, uriId(first, "https://b.example")).none { it == "u1" || it == "u2" })
        assertBody(itemKey, items, complete(given.withIds(first)))

        // The person's view of it, in the private part.
        val view = ids.view(collection, item)
        val viewKey = ItemKey(made.account, view)
        val marked = json("""{"favorite":true,"ignoredAlerts":{"duplicate":{"createdAt":"2026-11-18T00:00:00Z"}}}""")
        val viewParts = views.parts(marked, made.account, view, time + 1u).parts
        assertEquals(listOf("/favorite", "/ignoredAlerts/duplicate"), viewParts.map { it.path })
        val viewEntry = device.write(WritePlace.PrivatePart, view, time + 1u, viewParts, emptyList()).single()
        assertEquals(KeyRef.OfPrivatePart(made.account), viewEntry.key)
        assertBody(viewKey, views, marked)

        // A change that names the first: a new password, and one address changed by its id.
        val second = json(
            first.toString().replace("\"pw\"", "\"pw2\"").replace("https://a.example", "https://c.example"),
        )
        val scope = setOf("/login/password", "/login/uris")
        val change = items.change(first, second, scope, emptySet(), item, collection, time + 2u)
        assertEquals(listOf("/login/password", "/login/uris/$u1"), change.set.map { it.path })
        val replacing = device.write(place, item, time + 2u, change.set, change.deleted).single()
        assertEquals(setOf(created.id), replacing.change.replaces)
        assertEquals(created.id, replacing.prev)
        assertBody(itemKey, items, complete(second))

        // A delete: an entry with no payload.
        val third = JsonObject(second - "notes")
        val delete = items.change(second, third, setOf("/notes"), emptySet(), item, collection, time + 3u)
        val deleting = device.write(place, item, time + 3u, delete.set, delete.deleted).single()
        assertEquals(setOf(FieldPath("/notes")), deleting.change.deleted)
        assertTrue(!device.holdsPayload(deleting.id))
        assertEquals(Shown.Deleted(deleting.id), device.answer(itemKey).fields.getValue(FieldPath("/notes")).shown)
        assertBody(itemKey, items, complete(third))

        // A change too large for one payload, split by path into two entries of the chain.
        val large = "x".repeat(150_000)
        val fourth = JsonObject(
            third + ("notes" to Json.parseToJsonElement("\"$large\"")) +
                ("secureNote" to Json.parseToJsonElement("""{"text":"$large"}""")),
        )
        val bulky = items.change(third, fourth, setOf("/notes", "/secureNote"), emptySet(), item, collection, time + 4u)
        val split = device.write(place, item, time + 4u, bulky.set, bulky.deleted)
        assertEquals(2, split.size)
        assertEquals(split[0].id, split[1].prev)
        assertEquals(setOf(deleting.id), split[0].change.replaces + split[1].change.replaces)
        // A login shows no note's object: that value is held and not shown.
        assertBody(itemKey, items, complete(JsonObject(fourth - "secureNote")))

        // A purge: the item has no field any more, and its body nothing. The view stays.
        val held = StatementsHeld.of(device.holdings)
        val purge = writer.purge(held, collection, listOf(item), signer, made.genesis.bytes)
        device.take(assertIs<Signed.Done<FinishedStatement>>(purge).value)
        assertEquals(emptyMap(), device.answer(itemKey).fields)
        assertBody(itemKey, items, complete(JsonObject(emptyMap())))
        assertBody(viewKey, views, marked)
    }

    /** The account's objects as the format has them, each checked from its bytes. */
    private fun checkAccount() {
        assertEquals(PublicBytes(crypto.ed25519PublicKey(personSeed)), genesisFields.signKey)
        assertEquals(SealingKeys.of(primitives, sealingSecret).publicKey, genesisFields.sealKey)
        assertEquals(AccountType.Private, genesisFields.type)
        val kit = RecoveryKit(primitives)
        assertEquals(kit.commitment(code), genesisFields.kit)
        assertEquals(genesisFields.name, NameRecords(primitives).read(made.nameRecord).ok().id)
        val signatures = Signatures(primitives)
        assertTrue(signatures.hasUsableKeys(genesis))
        assertTrue(signatures.hasUsableKeys(Statements(primitives).read(made.deviceAdd.bytes).ok()))
        val box = kit.readBox(made.recoveryBox).ok()
        assertTrue(signatures.checkRecoveryBox(box, genesisFields.publicKey))
        val recovered = assertIs<Recovery.Recovered>(kit.recover(code, box, genesis))
        assertContentEquals(personSeed, recovered.secrets.signingSeed)
        assertContentEquals(sealingSecret, recovered.secrets.sealingSecret)
    }

    /** A `create`, whose keybox opens to the secret the writer handed back. */
    private fun makeCollection(): Id {
        val create = writer.create(StatementsHeld.of(device.holdings), signer, made.genesis.bytes)
        val created = assertIs<Signed.Done<CreatedCollection>>(create).value
        val read = Statements(primitives).read(created.statement.bytes).ok()
        val box = (read.fields.kind as CreateFields).keys.boxes.single()
        val sealing = SealingKeys.of(primitives, sealingSecret)
        val opened = CollectionKeys(primitives).openKeybox(made.account, box, sealing) { id ->
            read.declaredKeys.single { it.id == id }.commit
        }
        sealing.wipe()
        assertEquals(created.key.id, opened.single().id)
        assertContentEquals(created.key.secret, opened.single().secret)
        device.take(created.statement)
        device.keep(read.id, opened.single().secret)
        return read.id
    }

    private fun assertBody(
        item: ItemKey,
        bodies: Bodies,
        expected: JsonObject,
    ) {
        val shown = device.body(item, bodies)
        assertTrue(sameJson(expected, shown), "The body shows ${shown.keys}, not ${expected.keys}.")
    }

    private fun emptyHoldings() = Holdings(
        account = Account(made.account, AccountType.Private),
        person = made.account,
        device = made.device,
        statements = emptyMap(),
        keptBeside = emptyMap(),
        headers = emptyMap(),
        payloads = emptySet(),
        erased = emptySet(),
        foundVoid = emptySet(),
    )
}

/** A new item's body, whose elements hold ids of their own: the writer draws others. */
private val NEW_ITEM = """{"type":"Login","name":"Bank","notes":"Branch 12","login":{"username":"me","password":"pw",
    |"uris":[{"uri":"https://b.example","elementId":"u2"},{"uri":"https://a.example","elementId":"u1"}]},
    |"tags":[{"name":"work"}],"fields":[{"name":"PIN","value":"1234","type":"Hidden","elementId":"f1"}]}
""".trimMargin()

/**
 * This body with the ids of the elements of [shown], a body of the same elements in the same
 * order: the ids a new item's elements were drawn.
 */
private fun JsonObject.withIds(shown: JsonObject): JsonObject {
    val login = getValue("login").jsonObject
    val ids = { list: JsonObject, name: String ->
        list.getValue(name).jsonArray.map { it.jsonObject.getValue("elementId") }
    }
    val uris = login.getValue("uris").jsonArray.zip(ids(shown.getValue("login").jsonObject, "uris")) { uri, id ->
        JsonObject(uri.jsonObject + ("elementId" to id))
    }
    val fields = getValue("fields").jsonArray.zip(ids(shown, "fields")) { field, id ->
        JsonObject(field.jsonObject + ("elementId" to id))
    }
    val withUris = JsonObject(login + ("uris" to JsonArray(uris)))
    return JsonObject(this + ("login" to withUris) + ("fields" to JsonArray(fields)))
}

/** The id of the address [uri] in [body]. */
private fun uriId(
    body: JsonObject,
    uri: String,
): String = body.getValue("login").jsonObject.getValue("uris").jsonArray
    .map { it.jsonObject }
    .single { it.getValue("uri").jsonPrimitive.content == uri }
    .getValue("elementId").jsonPrimitive.content

private fun complete(body: JsonObject): JsonObject {
    val empty = JsonArray(emptyList())
    val lists = listOf("fields", "tags", "links", "attachments", "passwordHistory", "copies")
    val withLists = JsonObject(lists.associateWith { empty } + body)
    val login = withLists["login"]?.jsonObject ?: return withLists
    val loginLists = JsonObject(listOf("uris", "fido2Credentials").associateWith { empty } + login)
    return JsonObject(withLists + ("login" to loginLists))
}

private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject
