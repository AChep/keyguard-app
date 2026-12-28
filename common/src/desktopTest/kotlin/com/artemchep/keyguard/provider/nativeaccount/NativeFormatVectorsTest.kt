package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.common.model.FolderHierarchyMode
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.core.store.bitwarden.ElementId
import com.artemchep.keyguard.core.store.bitwarden.KeePassIcon
import com.artemchep.keyguard.feature.nativeaccount.body.BodyLayout
import com.artemchep.keyguard.feature.nativeaccount.body.FormatNames
import com.artemchep.keyguard.feature.nativeaccount.body.PathKind
import com.artemchep.keyguard.feature.nativeaccount.body.sameJson
import com.artemchep.keyguard.provider.nativeaccount.blob.NATIVE_BLOB_SCHEME
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeModelNames
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeStrictJson
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeWireElements
import com.artemchep.keyguard.provider.nativeaccount.rows.decodeOrNull
import com.artemchep.keyguard.provider.nativeaccount.save.NativeValueModel
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * Golden vectors of format 1 for what the model's descriptors cannot
 * show ([NativeModelNamesTest] checks the names): how a time is written and read, that defaults
 * and nulls are left out, an attachment's and a passkey's own form, how numbers compare and
 * read, and what must not read. Each body is compared as JSON and as the decoded object.
 */
class NativeFormatVectorsTest {
    private val bodies = vectors("bodies.json")
    private val layout = BodyLayout.collectionItem(FormatNames.V1)

    @Test
    fun `an item reads as its object, which is written as the vector`() {
        val items = bodies.getValue("items").jsonArray.map { it.jsonObject }
        assertEquals(ITEMS.keys, items.map { it.text("name") }.toSet())
        items.forEach { vector ->
            val name = vector.text("name")
            val expected = ITEMS.getValue(name)
            assertEquals(expected, readItem(vector.getValue("body").jsonObject), name)
            val written = vector["written"] ?: vector.getValue("body")
            assertEquals(written, writeItem(expected), name)
        }
    }

    @Test
    fun `a folder reads as its object, which is written as the vector`() {
        val folders = bodies.getValue("folders").jsonArray.map { it.jsonObject }
        assertEquals(FOLDERS.keys, folders.map { it.text("name") }.toSet())
        folders.forEach { vector ->
            val name = vector.text("name")
            val expected = FOLDERS.getValue(name)
            val (base, written) = write(BitwardenFolder.serializer(), expected).entries
                .partition { "/${it.key}" in NativeModelNames.folderLocal }
                .toList()
                .map { members -> JsonObject(members.associate { it.toPair() }) }
            val read = decodeOrNull(BitwardenFolder.serializer(), JsonObject(base + vector.getValue("body").jsonObject))
            assertEquals(expected, read, name)
            assertEquals(vector["written"] ?: vector.getValue("body"), written, name)
        }
    }

    @Test
    fun `a body with an unknown name, a null where none may be, or a wrong type does not read`() {
        bodies.getValue("unreadable").jsonArray.map { it.jsonObject }.forEach { vector ->
            assertNull(readItem(vector.getValue("body").jsonObject), vector.text("why"))
        }
    }

    @Test
    fun `a time is written in one form, and read in the forms the vectors list`() {
        val instants = vectors("instants.json")
        instants.getValue("written").jsonArray.map { it.jsonObject }.forEach { vector ->
            val instant = Instant.fromEpochSeconds(
                vector.getValue("epochSeconds").jsonPrimitive.long,
                vector.getValue("nanos").jsonPrimitive.int,
            )
            val text = vector.text("text")
            val written = write(BitwardenCipher.IgnoreAlertData.serializer(), alert(instant))
            assertEquals(JsonPrimitive(text), written[CREATED_AT])
            assertEquals(alert(instant), readAlert(text), text)
        }
        instants.getValue("read").jsonObject.forEach { (text, canonical) ->
            assertEquals(alert(Instant.parse(canonical.jsonPrimitive.content)), readAlert(text), text)
        }
        instants.getValue("unreadable").jsonArray.forEach { text ->
            assertNull(readAlert(text.jsonPrimitive.content), text.jsonPrimitive.content)
        }
    }

    @Test
    fun `sameJson and reading agree on numbers and booleans as the vectors say`() {
        val numbers = vectors("numbers.json")
        numbers.getValue("pairs").jsonArray.map { it.jsonObject }.forEach { vector ->
            val at = vector.text("at")
            val kind = layout.classify(at)
            val pointer = (kind as? PathKind.Element)?.list?.pointer ?: at
            // The value's text as it is signed, with the member's literal exactly as the vector spells it.
            val template = numbers.getValue("templates").jsonObject.getValue(pointer).jsonObject
            val member = vector.text("member")
            val rest = NativeValueModel.text(JsonObject(template - member)).removeSuffix("}")
            val (a, b) = listOf("a", "b").map { """$rest,"$member":${vector.text(it)}}""" }
            val expected = vector.getValue("readable").jsonArray.map { it.jsonPrimitive.boolean }
            assertEquals(vector.getValue("sameJson").jsonPrimitive.boolean, sameJson(a, b), "$a, $b")
            assertEquals(expected, listOf(a, b).map { NativeValueModel.readable(kind, pointer, it) }, "$a, $b")
        }
    }

    @Test
    fun `an attachment and a passkey are written in the format's own form, exactly`() {
        val login = bodies.getValue("items").jsonArray
            .map { it.jsonObject }
            .single { it.text("name") == "login" }
            .getValue("body").jsonObject
        val written = writeItem(ITEMS.getValue("login"))
        assertEquals(login.getValue("attachments"), written.getValue("attachments"))
        val passkeys = written.getValue("login").jsonObject.getValue("fido2Credentials")
        assertEquals(login.getValue("login").jsonObject.getValue("fido2Credentials"), passkeys)
        // A counter is a number, and none is absent, never empty text; `discoverable` is a boolean.
        assertEquals(JsonPrimitive(5), passkeys.jsonArray[0].jsonObject["counter"])
        assertTrue("counter" !in passkeys.jsonArray[1].jsonObject)
        assertEquals(JsonPrimitive(false), passkeys.jsonArray[1].jsonObject["discoverable"])
    }

    /**
     * The item [body] reads as, as a row reads it: an attachment and a passkey mapped to the
     * model's form, then the whole body decoded strictly over what is local; null where it
     * does not read.
     */
    private fun readItem(body: JsonObject): BitwardenCipher? {
        val model = NativeWireElements.lists.fold(body) { acc, list ->
            acc.mapList(list.removePrefix("/").split('/')) { NativeWireElements.toModel(list, it) } ?: return null
        }
        return decodeOrNull(BitwardenCipher.serializer(), JsonObject(ITEM_BASE + model))
    }

    /**
     * The body [cipher] is written as: its members that are neither local nor the person's,
     * in the form they are signed in.
     */
    private fun writeItem(cipher: BitwardenCipher): JsonObject {
        val model = write(BitwardenCipher.serializer(), cipher)
            .filterKeys { "/$it" !in NativeModelNames.cipherLocal && "/$it" !in NativeModelNames.cipherView }
        return NativeWireElements.bodyToWire(JsonObject(model))
    }
}

/** This body with each element of the list at [segments] mapped by [transform]; null where one maps to null. */
private fun JsonObject.mapList(
    segments: List<String>,
    transform: (JsonElement) -> JsonElement?,
): JsonObject? {
    val inside = get(segments.first())
    val mapped = when {
        segments.size > 1 && inside is JsonObject -> inside.mapList(segments.drop(1), transform)

        segments.size == 1 && inside is JsonArray ->
            inside.map(transform).takeIf { null !in it }?.let { JsonArray(it.filterNotNull()) }

        // Absent, null, or not of its kind: the strict decoding says whether it reads.
        else -> inside
    }
    return when {
        inside == null -> this
        mapped == null -> null
        else -> JsonObject(this + (segments.first() to mapped))
    }
}

private fun readAlert(text: String) = decodeOrNull(
    BitwardenCipher.IgnoreAlertData.serializer(),
    JsonObject(mapOf(CREATED_AT to JsonPrimitive(text))),
)

private fun <T> write(
    serializer: KSerializer<T>,
    value: T,
): JsonObject = NativeStrictJson.encodeToJsonElement(serializer, value).jsonObject

private fun vectors(name: String): JsonObject {
    val resource = NativeFormatVectorsTest::class.java.getResource("$VECTORS/$name")
    return Json.parseToJsonElement(checkNotNull(resource) { "The vectors $name are missing." }.readText()).jsonObject
}

private fun JsonObject.text(name: String): String = getValue(name).jsonPrimitive.content

private const val VECTORS = "/native-account/format-vectors"
private const val CREATED_AT = "createdAt"

private val REVISION = Instant.parse("2026-11-18T00:00:00Z")
private val CREATED = Instant.parse("2026-11-18T00:00:00Z")

private fun alert(instant: Instant) = BitwardenCipher.IgnoreAlertData(createdAt = instant)

/** What a row has that is local, or the person's, which a body never holds. */
private val ITEM_BASE: Map<String, JsonElement> = mapOf(
    "accountId" to JsonPrimitive("account"),
    "cipherId" to JsonPrimitive("cipher"),
    "revisionDate" to JsonPrimitive(REVISION.toString()),
    "service" to JsonObject(emptyMap()),
    "favorite" to JsonPrimitive(false),
)

private fun cipher(
    type: BitwardenCipher.Type,
    reprompt: BitwardenCipher.RepromptType = BitwardenCipher.RepromptType.None,
) = BitwardenCipher(
    accountId = "account",
    cipherId = "cipher",
    revisionDate = REVISION,
    service = BitwardenService(),
    name = null,
    notes = null,
    favorite = false,
    reprompt = reprompt,
    type = type,
)

/** The file key 00 01 … 1f, and a blob's id. */
private val FILE_KEY_BASE64 = Base64.encode(ByteArray(32) { it.toByte() })
private val BLOB = "0b".repeat(32)

private fun passkey(
    keyValue: String,
    credentialId: String?,
    rpName: String?,
    counter: String,
    discoverable: String,
    id: String,
) = BitwardenCipher.Login.Fido2Credentials(
    credentialId = credentialId,
    keyType = "public-key",
    keyAlgorithm = "ECDSA",
    keyCurve = "P-256",
    keyValue = keyValue,
    rpId = "bank.example",
    rpName = rpName,
    counter = counter,
    discoverable = discoverable,
    creationDate = CREATED,
    elementId = ElementId(id),
)

private val LOGIN = cipher(BitwardenCipher.Type.Login, BitwardenCipher.RepromptType.Password).copy(
    name = "Bank",
    notes = "Branch 12",
    createdDate = CREATED,
    customIcon = KeePassIcon.HomeBanking,
    login = BitwardenCipher.Login(
        username = "me",
        password = "pw",
        passwordRevisionDate = Instant.parse("2026-11-18T00:00:00.123Z"),
        totp = "otpauth://totp/a?secret=JBSWY3DP",
        uris = listOf(
            BitwardenCipher.Login.Uri(
                uri = "https://bank.example",
                match = BitwardenCipher.Login.Uri.MatchType.Host,
                signatures = listOf(BitwardenCipher.Login.Uri.Signature("ab12")),
                elementId = ElementId("u1"),
            ),
        ),
        fido2Credentials = listOf(
            passkey("value", credentialId = "cred", rpName = "Bank", counter = "5", discoverable = "true", id = "p1"),
            passkey("value2", credentialId = null, rpName = null, counter = "", discoverable = "false", id = "p2"),
        ),
    ),
    fields = listOf(
        BitwardenCipher.Field(
            name = "PIN",
            value = "1234",
            type = BitwardenCipher.Field.Type.Hidden,
            elementId = ElementId("f1"),
        ),
        BitwardenCipher.Field(
            type = BitwardenCipher.Field.Type.Linked,
            linkedId = BitwardenCipher.Field.LinkedId.Login_Username,
            elementId = ElementId("f2"),
        ),
    ),
    tags = listOf(BitwardenCipher.Tag("work")),
    links = listOf(BitwardenCipher.Link("00112233-4455-6677-8899-aabbccddeeff")),
    passwordHistory = listOf(
        BitwardenCipher.Login.PasswordHistory(
            password = "old",
            lastUsedDate = Instant.parse("2026-11-17T00:00:00Z"),
            elementId = ElementId("h1"),
        ),
    ),
    attachments = listOf(
        BitwardenCipher.Attachment.Remote(
            id = "a1",
            url = NATIVE_BLOB_SCHEME + BLOB,
            fileName = "a.txt",
            keyBase64 = FILE_KEY_BASE64,
            size = 3,
        ),
    ),
)

/** Each item vector's object, by the vector's name. */
private val ITEMS: Map<String, BitwardenCipher> = mapOf(
    "defaults-absent" to cipher(BitwardenCipher.Type.SecureNote).copy(secureNote = BitwardenCipher.SecureNote()),
    "explicit-nulls" to cipher(BitwardenCipher.Type.SecureNote).copy(secureNote = BitwardenCipher.SecureNote()),
    "login" to LOGIN,
    "environment" to cipher(BitwardenCipher.Type.Environment).copy(
        name = "Env",
        environment = BitwardenCipher.Environment(
            document = listOf(
                "# Keyguard environment",
                """API_URL="https://api.example"""",
                "PATH=C:\\bin\tTAB \u00e9 \uD83D\uDD11 \u0001",
            ).joinToString("\n"),
        ),
    ),
    "bank-account" to cipher(BitwardenCipher.Type.BankAccount).copy(
        name = "Savings",
        bankAccount = BitwardenCipher.BankAccount(
            bankName = "Example Bank",
            nameOnAccount = "A. Person",
            accountType = "Savings",
            accountNumber = "000123",
            routingNumber = "011000015",
            branchNumber = "042",
            pin = "0000",
            swiftCode = "EXAMPLE1XXX",
            iban = "XX00 0000 0000 0000",
            bankContactPhone = "+1 555 0100",
        ),
    ),
    "drivers-license" to cipher(BitwardenCipher.Type.DriversLicense).copy(
        name = "License",
        driversLicense = BitwardenCipher.DriversLicense(
            firstName = "A",
            middleName = "B",
            lastName = "Person",
            dateOfBirth = "1990-01-02",
            licenseNumber = "D-0001",
            issuingCountry = "XX",
            issuingState = "Somewhere",
            issueDate = "2020-03-04",
            expirationDate = "2030-03-04",
            issuingAuthority = "Office",
            licenseClass = "B",
        ),
    ),
    // A date is text, kept as it is written.
    "passport" to cipher(BitwardenCipher.Type.Passport).copy(
        name = "Passport",
        passport = BitwardenCipher.Passport(
            surname = "Person",
            givenName = "A",
            dateOfBirth = "1990-01-02",
            sex = "X",
            birthPlace = "Somewhere",
            nationality = "XX",
            issuingCountry = "XX",
            passportNumber = "P0001",
            passportType = "P",
            nationalIdentificationNumber = "N-1",
            issuingAuthority = "Office",
            issueDate = "not a date",
            expirationDate = "2030-03-04",
        ),
    ),
)

private fun folder(
    parentId: String? = null,
    hierarchyMode: FolderHierarchyMode = FolderHierarchyMode.Path,
) = BitwardenFolder(
    accountId = "account",
    folderId = "folder",
    revisionDate = REVISION,
    service = BitwardenService(),
    name = "Work",
    parentId = parentId,
    hierarchyMode = hierarchyMode,
)

/** Each folder vector's object, by the vector's name. */
private val FOLDERS: Map<String, BitwardenFolder> = mapOf(
    "defaults-absent" to folder(),
    "defaults-written" to folder(),
    "parent-id" to folder(parentId = "p", hierarchyMode = FolderHierarchyMode.ParentId),
)
