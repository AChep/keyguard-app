package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.Id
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
import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.fail

/**
 * The format's vectors (`reference/format/vectors.json`), made by a reference
 * encoder by another hand: every encoding, every object and every derived value must agree
 * byte for byte. The hash and the key derivation are the native library's.
 */
class FormatVectorsTest {
    private val vectors: JsonObject = run {
        val directory = System.getProperty("keyguard.nativeAccount.vectors")
            ?: fail("The system property keyguard.nativeAccount.vectors, the vectors' directory, is not set.")
        val file = File(directory, "vectors.json")
        if (!file.isFile) fail("The format's vectors are missing: ${file.absolutePath}")
        Json.parseToJsonElement(file.readText()).jsonObject
    }

    private val primitives = Primitives(NativeCryptoAdapter)
    private val statements = Statements(primitives)
    private val entries = Entries(primitives)
    private val keys = CollectionKeys(primitives)

    @Test
    fun `the vectors are of format 1 under the released prefix`() {
        assertEquals(1, vectors.getValue("format").jsonPrimitive.int)
        assertEquals("kg-native/v1/", vectors.getValue("prefix").jsonPrimitive.content)
        assertEquals(vectors.getValue("prefix").jsonPrimitive.content, primitives.labelPrefix)
    }

    @Test
    fun `every encoding is accepted or refused as the vectors say`() {
        val encoding = vectors.getValue("encoding").jsonObject
        val accepted = encoding.getValue("accepted").jsonArray
        accepted.forEach { case ->
            val hex = case.jsonObject.string("hex")
            val tree = tree(case.jsonObject.getValue("value"))
            assertEquals(Decoded.Item(tree), decodeCbor(hex.hexToByteArray()), "decoding $hex")
            assertEquals(hex, encodeCbor(tree).toHexString(), "encoding $hex")
        }
        val refused = encoding.getValue("refused").jsonArray
        refused.forEach { case ->
            val why = case.jsonObject.string("why")
            assertIs<Decoded.Refused>(decodeCbor(case.jsonObject.string("hex").hexToByteArray()), why)
        }
        println("vectors: ${accepted.size} encodings accepted, ${refused.size} refused")
    }

    @Test
    fun `every signed object reads, has its id, and is written back to the same bytes`() {
        val signed = vectors.getValue("signed").jsonArray
        signed.forEach { case ->
            val o = case.jsonObject
            val name = o.string("name")
            val bytes = o.string("hex").hexToByteArray()
            val outer = (decodeCbor(bytes) as Decoded.Item).item as CborList
            val body = (outer.items.first() as CborBytes).value
            assertEquals(tree(o.getValue("body")), (decodeCbor(body) as Decoded.Item).item, name)
            val signatures = o.getValue("signatures").jsonArray.map { it.jsonPrimitive.content.hexToByteArray() }
            assertEquals(signatures.map(::CborBytes), outer.items.drop(1), name)
            assertContentEquals(bytes, encodeCbor(outer), name)

            when (o["idLabel"]?.jsonPrimitive?.content) {
                "id/statement" -> checkStatement(name, bytes, signatures, o.string("id"))
                "id/entry" -> checkHeader(name, bytes, signatures, o.string("id"))
                null -> checkRecoveryBox(name, bytes)
                else -> fail("$name: an id label this test does not know")
            }
        }
        println("vectors: ${signed.size} signed objects")
    }

    private fun checkStatement(
        name: String,
        bytes: ByteArray,
        signatures: List<ByteArray>,
        id: String,
    ) {
        val read = statements.read(bytes).ok()
        assertEquals(id, read.id.toString(), name)
        val written = when (val kind = read.fields.kind) {
            is DeviceAddFields -> statements.writeDeviceAdd(
                read.fields.common,
                kind,
                device = { signatures[0] },
                person = { signatures[1] },
            )

            else -> statements.write(read.fields, key = { signatures.single() })
        }
        assertContentEquals(bytes, written, "$name, written from its fields")
    }

    private fun checkHeader(
        name: String,
        bytes: ByteArray,
        signatures: List<ByteArray>,
        id: String,
    ) {
        val read = entries.read(bytes).ok()
        assertEquals(id, read.id.toString(), name)
        val written = entries.write(read.fields, device = { signatures.single() })
        assertContentEquals(bytes, written, "$name, written from its fields")
    }

    private fun checkRecoveryBox(
        name: String,
        bytes: ByteArray,
    ) {
        val read = RecoveryKit(primitives).readBox(bytes).ok()
        assertContentEquals(bytes, read.toByteArray(), name)
        assertEquals(PAPER_BOX_SIZE, bytes.size, "$name: the size the format quotes")
    }

    @Test
    fun `every plain object reads and is written back to the same bytes`() {
        val plain = vectors.getValue("plain").jsonArray
        plain.forEach { case ->
            val o = case.jsonObject
            val name = o.string("name")
            val bytes = o.string("hex").hexToByteArray()
            assertEquals(tree(o.getValue("value")), (decodeCbor(bytes) as Decoded.Item).item, name)
            val written = when {
                name.startsWith("what") -> entries.whatOf(bytes, hasPayload = true).ok().toCbor().let(::encodeCbor)
                name.startsWith("payload") -> entries.payloadOf(bytes).ok().toCbor().let(::encodeCbor)
                name == "name record" -> NameRecords(primitives).let { it.write(it.read(bytes).ok().fields) }
                else -> fail("$name: a plain object this test does not know")
            }
            assertContentEquals(bytes, written, name)
        }
        println("vectors: ${plain.size} plain objects")
    }

    @Test
    fun `every derived value is derived the same`() {
        val derived = vectors.getValue("derived").jsonArray.map { it.jsonObject }
        val pads = PadStream(derived)
        derived.forEach { case ->
            val name = case.string("name")
            val inputs = case.getValue("inputs").jsonObject
            val expected = case.string("value")
            val actual = derive(name, inputs) ?: pads.check(name, inputs)
            assertEquals(expected, actual, name)
        }
        println("vectors: ${derived.size} derived values")
    }

    @Suppress("CyclomaticComplexMethod") // One branch for each derived value of the vectors.
    private fun derive(
        name: String,
        inputs: JsonObject,
    ): String? {
        fun bytes(key: String) = inputs.string(key).hexToByteArray()
        fun id(key: String) = Id.of(bytes(key))
        fun ids(key: String) = inputs.getValue(key).jsonArray.map { Id.of(it.jsonPrimitive.content.hexToByteArray()) }
        val kit = RecoveryKit(primitives)
        val value: Any = when {
            name.startsWith("H(") -> primitives.hash("id/statement", bytes("data"))

            name.startsWith("KDF(") -> {
                val size = if (name.endsWith("80)")) 80 else 32
                primitives.kdf(bytes("key"), "key/header", bytes("context"), size)
            }

            name == "key commitment" -> keys.commitment(bytes("secret"))

            name == "key-after hash" -> keys.afterHash(ids("after"))

            name.startsWith("key id") -> {
                val collection = inputs["collection"]?.let { id("collection") }
                keys.keyId(collection, PublicBytes(bytes("commit")), ids("after"))
            }

            name == "header key" -> keys.workingKeys(bytes("secret"), id("collection"), id("keyId")).header

            name == "payload key" -> keys.workingKeys(bytes("secret"), id("collection"), id("keyId")).payload

            name == "sealing secret: X25519 secret" -> SealingKeys.x25519Secret(primitives, bytes("secret"))

            name == "sealing secret: ML-KEM seed, d then z" -> SealingKeys.mlKemSeed(primitives, bytes("secret"))

            name == "private part: secret" -> keys.privatePartSecret(bytes("secret"), id("acct"), id("person"))

            name == "private part: key id" -> keys.privatePartKeyId(id("person"))

            name == "private part: header key" -> keys.workingKeys(bytes("secret"), id("person"), id("keyId")).header

            name == "private part: payload key" -> keys.workingKeys(bytes("secret"), id("person"), id("keyId")).payload

            name == "keybox context" -> keys.keyboxContext(id("acct"), id("person"), ids("holds"))

            name == "kit: check" -> kit.check(bytes("code"))

            name == "kit: on paper" -> kit.paper(bytes("code")).concatToString()

            name == "kit: signing seed" -> kit.signingSeed(bytes("code"))

            name == "kit: ML-DSA seed" -> kit.pqSeed(bytes("code"))

            name == "kit: box key" -> kit.boxKey(bytes("code"))

            name == "name record: id" -> NameRecords(primitives).read(bytes("record")).ok().id

            name.startsWith("blob nonce") -> {
                val piece = inputs.getValue("piece").jsonPrimitive.int.toLong()
                Blobs(primitives).nonce(piece, inputs.getValue("last").jsonPrimitive.boolean)
            }

            name == "hash of a payload" -> entries.payloadHash(bytes("bytes"))

            name.startsWith("pad, ") -> return null

            else -> fail("$name: a derived value this test does not know")
        }
        return when (value) {
            is ByteArray -> value.toHexString()
            else -> value.toString()
        }
    }

    /**
     * The padding vectors give a message as the SHA-256 of bytes of the stream that wrote the
     * vectors (`fill` of `vectors.py`): SHA-256 of `"vectors" ‖ u64(counter)`, joined. The
     * messages follow each other in the stream, so the first one's place fixes the rest.
     */
    private class PadStream(derived: List<JsonObject>) {
        private val pads = derived.filter { it.string("name").startsWith("pad, ") }
        private var counter: Long = run {
            val first = pads.first { it.getValue("inputs").jsonObject.getValue("length").jsonPrimitive.int > 0 }
            val inputs = first.getValue("inputs").jsonObject
            val length = inputs.getValue("length").jsonPrimitive.int
            (0L until SEARCH).firstOrNull { sha256(fill(it, length)).toHexString() == inputs.string("message") }
                ?: fail("the padding vectors' stream is not found")
        }

        fun check(
            name: String,
            inputs: JsonObject,
        ): String {
            val length = inputs.getValue("length").jsonPrimitive.int
            val message = fill(counter, length)
            counter += (length + BLOCK - 1) / BLOCK
            assertEquals(inputs.string("message"), sha256(message).toHexString(), "$name: the message")
            val padded = pad(message)
            assertEquals(inputs.getValue("paddedLength").jsonPrimitive.int, padded.size, "$name: the padded length")
            assertContentEquals(message, unpad(padded), "$name: unpadded")
            return sha256(padded).toHexString()
        }

        private fun fill(
            from: Long,
            length: Int,
        ): ByteArray {
            val out = ByteArray(length)
            var at = 0
            var block = from
            while (at < length) {
                val chunk = sha256("vectors".toByteArray() + java.nio.ByteBuffer.allocate(8).putLong(block++).array())
                chunk.copyInto(out, at, 0, minOf(BLOCK, length - at))
                at += BLOCK
            }
            return out
        }

        private companion object {
            const val BLOCK = 32
            const val SEARCH = 10_000L

            fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
        }
    }

    private companion object {
        /** The size of a recovery box. */
        const val PAPER_BOX_SIZE = 3_566
    }
}

/**
 * A value of the vectors as an item: `{"b": hex}`, `{"t": text}`, `{"m": [[key, value], …]}`, a
 * list, an integer, a boolean.
 */
fun tree(element: JsonElement): CborItem = when (element) {
    is JsonArray -> CborList(element.map(::tree))

    is JsonPrimitive -> if (element.isString) {
        fail("a bare string in a tree")
    } else {
        element.content.toBooleanStrictOrNull()?.let(::CborBool) ?: CborUInt(element.content.toULong())
    }

    is JsonObject -> {
        val (tag, value) = element.entries.single()
        when (tag) {
            "b" -> CborBytes(value.jsonPrimitive.content.hexToByteArray())

            "t" -> CborText(value.jsonPrimitive.content)

            "m" -> CborMap(
                value.jsonArray.associate { pair ->
                    pair.jsonArray[0].jsonPrimitive.content.toULong() to tree(pair.jsonArray[1])
                },
            )

            else -> fail("an unknown tag $tag in a tree")
        }
    }
}

private fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content
