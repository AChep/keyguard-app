package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.ElementId
import com.artemchep.keyguard.feature.nativeaccount.body.BodyLayout
import com.artemchep.keyguard.feature.nativeaccount.body.FormatNames
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeStrictJson
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeWireElements
import com.artemchep.keyguard.provider.nativeaccount.save.NativeValueModel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * An attachment and a passkey are signed in the format's form, not the model's, and
 * mapped back to the model's where they are read.
 */
@Suppress("TooManyFunctions") // One test for each way an element maps, and the elements they share.
class NativeWireElementsTest {
    private val blob = "0b".repeat(32)

    @Test
    fun `an attachment is signed as name, size, key and blob, and read back as the row's`() {
        val model = attachment(url = "kgblob:$blob")
        val wire = NativeWireElements.toWire(ATTACHMENTS, model)
        assertEquals(
            """{"name":"a.txt","size":3,"key":"$TEST_FILE_KEY_HEX","blob":"$blob","id":"x"}""",
            wire.toString(),
        )
        assertEquals(model, NativeWireElements.toModel(ATTACHMENTS, wire))
        assertEquals(
            BitwardenCipher.Attachment.Remote(
                id = "x",
                url = "kgblob:$blob",
                fileName = "a.txt",
                keyBase64 = TEST_FILE_KEY_BASE64,
                size = 3,
            ),
            NativeStrictJson.decodeFromJsonElement(
                BitwardenCipher.Attachment.serializer(),
                NativeWireElements.toModel(ATTACHMENTS, wire)!!,
            ),
        )
        // A value has no id: none is made up.
        val value = parse(attachmentJson(blob = blob, size = 3, name = "a.txt"))
        assertFalse("id" in NativeWireElements.toModel(ATTACHMENTS, value)!!)
    }

    @Test
    fun `an attachment with no such form comes back as it is`() {
        listOf(
            attachment(url = "https://example.com/a"),
            attachment(url = null),
            attachment(url = "kgblob:" + blob.uppercase()),
            attachment(url = "kgblob:" + "0b".repeat(16)),
            attachment(url = "kgblob:$blob", keyBase64 = null),
            attachment(url = "kgblob:$blob", keyBase64 = "a2V5"),
            attachment(url = "kgblob:$blob", keyBase64 = "not base64!"),
            attachment(url = "kgblob:$blob", size = 104_857_601),
            parse(
                json(
                    BitwardenCipher.Attachment.serializer(),
                    BitwardenCipher.Attachment.Local(id = "x", url = "kgblob:$blob", fileName = "a"),
                ),
            ),
        ).forEach { model ->
            assertEquals(model, NativeWireElements.toWire(ATTACHMENTS, model), model.toString())
        }
    }

    @Test
    fun `an attachment in any other form does not read`() {
        listOf(
            // The model's form, as format 1 wrote it before.
            json(
                BitwardenCipher.Attachment.serializer(),
                BitwardenCipher.Attachment.Remote(
                    id = "x",
                    url = "kgblob:$blob",
                    fileName = "a",
                    keyBase64 = TEST_FILE_KEY_BASE64,
                    size = 2,
                ),
            ),
            attachmentJson(blob = blob.uppercase()),
            attachmentJson(blob = blob, key = null),
            """{"name":"a","size":"2","key":"$TEST_FILE_KEY_HEX","blob":"$blob"}""",
            """{"name":"a","size":2.0,"key":"$TEST_FILE_KEY_HEX","blob":"$blob"}""",
            "\"a\"",
        ).forEach { value ->
            assertNull(NativeWireElements.toModel(ATTACHMENTS, parse(value)), value)
        }
    }

    @Test
    fun `a passkey's counter is a number where its text is one in range, else absent`() {
        mapOf(
            "" to null,
            "0" to "0",
            "00" to "0",
            "7" to "7",
            "4294967295" to "4294967295",
            "abc" to null,
            "-1" to null,
            "4294967296" to null,
        ).forEach { (text, number) ->
            val wire = NativeWireElements.toWire(PASSKEYS, passkey(counter = text)).jsonObject
            val counter = wire["counter"] as JsonPrimitive?
            assertEquals(number, counter?.content, text)
            assertTrue(counter == null || !counter.isString, text)
            // Absent reads as empty text; a number as its text.
            assertEquals(number ?: "", modelCounter(NativeWireElements.toModel(PASSKEYS, wire)!!), text)
        }
    }

    @Test
    fun `a passkey's discoverable is true where its text is true in any case`() {
        mapOf("true" to true, "TRUE" to true, "false" to false, "x" to false, "" to false).forEach { (text, flag) ->
            val wire = NativeWireElements.toWire(PASSKEYS, passkey(discoverable = text)).jsonObject
            assertEquals(JsonPrimitive(flag), wire["discoverable"], text)
            assertEquals(JsonPrimitive(flag.toString()), NativeWireElements.toModel(PASSKEYS, wire)!!["discoverable"])
        }
    }

    @Test
    fun `a passkey is signed with every other member as the model writes it`() {
        val wire = NativeWireElements.toWire(PASSKEYS, passkey(counter = "5", discoverable = "true"))
        assertEquals(
            """{"credentialId":"cred","keyType":"public-key","keyAlgorithm":"ECDSA","keyCurve":"P-256",""" +
                """"keyValue":"value","rpId":"example.com","rpName":"Example","counter":5,"discoverable":true,""" +
                """"creationDate":"2026-11-18T00:00:00Z","elementId":"e1"}""",
            wire.toString(),
        )
        assertEquals(passkey(counter = "5", discoverable = "true"), NativeWireElements.toModel(PASSKEYS, wire))
    }

    @Test
    fun `a passkey in any other form does not read`() {
        listOf(
            // The model's form, as format 1 wrote it before.
            passkey(counter = "0", discoverable = "true"),
            parse("""{"rpId":"a","counter":1.0,"discoverable":true}"""),
            parse("""{"rpId":"a","counter":-1,"discoverable":true}"""),
            parse("""{"rpId":"a","counter":1}"""),
            parse("""{"rpId":"a","discoverable":"true"}"""),
            JsonPrimitive("a"),
        ).forEach { value ->
            assertNull(NativeWireElements.toModel(PASSKEYS, value), value.toString())
        }
    }

    @Test
    fun `a body is signed with its attachments and passkeys in the format's form`() {
        val row = noteRow("Files").copy(
            type = BitwardenCipher.Type.Login,
            secureNote = null,
            attachments = listOf(
                BitwardenCipher.Attachment.Remote(
                    id = "a1",
                    url = "kgblob:$blob",
                    fileName = "a.txt",
                    keyBase64 = TEST_FILE_KEY_BASE64,
                    size = 3,
                ),
            ),
            login = BitwardenCipher.Login(
                uris = emptyList(),
                fido2Credentials = listOf(
                    NativeStrictJson.decodeFromJsonElement(
                        BitwardenCipher.Login.Fido2Credentials.serializer(),
                        passkey(counter = "5", discoverable = "true"),
                    ),
                ),
            ),
        )
        val body = NativeStrictJson.encodeToJsonElement(BitwardenCipher.serializer(), row).jsonObject
        val wire = NativeWireElements.bodyToWire(body)
        assertEquals(
            parse("""{"name":"a.txt","size":3,"key":"$TEST_FILE_KEY_HEX","blob":"$blob","id":"a1"}"""),
            wire.getValue("attachments").jsonArray.single(),
        )
        val passkey = wire.getValue("login").jsonObject.getValue("fido2Credentials").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive(5), passkey["counter"])
        assertEquals("e1", (passkey["elementId"] as JsonPrimitive).content)
        assertEquals(body - "attachments" - "login", wire - "attachments" - "login")
        // Another list's elements are as they stand.
        val field = parse("""{"type":"Text","counter":"1"}""")
        assertEquals(field, NativeWireElements.toWire("/fields", field))
        assertEquals<JsonElement?>(field, NativeWireElements.toModel("/fields", field))
    }

    @Test
    fun `the save reads a held value in the format's form, and not one in the model's`() {
        val layout = BodyLayout.collectionItem(FormatNames.V1)
        val item = FormatNames.V1.item
        val attachments = layout.classify("/attachments/x")
        val passkeys = layout.classify("/login/fido2Credentials/x")
        val attachment = attachmentJson(blob = blob, size = 3, name = "a.txt")
        assertTrue(NativeValueModel.readable(attachments, ATTACHMENTS, attachment))
        assertEquals(
            parse(attachment),
            NativeValueModel.reading(item, attachments, ATTACHMENTS, attachment)?.let(::parse),
        )
        val oldAttachment = NativeValueModel.text(JsonObject(attachment(url = "kgblob:$blob") - "id"))
        assertFalse(NativeValueModel.readable(attachments, ATTACHMENTS, oldAttachment))
        assertNull(NativeValueModel.reading(item, attachments, ATTACHMENTS, oldAttachment))

        val wirePasskey = NativeWireElements.toWire(PASSKEYS, passkey(counter = "", discoverable = "true"))
        val held = NativeValueModel.text(JsonObject(wirePasskey.jsonObject - "elementId"))
        assertEquals(parse(held), NativeValueModel.reading(item, passkeys, PASSKEYS, held)?.let(::parse))
        val oldPasskey = NativeValueModel.text(JsonObject(passkey(counter = "0", discoverable = "true") - "elementId"))
        assertFalse(NativeValueModel.readable(passkeys, PASSKEYS, oldPasskey))
    }

    private fun attachment(
        url: String?,
        keyBase64: String? = TEST_FILE_KEY_BASE64,
        size: Long = 3,
    ): JsonObject = Json.parseToJsonElement(
        json(
            BitwardenCipher.Attachment.serializer(),
            BitwardenCipher.Attachment.Remote(
                id = "x",
                url = url,
                fileName = "a.txt",
                keyBase64 = keyBase64,
                size = size,
            ),
        ),
    ).jsonObject

    private fun passkey(
        counter: String = "0",
        discoverable: String = "true",
    ): JsonObject = NativeStrictJson.encodeToJsonElement(
        BitwardenCipher.Login.Fido2Credentials.serializer(),
        BitwardenCipher.Login.Fido2Credentials(
            credentialId = "cred",
            keyType = "public-key",
            keyAlgorithm = "ECDSA",
            keyCurve = "P-256",
            keyValue = "value",
            rpId = "example.com",
            rpName = "Example",
            counter = counter,
            discoverable = discoverable,
            creationDate = Instant.parse("2026-11-18T00:00:00Z"),
            elementId = ElementId("e1"),
        ),
    ).jsonObject

    private fun modelCounter(model: JsonObject): String = (model.getValue("counter") as JsonPrimitive).content

    private fun parse(text: String): JsonElement = Json.parseToJsonElement(text)

    private companion object {
        const val ATTACHMENTS = "/attachments"
        const val PASSKEYS = "/login/fido2Credentials"
    }
}
