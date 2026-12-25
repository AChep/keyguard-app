package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.nativecrypto.NativeCrypto
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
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
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Post-quantum vectors (`pq` in `reference/format/vectors.json`): a
 * person's, a device's and the kit's ML-DSA-65 key, made of their seed by the native library,
 * must be the script's, whose key generation is written out from FIPS 204 and matches OpenSSL;
 * the kit's commitment covers both of its keys; and statements the script signed with `PSign`,
 * a `deviceAdd`'s `deviceSig` by the device's two keys among them, their ML-DSA-65 halves by
 * OpenSSL, must check under the native library's AWS-LC.
 */
class PqVectorsTest {
    private val vectors: JsonObject = run {
        val directory = System.getProperty("keyguard.nativeAccount.vectors")
            ?: fail("The system property keyguard.nativeAccount.vectors, the vectors' directory, is not set.")
        val file = File(directory, "vectors.json")
        if (!file.isFile) fail("The format's vectors are missing: ${file.absolutePath}")
        Json.parseToJsonElement(file.readText()).jsonObject
    }
    private val pq = vectors.getValue("pq").jsonObject
    private val primitives = Primitives(NativeCryptoAdapter)
    private val statements = Statements(primitives)
    private val signatures = Signatures(primitives)

    @Test
    fun `account format matches the native ML-DSA-65 sizes`() {
        val algorithm = NativeCrypto.primitives.mlDsa65
        assertEquals(PQ_SIGN_KEY_SIZE, algorithm.publicKeyBytes)
        assertEquals(PQ_SIGNATURE_SIZE, algorithm.signatureBytes)
    }

    @Test
    fun `a signing seed gives the script's ML-DSA-65 key`() {
        val keys = pq.getValue("mldsa65Keys").jsonArray.map { it.jsonObject }
        keys.forEach { case ->
            val name = case.string("name")
            val xi = case.bytes("xi")
            val publicKey = NativeCryptoAdapter.mlDsaPublicKey(xi)
            assertContentEquals(case.bytes("publicKey"), publicKey, name)
            assertEquals(PQ_SIGN_KEY_SIZE, publicKey.size, name)
            assertEquals(case.string("publicKeySha256"), sha256(publicKey).toHexString(), name)
            val seed = case["signingSeed"]?.jsonPrimitive?.content?.hexToByteArray() ?: return@forEach
            assertContentEquals(xi, primitives.kdf(seed, Labels.PERSON_SIGN_MLDSA, byteArrayOf(), xi.size), name)
            assertEquals(PublicBytes(case.bytes("publicKey")), pqSignKeyOf(primitives, seed), name)
            assertEquals(PublicBytes(case.bytes("signKey")), PublicBytes(NativeCryptoAdapter.ed25519PublicKey(seed)))
        }
        println("vectors: ${keys.size} ML-DSA-65 keys")
    }

    @Test
    fun `a device's signing seed gives its own ML-DSA-65 key, not the one a person's seed would`() {
        val keys = pq.getValue("deviceKeys").jsonArray.map { it.jsonObject }
        keys.forEach { case ->
            val name = case.string("name")
            val seed = case.bytes("signingSeed")
            val xi = case.bytes("xi")
            assertContentEquals(xi, primitives.kdf(seed, Labels.DEVICE_SIGN_MLDSA, byteArrayOf(), xi.size), name)
            val publicKey = devicePqSignKeyOf(primitives, seed)
            assertEquals(PublicBytes(case.bytes("publicKey")), publicKey, name)
            assertEquals(case.string("publicKeySha256"), sha256(publicKey.toByteArray()).toHexString(), name)
            assertEquals(PublicBytes(case.bytes("signKey")), PublicBytes(NativeCryptoAdapter.ed25519PublicKey(seed)))
            // The person's label makes another xi of the same seed, and so another key.
            val personXi = case.bytes("personXi")
            assertContentEquals(personXi, primitives.kdf(seed, Labels.PERSON_SIGN_MLDSA, byteArrayOf(), xi.size), name)
            assertFalse(personXi.contentEquals(xi), name)
            assertNotEquals(pqSignKeyOf(primitives, seed), publicKey, name)
        }
        println("vectors: ${keys.size} devices' ML-DSA-65 keys")
    }

    @Test
    fun `the kit's two keys come from its code, and kit commits to both`() {
        val kits = pq.getValue("kits").jsonArray.map { it.jsonObject }
        val kit = RecoveryKit(primitives)
        kits.forEach { case ->
            val name = case.string("name")
            val code = case.bytes("code")
            assertEquals(case.string("paper"), kit.paper(code).concatToString(), name)
            assertContentEquals(code, kit.codeOf(case.string("paper").toCharArray()), name)
            val seed = kit.signingSeed(code)
            assertContentEquals(case.bytes("signingSeed"), seed, name)
            assertContentEquals(case.bytes("signKey"), NativeCryptoAdapter.ed25519PublicKey(seed), name)
            val xi = kit.pqSeed(code)
            assertContentEquals(case.bytes("xi"), xi, name)
            assertContentEquals(case.bytes("pqSignKey"), NativeCryptoAdapter.mlDsaPublicKey(xi), name)
            assertEquals(PublicBytes(case.bytes("kit")), kit.commitment(code), name)
            // The commitment must also cover the post-quantum signing key.
            val edOnly = PublicBytes(primitives.hash(Labels.KIT_KEY, case.bytes("signKey")))
            assertNotEquals(edOnly, kit.commitment(code), name)
        }
        println("vectors: ${kits.size} kits")
    }

    @Test
    fun `a genesis and a personAdd signed with PSign read, check and are written back`() {
        val case = pq.getValue("statements").jsonObject
        val accepted = case.getValue("accepted").jsonArray.map { it.jsonObject }
        val genesis = statements.read(accepted[0].bytes("hex")).ok()
        val genesisFields = assertIs<GenesisFields>(genesis.fields.kind)
        assertEquals(accepted[0].string("id"), genesis.id.toString())
        assertTrue(signatures.checkGenesis(genesis).person)
        assertEquals(pqSignKeyOf(primitives, accepted[0].bytes("signingSeed")), genesisFields.pqSignKey)
        val written = statements.write(genesis.fields, key = { genesis.signature.toByteArray() })
        assertContentEquals(accepted[0].bytes("hex"), written)

        val personAdd = statements.read(accepted[1].bytes("hex")).ok()
        val personFields = assertIs<PersonAddFields>(personAdd.fields.kind)
        assertEquals(accepted[1].string("id"), personAdd.id.toString())
        assertTrue(signatures.checkStatement(personAdd, genesisFields.publicKey).person)
        assertEquals(pqSignKeyOf(primitives, accepted[1].bytes("personSeed")), personFields.pqSignKey)

        case.getValue("refused").jsonArray.map { it.jsonObject }.forEach { refused ->
            assertIs<Read.Malformed>(statements.read(refused.bytes("hex")), refused.string("name"))
        }
        case.getValue("unchecked").jsonArray.map { it.jsonObject }.forEach { unchecked ->
            val read = statements.read(unchecked.bytes("hex")).ok()
            assertFalse(signatures.checkGenesis(read).person, unchecked.string("name"))
        }

        // Each half of this one is valid alone, and its id is not the genesis's: only the ML-DSA-65
        // half, which covers the Ed25519 one, keeps it out.
        val replaced = case.getValue("replacedEd25519").jsonObject
        val copy = statements.read(replaced.bytes("hex")).ok()
        assertContentEquals(genesis.body, copy.body)
        assertEquals(replaced.string("id"), copy.id.toString())
        assertNotEquals(genesis.id, copy.id)
        val (own, other) = listOf(genesis, copy).map { it.signature.toByteArray() }
        val ed25519 = PublicBytes(other.copyOf(SIGNATURE_SIZE))
        assertTrue(primitives.verify(genesisFields.signKey, Labels.SIG_STATEMENT, copy.body, ed25519))
        assertContentEquals(
            own.copyOfRange(SIGNATURE_SIZE, own.size),
            other.copyOfRange(SIGNATURE_SIZE, other.size),
        )
        assertFalse(signatures.checkGenesis(copy).person)

        val check = case.getValue("seedCheck").jsonObject
        val held = assertIs<PersonAddFields>(statements.read(check.bytes("statement")).ok().fields.kind)
        assertEquals(held.pqSignKey, pqSignKeyOf(primitives, check.bytes("signingSeed")))
        assertNotEquals(held.pqSignKey, pqSignKeyOf(primitives, check.bytes("otherSeed")))
    }

    @Test
    fun `a deviceAdd whose deviceSig is PSign by the device's two keys reads, checks and is written back`() {
        val case = pq.getValue("deviceAdds").jsonObject
        val genesis = statements.read(case.bytes("genesis")).ok()
        assertEquals(case.string("acct"), genesis.id.toString())
        assertTrue(signatures.checkGenesis(genesis).person)
        val person = assertIs<GenesisFields>(genesis.fields.kind).publicKey

        val accepted = case.getValue("accepted").jsonArray.map { it.jsonObject }
        accepted.forEach { one ->
            val name = one.string("name")
            val bytes = one.bytes("hex")
            assertEquals("id/statement", one.string("idLabel"), name)
            val read = statements.read(bytes).ok()
            assertEquals(one.string("id"), read.id.toString(), name)
            assertEquals(tree(one.getValue("body")), (decodeCbor(read.body) as Decoded.Item).item, name)
            val fields = assertIs<DeviceAddFields>(read.fields.kind, name)
            val deviceSeed = one.bytes("deviceSeed")
            assertContentEquals(
                one.bytes("deviceXi"),
                primitives.kdf(deviceSeed, Labels.DEVICE_SIGN_MLDSA, byteArrayOf(), 32),
                name,
            )
            assertEquals(devicePqSignKeyOf(primitives, deviceSeed), fields.pqSignKey, name)
            assertEquals(PublicBytes(NativeCryptoAdapter.ed25519PublicKey(deviceSeed)), fields.signKey, name)
            val both = StatementSignatures(person = true, device = true)
            assertEquals(both, signatures.checkStatement(read, person), name)
            val given = one.getValue("signatures").jsonArray.map { it.jsonPrimitive.content.hexToByteArray() }
            val (deviceSig, sig) = given
            val written = statements.writeDeviceAdd(read.fields.common, fields, { deviceSig }, { sig })
            assertContentEquals(bytes, written, name)
            // This build's deviceSig, hedged, of the same body checks under the device's two keys.
            val device = deviceSigningKey(primitives, deviceSeed, NativeCryptoAdapter.signingKey(deviceSeed))
            val own = PublicBytes(statements.signDeviceAdd(read.body, device))
            assertEquals(PERSON_SIGNATURE_SIZE, own.size, name)
            assertTrue(primitives.verifyPerson(fields.publicKey, Labels.SIG_DEVICE_ADD, read.body, own), name)
            assertFalse(primitives.verifyPerson(person, Labels.SIG_DEVICE_ADD, read.body, own), name)
            // A person's key of the device's seed is not the device's.
            val asPerson = personSigningKey(primitives, deviceSeed, NativeCryptoAdapter.signingKey(deviceSeed))
            val wrong = PublicBytes(statements.signDeviceAdd(read.body, asPerson))
            assertFalse(primitives.verifyPerson(fields.publicKey, Labels.SIG_DEVICE_ADD, read.body, wrong), name)
        }
        case.getValue("refused").jsonArray.map { it.jsonObject }.forEach { refused ->
            assertIs<Read.Malformed>(statements.read(refused.bytes("hex")), refused.string("name"))
        }
        val unchecked = case.getValue("unchecked").jsonArray.map { it.jsonObject }
        unchecked.forEach { one ->
            val name = one.string("name")
            val read = statements.read(one.bytes("hex")).ok()
            val expected = StatementSignatures(
                person = one.getValue("person").jsonPrimitive.boolean,
                device = one.getValue("device").jsonPrimitive.boolean,
            )
            assertEquals(expected, signatures.checkStatement(read, person), name)
        }
        println("vectors: ${accepted.size} deviceAdds signed by both, ${unchecked.size} that do not check")
    }

    @Test
    fun `a PSign of this build checks under the person's keys and under no other`() {
        val accepted = pq.getValue("statements").jsonObject.getValue("accepted").jsonArray
        val seed = accepted[0].jsonObject.bytes("signingSeed")
        val key = personSigningKey(primitives, seed, NativeCryptoAdapter.signingKey(seed))
        val publicKey = PersonPublicKey(
            PublicBytes(NativeCryptoAdapter.ed25519PublicKey(seed)),
            pqSignKeyOf(primitives, seed),
        )
        val data = "a statement's body".encodeToByteArray()
        val signature = PublicBytes(primitives.signPerson(key, Labels.SIG_STATEMENT, data))
        assertEquals(PERSON_SIGNATURE_SIZE, signature.size)
        assertTrue(primitives.verifyPerson(publicKey, Labels.SIG_STATEMENT, data, signature))
        assertFalse(primitives.verifyPerson(publicKey, Labels.SIG_ENTRY, data, signature))
        // Hedged: a second signature's ML-DSA-65 half differs, and checks too.
        val again = PublicBytes(primitives.signPerson(key, Labels.SIG_STATEMENT, data))
        assertNotEquals(signature, again)
        assertTrue(primitives.verifyPerson(publicKey, Labels.SIG_STATEMENT, data, again))
        // An ML-DSA-65 half of a signature of another message does not check beside this Ed25519 one.
        val other = primitives.signPerson(key, Labels.SIG_STATEMENT, "another body".encodeToByteArray())
        val mixed = signature.toByteArray().copyOf(SIGNATURE_SIZE) + other.copyOfRange(SIGNATURE_SIZE, other.size)
        assertFalse(primitives.verifyPerson(publicKey, Labels.SIG_STATEMENT, data, PublicBytes(mixed)))
        val ed25519Only = PublicBytes(signature.toByteArray().copyOf(SIGNATURE_SIZE))
        assertFalse(primitives.verifyPerson(publicKey, Labels.SIG_STATEMENT, data, ed25519Only))
        // Under another person's ML-DSA-65 key, beside this person's Ed25519 one.
        val otherPq = PersonPublicKey(publicKey.signKey, pqSignKeyOf(primitives, ByteArray(32)))
        assertFalse(primitives.verifyPerson(otherPq, Labels.SIG_STATEMENT, data, signature))
    }
}

private fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content

private fun JsonObject.bytes(key: String): ByteArray = string(key).hexToByteArray()

private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
