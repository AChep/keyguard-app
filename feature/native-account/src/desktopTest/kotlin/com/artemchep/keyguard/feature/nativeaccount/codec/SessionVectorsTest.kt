package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pair.AddDeviceFirst
import com.artemchep.keyguard.feature.nativeaccount.pair.CodeRead
import com.artemchep.keyguard.feature.nativeaccount.pair.Handshakes
import com.artemchep.keyguard.feature.nativeaccount.pair.NativePairingCode
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingMessage
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingMessages
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingPurpose
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingRead
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingRelay
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingTypes
import com.artemchep.keyguard.feature.nativeaccount.pair.SessionProofs
import com.artemchep.keyguard.feature.nativeaccount.pair.personKeysContext
import com.artemchep.keyguard.feature.nativeaccount.pair.personKeysOf
import com.artemchep.keyguard.feature.nativeaccount.pair.personKeysPlaintext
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
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Session vectors (`vectors.json`, `session`), made by the reference
 * script by another hand: frames, the messages of a session, a bundle in parts, ends and
 * their digest, the relay's names, the pairing code, the prologues, the digits and the
 * person's keys. The X25519 and the seal are the native library's.
 */
@Suppress("TooManyFunctions") // One test for each kind of vector.
class SessionVectorsTest {
    private val vectors: JsonObject = run {
        val directory = System.getProperty("keyguard.nativeAccount.vectors")
            ?: fail("The system property keyguard.nativeAccount.vectors, the vectors' directory, is not set.")
        val file = File(directory, "vectors.json")
        if (!file.isFile) fail("The format's vectors are missing: ${file.absolutePath}")
        Json.parseToJsonElement(file.readText()).jsonObject
    }
    private val session = vectors.getValue("session").jsonObject
    private val crypto = NativeCryptoAdapter
    private val primitives = Primitives(crypto)
    private val naming = BundleNaming.of(primitives)
    private val handshakes = Handshakes(primitives)

    @Test
    fun `session proofs require both signatures on this transcript in the correct role`() {
        val case = session.getValue("proofs").jsonObject
        val seed = case.string("seed").hexToByteArray()
        val hh = case.string("hh").hexToByteArray()
        val key = PersonPublicKey(PublicBytes(crypto.ed25519PublicKey(seed)), devicePqSignKeyOf(primitives, seed))
        val proofs = SessionProofs(primitives, crypto.deviceKey(primitives, seed), key)
        for (initiator in listOf(true, false)) {
            val proof = case.string(if (initiator) "initiator" else "responder").hexToByteArray()
            val native = proofs.sign(hh, initiator)
            assertContentEquals(proof.copyOf(SIGNATURE_SIZE), native.copyOf(SIGNATURE_SIZE))
            assertTrue(proofs.verify(hh, initiator, native))
            assertTrue(proofs.verify(hh, initiator, proof))
            assertFalse(proofs.verify(hh, !initiator, proof))
            assertFalse(proofs.verify(ByteArray(hh.size), initiator, proof))
            assertFalse(proofs.verify(hh, initiator, proof.copyOf(SIGNATURE_SIZE)))
            for (index in listOf(0, SIGNATURE_SIZE)) {
                val changed = proof.copyOf()
                changed[index] = changed[index].inc()
                assertFalse(proofs.verify(hh, initiator, changed))
            }
        }
    }

    @Test
    fun `a message is cut into the frames of the vectors`() {
        val writer = FrameWriter()
        val joiner = FrameJoiner()
        val whole = session.getValue("frames").jsonObject.getValue("whole").jsonArray.map { it.jsonObject }
        whole.forEach { case ->
            val name = case.string("name")
            val message = counted(case.getValue("length").jsonPrimitive.int)
            val frames = writer.frames(MessageBytes(case.getValue("type").jsonPrimitive.int, message))
            val expected = case.getValue("frames").jsonArray
            assertEquals(expected.size, frames.size, name)
            frames.zip(expected).forEach { (frame, want) ->
                if (want is JsonObject) {
                    assertEquals(want.getValue("size").jsonPrimitive.int, frame.size, name)
                    assertEquals(want.string("head"), frame.copyOf(FRAME_HEADER_SIZE).toHexString(), name)
                    assertEquals(want.string("sha256"), sha256(frame).toHexString(), name)
                } else {
                    assertEquals(want.jsonPrimitive.content, frame.toHexString(), name)
                }
            }
            val joined = frames.map(joiner::accept)
            joined.dropLast(1).forEach { assertEquals(Joined.More, it, name) }
            assertContentEquals(message, assertIs<Joined.Message>(joined.last()).messages.single().bytes, name)
        }
    }

    @Test
    fun `frames of two messages interleaved join into both, handed on in the order of their numbers`() {
        val case = session.getValue("frames").jsonObject.getValue("interleaved").jsonObject
        val joiner = FrameJoiner()
        val frames = case.getValue("frames").jsonArray.map { it.jsonPrimitive.content.hexToByteArray() }
        val messages = frames
            .map(joiner::accept)
            .filterIsInstance<Joined.Message>()
            .flatMap { it.messages }
        // The second message ends first; the joiner hands them on in the order of their
        // numbers, which is the order the vectors list them in.
        val expected = case.getValue("messages").jsonArray.map { it.jsonObject }
        assertEquals(expected.map { it.getValue("type").jsonPrimitive.int }, messages.map { it.type })
        assertEquals(expected.map { it.string("hex") }, messages.map { it.bytes.toHexString() })
    }

    @Test
    fun `every refused sequence of frames is refused at its frame`() {
        val refused = session.getValue("frames").jsonObject.getValue("refused").jsonArray.map { it.jsonObject }
        refused.forEach { case ->
            val why = case.string("why")
            val joiner = FrameJoiner()
            val answers = case.getValue("frames").jsonArray.map {
                joiner.accept(it.jsonPrimitive.content.hexToByteArray())
            }
            val at = case.getValue("refusedAt").jsonPrimitive.int
            answers.take(at).forEach { assertTrue(it !is Joined.Refused, why) }
            assertIs<Joined.Refused>(answers[at], why)
        }
        println("vectors: ${refused.size} sequences of frames refused")
    }

    @Test
    fun `every message reads, and is written back to the same bytes`() {
        val messages = session.getValue("messages").jsonArray.map { it.jsonObject }
        messages.forEach { case ->
            val name = case.string("name")
            val bytes = case.string("hex").hexToByteArray()
            assertEquals(tree(case.getValue("value")), item(bytes), name)
            val read = SessionMessages.read(MessageBytes(case.getValue("type").jsonPrimitive.int, bytes), naming)
            val message = assertIs<SessionRead.Ok>(read, name).message
            val written = SessionMessages.write(message, naming)
            assertEquals(case.getValue("type").jsonPrimitive.int, written.type, name)
            assertEquals(case.string("hex"), written.bytes.toHexString(), name)
        }
        session.getValue("refusedMessages").jsonArray.map { it.jsonObject }.forEach { case ->
            val read = SessionMessages.read(message(case), naming)
            assertIs<SessionRead.Refused>(read, case.string("why"))
        }
        val skipped = session.getValue("skipped").jsonObject
        assertEquals(
            SessionRead.Skipped(skipped.getValue("type").jsonPrimitive.int),
            SessionMessages.read(message(skipped), naming),
        )
        println("vectors: ${messages.size} messages of a session")
    }

    @Test
    fun `a bundle carries each deviceAdd once, and every header that names it comes with it`() {
        val messages = session.getValue("messages").jsonArray.map { it.jsonObject }.associateBy { it.string("name") }
        fun bundle(name: String) = bundlePart(messages.getValue(name).string("hex")).bundle

        // Two rows by one device: one deviceAdd, beside each row.
        val two = bundle("Bundle, two rows by one device: its deviceAdd once")
        val add = two.deviceAdds().single()
        assertEquals(listOf(add, add), two.entries.map { it.deviceAdd })
        // Every field: the first row's header and the header it names each come with their
        // writer's deviceAdd, in ascending order of ids; the second row's header names none.
        val every = bundle("Bundle, every field")
        val (first, second) = every.entries
        val named = first.named.single()
        assertEquals(setOfNotNull(first.deviceAdd, named.deviceAdd), every.deviceAdds().toSet())
        assertEquals(2, every.deviceAdds().size)
        listOf(first.header to first.deviceAdd, named.header to named.deviceAdd).forEach { (header, deviceAdd) ->
            val dev = (naming.headerNames(header) as HeaderNames.DeviceAdd).id
            assertEquals(dev, naming.deviceAddId(checkNotNull(deviceAdd)))
        }
        assertNull(second.deviceAdd)
    }

    @Test
    fun `a bundle in two parts joins into the joined bundle`() {
        val case = session.getValue("bundleParts").jsonObject
        val parts = case.getValue("parts").jsonArray.map { bundlePart(it.jsonPrimitive.content) }
        assertEquals(listOf(true, false), parts.map { it.more })
        assertTrue(parts[0].bundle.joinsWith(parts[1].bundle))
        val joined = parts.map { it.bundle }.reduce(Bundle::plus)
        val written = SessionMessages.write(SessionMessage.BundlePart(joined, more = false), naming)
        assertEquals(case.string("joined"), written.bytes.toHexString())
        assertEquals(bundlePart(case.string("joined")).bundle, joined)
        // A person's row whose count and digest differ in two parts: each reads, and they do not join.
        val disagreeing = case.getValue("disagreeing").jsonObject.getValue("parts").jsonArray
            .map { bundlePart(it.jsonPrimitive.content).bundle }
        assertFalse(disagreeing[0].joinsWith(disagreeing[1]))
    }

    @Test
    fun `ends have one order and their digest`() {
        session.getValue("ends").jsonArray.map { it.jsonObject }.forEach { case ->
            val name = case.string("name")
            // Each person's tips, and the ids of the statements of that person the device holds.
            val statements = case.getValue("statements").jsonArray.associate { row ->
                val (person, tips, held) = row.jsonArray
                Id.parseHex(person.jsonPrimitive.content) to StatementRow.of(
                    tips = tips.jsonArray.map { Id.parseHex(it.jsonPrimitive.content) },
                    held = held.jsonArray.map { Id.parseHex(it.jsonPrimitive.content) },
                    primitives = primitives,
                )
            }
            val chains = case.getValue("chains").jsonArray.associate { row ->
                val (chain, ids) = row.jsonArray
                val (dev, auth) = chain.jsonArray.map { Id.parseHex(it.jsonPrimitive.content) }
                ChainId(dev, auth) to ids.jsonArray.map { Id.parseHex(it.jsonPrimitive.content) }
            }
            val ends = Ends.of(statements, chains)
            val encoding = encodeCbor(CborList(listOf(ends.statementRows(), ends.chainRows())))
            assertEquals(case.string("encoding"), encoding.toHexString(), name)
            assertEquals(case.string("digest"), ends.digest(primitives).toString(), name)
            case["message"]?.let {
                val written = SessionMessages.write(SessionMessage.EndsPart(ends, more = false), naming)
                assertEquals(it.jsonPrimitive.content, written.bytes.toHexString(), name)
            }
        }
    }

    @Test
    fun `the relay's names are those of the vectors, from either device`() {
        val case = session.getValue("relay").jsonObject
        val a = SealingKeys.of(primitives, case.string("sessionSecretA").hexToByteArray())
        val b = SealingKeys.of(primitives, case.string("sessionSecretB").hexToByteArray())
        assertEquals(case.string("publicA"), a.publicKey.toByteArray().copyOf(32).toHexString())
        assertEquals(case.string("publicB"), b.publicKey.toByteArray().copyOf(32).toHexString())
        val dh = crypto.x25519(case.string("x25519A").hexToByteArray(), case.string("publicB").hexToByteArray())
        assertEquals(case.string("dh"), dh?.toHexString())
        val acct = Id.parseHex(case.string("acct"))
        val deviceA = Id.parseHex(case.string("deviceA"))
        val deviceB = Id.parseHex(case.string("deviceB"))
        val ofA = assertNotNull(RelayNames.of(primitives, a, b.publicKey, acct, me = deviceA, peer = deviceB))
        val ofB = assertNotNull(RelayNames.of(primitives, b, a.publicKey, acct, me = deviceB, peer = deviceA))
        listOf(ofA, ofB).forEach { names ->
            assertEquals(case.string("room"), names.room.toString())
            assertEquals(case.string("signal"), names.signalKey.toHexString())
        }
        assertEquals(case.string("slotAToB"), ofA.toPeer.toString())
        assertEquals(case.string("slotAToB"), ofB.fromPeer.toString())
        assertEquals(case.string("slotBToA"), ofA.fromPeer.toString())
        assertEquals(case.string("slotBToA"), ofB.toPeer.toString())
        assertEquals(case.getValue("nameA").jsonPrimitive.int, ofA.signalName)
        assertEquals(case.getValue("nameB").jsonPrimitive.int, ofB.signalName)
        val zeros = PublicBytes(ByteArray(1_600))
        assertNull(RelayNames.of(primitives, a, zeros, acct, deviceA, deviceB), "a key of small order")
        assertNull(RelayNames.of(primitives, a, b.publicKey, acct, deviceA, deviceA), "one device")
    }

    @Test
    fun `every code reads, is written back to the same bytes and text, and every refused code is refused`() {
        val codes = session.getValue("codes").jsonObject
        codes.getValue("accepted").jsonArray.map { it.jsonObject }.forEach { case ->
            val name = case.string("name")
            val code = assertIs<CodeRead.Ok>(NativePairingCode.read(case.string("hex").hexToByteArray()), name).code
            assertEquals(case.string("secret"), code.secret.toHexString(), name)
            assertEquals(case.string("key"), code.showerKey.toString(), name)
            assertEquals(case.getValue("expiresAt").jsonPrimitive.content.toLong(), code.expiresAt, name)
            assertEquals(case.string("relay").ifEmpty { null }, code.relay, name)
            assertEquals(case.string("ice").ifEmpty { null }, code.ice, name)
            assertEquals(case.getValue("purpose").jsonPrimitive.int, code.purpose.code, name)
            val text = assertIs<CodeRead.Ok>(NativePairingCode.readText(case.string("text").lowercase()), name).code
            assertEquals(code.purpose, text.purpose, name)
            if (!name.contains("skip")) {
                assertEquals(case.string("hex"), code.toByteArray().toHexString(), name)
                assertEquals(case.string("text"), code.toText(), name)
            }
        }
        val refused = codes.getValue("refused").jsonArray.map { it.jsonObject }
        refused.forEach { case ->
            val read = NativePairingCode.read(case.string("hex").hexToByteArray())
            val why = case.string("why")
            assertEquals(case.string("refusal"), assertIs<CodeRead.Refused>(read, why).reason.name, why)
        }
        println("vectors: ${refused.size} codes refused")
    }

    @Test
    fun `the prologues, the commitment and the digits are those of the vectors`() {
        val pairing = session.getValue("pairing").jsonObject
        pairing.getValue("prologues").jsonArray.map { it.jsonObject }.forEach { case ->
            val actual = case["purpose"]?.let { purpose ->
                handshakes.pairPrologue(PairingPurpose.entries.single { it.code == purpose.jsonPrimitive.int })
            } ?: handshakes.sessionPrologue(
                acct = Id.parseHex(case.string("acct")),
                initiator = Id.parseHex(case.string("initiator")),
                responder = Id.parseHex(case.string("responder")),
            )
            assertEquals(case.string("hex"), actual.toHexString(), case.string("name"))
        }
        val digits = pairing.getValue("digits").jsonObject
        fun public(key: String) = PublicBytes(digits.string(key).hexToByteArray())
        assertEquals(public("commitment"), handshakes.commitment(public("showerNonce").toByteArray()))
        assertDigits(PairingPurpose.AddDevice, digits)
        assertDigits(PairingPurpose.Join, pairing.getValue("digitsJoin").jsonObject)
        val refused = pairing.getValue("nonceRefused").jsonObject
        val commitment = PublicBytes(refused.string("commitment").hexToByteArray())
        assertFalse(handshakes.fits(commitment, PublicBytes(refused.string("revealed").hexToByteArray())))
        assertTrue(handshakes.fits(public("commitment"), public("showerNonce")))
    }

    private fun assertDigits(
        purpose: PairingPurpose,
        case: JsonObject,
    ) {
        fun public(key: String) = PublicBytes(case.string(key).hexToByteArray())
        assertEquals(purpose.code, case.getValue("purpose").jsonPrimitive.int)
        val computed = handshakes.digits(
            codeSecret = case.string("codeSecret").hexToByteArray(),
            hh = public("hh"),
            purpose = purpose,
            readerKey = public("readerKey"),
            showerKey = public("showerKey"),
            readerNonce = public("readerNonce"),
            showerNonce = public("showerNonce"),
        )
        assertEquals(case.string("digits"), computed, "$purpose")
    }

    @Test
    fun `message 1 of flow 1 reads and is written back with the relay settings of a code the new device shows`() {
        val cases = session.getValue("pairing").jsonObject.getValue("messages").jsonArray.map { it.jsonObject }
            .filter { it["purpose"] != null }
        assertEquals(2, cases.size)
        cases.forEach { case ->
            val name = case.string("name")
            val read = PairingMessages.read(MessageBytes(PairingTypes.FLOW, case.string("hex").hexToByteArray()))
            val flow = assertIs<PairingMessage.Flow>(assertIs<PairingRead.Ok>(read, name).message)
            val first = assertNotNull(AddDeviceFirst.read(flow.items, PairingPurpose.Join), name)
            val relay = PairingRelay(
                url = case.string("relay").ifEmpty { null },
                ice = case.string("ice").ifEmpty { null },
                storage = case.getValue("storage").jsonPrimitive.boolean,
            )
            assertEquals(relay, first.relay, name)
            assertEquals(case.string("hex"), PairingMessages.write(first.toMessage()).bytes.toHexString(), name)
            assertNull(AddDeviceFirst.read(flow.items, PairingPurpose.AddDevice), name)
        }
    }

    @Test
    fun `the messages of a pairing read and are written back`() {
        session.getValue("pairing").jsonObject.getValue("messages").jsonArray.map { it.jsonObject }.forEach { case ->
            val type = case["type"]?.jsonPrimitive?.int ?: PairingTypes.FLOW
            val bytes = case.string("hex").hexToByteArray()
            val read = PairingMessages.read(MessageBytes(type, bytes))
            val message = assertIs<PairingRead.Ok>(read, case.string("name")).message
            if (type == PairingTypes.FLOW) assertIs<PairingMessage.Flow>(message)
            assertEquals(case.string("hex"), PairingMessages.write(message).bytes.toHexString(), case.string("name"))
        }
    }

    @Test
    fun `the person's keys are sealed under their context, and do not open for another hh`() {
        val case = session.getValue("pairing").jsonObject.getValue("personKeys").jsonObject
        val seed = case.string("signingSeed").hexToByteArray()
        val sealingSecret = case.string("sealingSecret").hexToByteArray()
        val plaintext = personKeysPlaintext(seed, sealingSecret)
        assertEquals(case.string("plaintext"), plaintext.toHexString())
        val context = personKeysContext(
            Id.parseHex(case.string("acct")),
            Id.parseHex(case.string("person")),
            Id.parseHex(case.string("deviceAdd")),
            PublicBytes(case.string("hh").hexToByteArray()),
        )
        assertEquals(case.string("context"), context.toHexString())
        val device = SealingKeys.of(primitives, crypto.randomBytes(32))
        val sealed = primitives.seal(device.publicKey, Labels.PERSON_KEYS, context, plaintext)
        assertEquals(case.getValue("sealedSize").jsonPrimitive.int, sealed.size, "the size the format quotes")
        val opened = assertNotNull(primitives.open(device, Labels.PERSON_KEYS, context, sealed))
        val secrets = assertNotNull(personKeysOf(opened))
        assertContentEquals(seed, secrets.signingSeed)
        assertContentEquals(sealingSecret, secrets.sealingSecret)
        assertNull(primitives.open(device, Labels.PERSON_KEYS, case.string("otherContext").hexToByteArray(), sealed))
    }

    private fun bundlePart(hex: String): SessionMessage.BundlePart {
        val read = SessionMessages.read(MessageBytes(SessionTypes.BUNDLE, hex.hexToByteArray()), naming)
        return assertIs<SessionMessage.BundlePart>(assertIs<SessionRead.Ok>(read).message)
    }

    private fun message(case: JsonObject) =
        MessageBytes(case.getValue("type").jsonPrimitive.int, case.string("hex").hexToByteArray())

    private fun counted(length: Int): ByteArray = ByteArray(length) { ((31 * it + 7) % 256).toByte() }

    private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content
}
