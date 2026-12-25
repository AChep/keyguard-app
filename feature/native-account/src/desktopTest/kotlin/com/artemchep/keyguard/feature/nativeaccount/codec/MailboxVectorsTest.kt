package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.Id
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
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
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Mailbox vectors (`vectors.json`, `mailbox`), made by the reference script
 * with independent signatures and a sealed item. Ed25519 is deterministic. ML-DSA-65
 * is hedged in the native library, so check both signatures and compare the bytes up
 * to the start of the ML-DSA-65 signature.
 */
@Suppress("TooManyFunctions") // One test for each kind of vector, and the readers of the file.
class MailboxVectorsTest {
    private val vectors: JsonObject = run {
        val directory = System.getProperty("keyguard.nativeAccount.vectors")
            ?: fail("The system property keyguard.nativeAccount.vectors, the vectors' directory, is not set.")
        val file = File(directory, "vectors.json")
        if (!file.isFile) fail("The format's vectors are missing: ${file.absolutePath}")
        Json.parseToJsonElement(file.readText()).jsonObject
    }
    private val mailbox = vectors.getValue("mailbox").jsonObject
    private val keys = mailbox.getValue("keys").jsonObject
    private val crypto = NativeCryptoAdapter
    private val primitives = Primitives(crypto)
    private val items = MailboxItems(primitives)
    private val naming = BundleNaming.of(primitives)

    private val acct = keys.id("acct")
    private val from = keys.id("from")
    private val to = keys.id("to")
    private val giver = crypto.deviceKey(primitives, keys.bytes("giverSeed"))
    private val giverKey = PersonPublicKey(
        PublicBytes(keys.bytes("giverSignKey")),
        PublicBytes(keys.bytes("giverPqSignKey")),
    )
    private val receiver = SealingKeys.of(primitives, keys.bytes("receiverSessionSecret"))
    private val otherReceiver = SealingKeys.of(primitives, keys.bytes("otherReceiverSessionSecret"))

    @Test
    fun `the script's signing keys are the native library's`() {
        assertEquals(giverKey.pqSignKey, devicePqSignKeyOf(primitives, keys.bytes("giverSeed")))
        assertEquals(giverKey.signKey, PublicBytes(crypto.ed25519PublicKey(keys.bytes("giverSeed"))))
        val other = keys.bytes("otherSeed")
        assertEquals(PublicBytes(keys.bytes("otherSignKey")), PublicBytes(crypto.ed25519PublicKey(other)))
    }

    @Test
    fun `every item reads, is written back with the same body and Ed25519 signature, and is sealed and opened again`() {
        val cases = mailbox.getValue("items").jsonArray.map { it.jsonObject }
        cases.forEach { case ->
            val name = case.string("name")
            val signed = case.bytes("signed")
            assertEquals(case.int("signedSize"), signed.size, name)
            assertEquals(case.int("paddedSize"), pad(signed).size, name)
            assertEquals(case.int("sealedSize"), MailboxItems.sealedSize(signed.size), name)
            val context = acct.toByteArray() + from.toByteArray() + to.toByteArray()
            assertEquals(case.string("context"), context.toHexString(), name)
            val read = items.readSigned(signed, acct, from, to)
            val unsigned = assertIs<ItemRead.Ok<UnsignedItem>>(read, name).value
            val item = assertIs<ItemRead.Ok<MailboxItem>>(items.check(unsigned, giverKey), name).value
            assertEquals(tree(case.getValue("value")), (decodeCbor(unsigned.body) as Decoded.Item).item, name)
            assertNamed(item.bundle, name)
            val written = items.signed(acct, from, to, item.bundle, giver)
            assertEquals(signed.size, written.size, name)
            val deterministic = signed.size - PQ_SIGNATURE_SIZE
            assertContentEquals(signed.copyOf(deterministic), written.copyOf(deterministic), name)
            assertEquals(signed.size, MailboxItems.signedSize(acct, from, to, item.bundle), name)
            val made = assertIs<ItemMade.Made>(items.make(acct, from, to, item.bundle, giver, receiver.publicKey), name)
            assertEquals(case.int("sealedSize"), made.bytes.size, name)
            assertEquals(MAILBOX_FORMAT.toByte(), made.bytes.first(), name)
            val opened = items.openItem(made.bytes, receiver, acct, from, to, giverKey)
            assertEquals(item, assertIs<ItemRead.Ok<MailboxItem>>(opened, name).value, name)
        }
        println("vectors: ${cases.size} mailbox items")
    }

    @Test
    fun `the largest item is made, and one byte more is not`() {
        mailbox.getValue("sized").jsonArray.map { it.jsonObject }.forEach { case ->
            val name = case.string("name")
            val bundle = Bundle(statements = listOf(PublicBytes(counted(case.int("statementLength")))))
            val signed = items.signed(acct, from, to, bundle, giver)
            assertEquals(case.int("signedSize"), signed.size, name)
            assertEquals(case.int("signedSize"), MailboxItems.signedSize(acct, from, to, bundle), name)
            assertEquals(case.string("head"), signed.copyOf(64).toHexString(), name)
            val prefix = signed.copyOf(signed.size - PQ_SIGNATURE_SIZE)
            assertEquals(case.string("prefixSha256"), sha256(prefix).toHexString(), name)
            val unsigned = assertIs<ItemRead.Ok<UnsignedItem>>(items.readSigned(signed, acct, from, to), name).value
            assertIs<ItemRead.Ok<MailboxItem>>(items.check(unsigned, giverKey), name)
            assertEquals(case.int("paddedSize"), pad(signed).size, name)
            val made = items.make(acct, from, to, bundle, giver, receiver.publicKey)
            if (case.getValue("made").jsonPrimitive.boolean) {
                val bytes = assertIs<ItemMade.Made>(made, name).bytes
                assertEquals(case.int("sealedSize"), bytes.size, name)
                assertTrue(bytes.size <= OBJECT_LIMIT, name)
                assertEquals(MAILBOX_SIGNED_LIMIT, signed.size, name)
                val opened = items.openItem(bytes, receiver, acct, from, to, giverKey)
                assertEquals(bundle, assertIs<ItemRead.Ok<MailboxItem>>(opened, name).value.bundle, name)
            } else {
                assertEquals(ItemMade.TooLarge(MAILBOX_SIGNED_LIMIT + 1), made, name)
                assertTrue(case.int("sealedSize") > OBJECT_LIMIT, name)
            }
        }
    }

    @Test
    fun `every refused item is refused for its own reason`() {
        val cases = mailbox.getValue("refused").jsonArray.map { it.jsonObject }
        cases.forEach { case ->
            val why = case.string("why")
            val read = when {
                case.containsKey("item") -> items.open(case.bytes("item"), receiver, acct, from, to)

                case.containsKey("itemSize") -> {
                    val bytes = ByteArray(case.int("itemSize")).also { it[0] = MAILBOX_FORMAT.toByte() }
                    items.open(bytes, receiver, acct, from, to)
                }

                else -> {
                    val sealTo = case["sealTo"]?.let { otherReceiver } ?: receiver
                    val padded = case["padded"]?.let { case.bytes("padded") } ?: pad(case.bytes("signed"))
                    val sealed = primitives.seal(sealTo.publicKey, Labels.MAILBOX, case.bytes("context"), padded)
                    items.openItem(byteArrayOf(1) + sealed, receiver, acct, from, to, giverKey)
                }
            }
            assertEquals(case.string("refusal"), refusalOf(read), why)
            if (read is ItemRead.OtherFormat) assertEquals(case.int("format"), read.format, why)
            if (read is ItemRead.NotThisPair) assertEquals(case.string("field"), read.field, why)
        }
        println("vectors: ${cases.size} mailbox items refused")
    }

    @Test
    fun `the signature covers ignored keys and unknown asks`() {
        mailbox.getValue("ignored").jsonArray.map { it.jsonObject }.forEach { case ->
            val name = case.string("name")
            fun open(signed: ByteArray): MailboxItem {
                val unsigned = assertIs<ItemRead.Ok<UnsignedItem>>(items.readSigned(signed, acct, from, to), name)
                return assertIs<ItemRead.Ok<MailboxItem>>(items.check(unsigned.value, giverKey), name).value
            }
            assertEquals(open(case.bytes("without")), open(case.bytes("signed")), name)
        }
    }

    @Test
    fun `an independently sealed item opens with the receiver's secret to its signed object`() {
        val cases = mailbox.getValue("sealed").jsonArray.map { it.jsonObject }
        assertTrue(cases.isNotEmpty())
        cases.forEach { case ->
            val name = case.string("name")
            val bytes = case.bytes("item")
            val context = acct.toByteArray() + from.toByteArray() + to.toByteArray()
            assertEquals(case.string("context"), context.toHexString(), name)
            val opened = assertIs<ItemRead.Ok<UnsignedItem>>(items.open(bytes, receiver, acct, from, to), name).value
            val signed = encodeCbor(CborList(listOf(CborBytes(opened.body), opened.signature.cbor())))
            assertEquals(case.string("signed"), signed.toHexString(), name)
            assertIs<ItemRead.Ok<MailboxItem>>(items.check(opened, giverKey), name)
            assertEquals(ItemRead.SealDoesNotOpen, items.open(bytes, otherReceiver, acct, from, to), name)
        }
    }

    @Test
    fun `a foreign prefix invalidates both the seal and the signature`() {
        val foreign = MailboxItems(Primitives(crypto, TEST_PREFIX))
        val bundle = Bundle(names = listOf(PublicBytes(counted(40))))
        val made = assertIs<ItemMade.Made>(foreign.make(acct, from, to, bundle, giver, receiver.publicKey)).bytes
        val opened = foreign.openItem(made, receiver, acct, from, to, giverKey)
        assertEquals(bundle, assertIs<ItemRead.Ok<MailboxItem>>(opened).value.bundle)
        assertEquals(ItemRead.SealDoesNotOpen, items.openItem(made, receiver, acct, from, to, giverKey))
        // Signed under one prefix, the signature does not check under the other.
        val signed = foreign.signed(acct, from, to, bundle, giver)
        val unsigned = assertIs<ItemRead.Ok<UnsignedItem>>(items.readSigned(signed, acct, from, to)).value
        assertEquals(ItemRead.BadSignature, items.check(unsigned, giverKey))
    }

    /**
     * Each header of [bundle] comes with the `deviceAdd` whose id is its `dev`, where it came with
     * one. That the item carries each once, in ascending order of ids,
     * its bytes written again show.
     */
    private fun assertNamed(
        bundle: Bundle,
        name: String,
    ) {
        val pairs = bundle.entries.flatMap { row ->
            listOf(row.header to row.deviceAdd) + row.named.map { it.header to it.deviceAdd }
        }
        pairs.forEach { (header, deviceAdd) ->
            if (deviceAdd == null) return@forEach
            val dev = assertIs<HeaderNames.DeviceAdd>(naming.headerNames(header), name).id
            assertEquals(dev, naming.deviceAddId(deviceAdd), name)
        }
    }

    private fun refusalOf(read: ItemRead<*>): String = when (read) {
        is ItemRead.Ok -> "none"
        is ItemRead.OtherFormat -> "OtherFormat"
        ItemRead.TooLarge -> "TooLarge"
        ItemRead.SealDoesNotOpen -> "SealDoesNotOpen"
        is ItemRead.Malformed -> "Malformed"
        is ItemRead.NotThisPair -> "NotThisPair"
        ItemRead.BadSignature -> "BadSignature"
    }

    private fun counted(length: Int): ByteArray = ByteArray(length) { ((31 * it + 7) % 256).toByte() }

    private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content

    private fun JsonObject.int(key: String): Int = getValue(key).jsonPrimitive.int

    private fun JsonObject.bytes(key: String): ByteArray = string(key).hexToByteArray()

    private fun JsonObject.id(key: String): Id = Id.parseHex(string(key))
}
