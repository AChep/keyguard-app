package com.artemchep.keyguard.feature.nativeaccount.body

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The elements whose form the format owns, read strictly. */
class ElementValuesTest {
    private val key = "0a".repeat(32)
    private val blob = "b1".repeat(32)

    @Test
    fun `an attachment is written as the format's four members and read back`() {
        val value = AttachmentValue(name = "a.txt", size = 2, key = key, blob = blob)
        assertEquals(
            """{"name":"a.txt","size":2,"key":"$key","blob":"$blob"}""",
            value.toJson().toString(),
        )
        assertEquals(value, AttachmentValue.read(value.toJson()))
        // A member it does not name, such as the id a body holds, is not read.
        assertEquals(value, AttachmentValue.read(json("""{"id":"x","later":1,${members(size = "2")}}""")))
        assertEquals(
            AttachmentValue("", 104_857_600, key, blob),
            AttachmentValue.read(json("""{"name":"","size":104857600,"key":"$key","blob":"$blob"}""")),
        )
    }

    @Test
    fun `an attachment that is not of the format's form does not read`() {
        listOf("\"2\"", "2.0", "2e0", "-1", "104857601", "null", "true").forEach { size ->
            assertNull(AttachmentValue.read(json("{${members(size = size)}}")), size)
        }
        listOf("0A".repeat(32), "0a".repeat(31), "0a".repeat(33), "zz".repeat(32)).forEach { hex ->
            assertNull(AttachmentValue.read(json("{${members(key = hex)}}")), hex)
            assertNull(AttachmentValue.read(json("{${members(blob = hex)}}")), hex)
        }
        AttachmentValue.MEMBERS.forEach { member ->
            val without = json("{${members()}}") - member
            assertNull(AttachmentValue.read(JsonObject(without)), member)
        }
        assertNull(AttachmentValue.read(json("""{"name":1,"size":2,"key":"$key","blob":"$blob"}""")))
        assertNull(AttachmentValue.read(JsonPrimitive("a.txt")))
    }

    @Test
    fun `an attachment is never made of what does not read nor prints its members`() {
        assertFailsWith<IllegalArgumentException> { AttachmentValue("a", -1, key, blob) }
        assertFailsWith<IllegalArgumentException> { AttachmentValue("a", 1, key.uppercase(), blob) }
        assertFailsWith<IllegalArgumentException> { AttachmentValue("a", 1, key, "ab") }
        val printed = AttachmentValue("secret.txt", 1, key, blob).toString()
        assertFalse("secret" in printed || key in printed)
    }

    @Test
    fun `a passkey's counter is a number absent where there is none`() {
        assertEquals(PasskeyValue(null, true), PasskeyValue.read(json("""{"discoverable":true}""")))
        assertEquals(PasskeyValue(0, false), PasskeyValue.read(json("""{"counter":0,"discoverable":false}""")))
        assertEquals(
            PasskeyValue(4_294_967_295, true),
            PasskeyValue.read(json("""{"counter":4294967295,"discoverable":true}""")),
        )
        listOf("4294967296", "-1", "\"5\"", "1.0", "1e0", "null", "true").forEach { counter ->
            assertNull(PasskeyValue.read(json("""{"counter":$counter,"discoverable":true}""")), counter)
        }
    }

    @Test
    fun `a passkey's discoverable is true or false and required`() {
        listOf("\"true\"", "1", "null", "\"\"").forEach { discoverable ->
            assertNull(PasskeyValue.read(json("""{"discoverable":$discoverable}""")), discoverable)
        }
        assertNull(PasskeyValue.read(json("""{"counter":1}""")))
        assertNull(PasskeyValue.read(JsonPrimitive(true)))
    }

    @Test
    fun `a passkey's members are written into its element and the rest stays`() {
        val element = json("""{"rpId":"a.com","counter":"7","discoverable":"true"}""")
        assertEquals(
            json("""{"rpId":"a.com","counter":7,"discoverable":true}"""),
            PasskeyValue(7, true).writeInto(element),
        )
        assertEquals(json("""{"rpId":"a.com","discoverable":false}"""), PasskeyValue(null, false).writeInto(element))
        assertFailsWith<IllegalArgumentException> { PasskeyValue(4_294_967_296, true) }
        assertFailsWith<IllegalArgumentException> { PasskeyValue(-1, true) }
    }

    @Test
    fun `format 1 names the members these elements are written with`() {
        val attachment = assertNotNull(FormatNames.V1.item.element("/attachments")) as Shape.Object
        assertEquals(AttachmentValue.MEMBERS, attachment.members.keys)
        assertEquals(Shape.Number, attachment.members.getValue(AttachmentValue.SIZE).shape)
        val passkey = assertNotNull(FormatNames.V1.item.element("/login/fido2Credentials")) as Shape.Object
        val counter = passkey.members.getValue(PasskeyValue.COUNTER)
        assertEquals(Member(Shape.Number, required = false, nullable = false, default = null), counter)
        assertEquals(Shape.Bool, passkey.members.getValue(PasskeyValue.DISCOVERABLE).shape)
    }

    private fun members(
        size: String = "2",
        key: String = this.key,
        blob: String = this.blob,
    ) = """"name":"a.txt","size":$size,"key":"$key","blob":"$blob""""
}
