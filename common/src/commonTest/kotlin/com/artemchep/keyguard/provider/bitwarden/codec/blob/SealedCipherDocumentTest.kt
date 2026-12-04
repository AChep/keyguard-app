package com.artemchep.keyguard.provider.bitwarden.codec.blob

import com.artemchep.keyguard.common.exception.DecodeException
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.crypto.NativeCipherEncryptor
import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.nativecrypto.NativeBitwardenContentFormat
import com.artemchep.keyguard.nativecrypto.NativeCryptoException
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenSymmetricKey
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenV2TestVectors
import com.artemchep.keyguard.provider.bitwarden.crypto.EncStringCodec
import com.artemchep.keyguard.provider.bitwarden.entity.CipherDataEntity
import com.artemchep.keyguard.provider.bitwarden.entity.CipherEntity
import com.artemchep.keyguard.provider.bitwarden.entity.SealedCipherDataEntity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

class SealedCipherDocumentTest {
    private val base64Service = Base64ServiceImpl()
    private val cryptoGenerator = NativeCryptoGenerator()
    private val json = Json {
        ignoreUnknownKeys = true
    }

    private val userKey = base64Service.decode(BitwardenV2TestVectors.ACCOUNT_USER_KEY)
    private val cipherKey = base64Service.decode(BitwardenV2TestVectors.SEALED_BLOB_CIPHER_KEY)

    private val codec = EncStringCodec(
        cipherEncryptor = NativeCipherEncryptor(
            cryptoGenerator = cryptoGenerator,
            base64Service = base64Service,
        ),
        base64Service = base64Service,
    )

    /** The key of an item with the cipher key [key], or the user key of one that has none. */
    private fun itemKey(
        key: ByteArray? = cipherKey,
    ) = BitwardenSymmetricKey.of(key ?: userKey)

    private fun parse(data: String): SealedCipherDataEntity = assertIs(
        json.decodeFromString<CipherEntity>(cipherJson(JsonPrimitive(data))).data,
    )

    private fun cipherJson(data: JsonElement): String = buildJsonObject {
        put("id", "cipher")
        put("revisionDate", "2024-01-01T00:00:00Z")
        put("type", 2)
        put("data", data)
    }.toString()

    private val metadata = BitwardenCipher(
        accountId = "account",
        cipherId = "cipher",
        revisionDate = Instant.parse("2024-01-01T00:00:00Z"),
        service = BitwardenService(),
        name = null,
        notes = null,
        favorite = false,
        reprompt = BitwardenCipher.RepromptType.None,
        type = BitwardenCipher.Type.Login,
    )

    private val document = CipherBlob.build(
        metadata.copy(
            name = "Sealed",
            notes = "notes",
            login = BitwardenCipher.Login(username = "user", uris = emptyList()),
        ),
    )

    @Test
    fun `opens the captured sealed item with its cipher key`() {
        val data = parse(BitwardenV2TestVectors.SEALED_BLOB)
        assertEquals(1, data.formatVersion)

        val cipher = CipherBlob.read(
            document = SealedCipherDocument.open(data, codec, itemKey()),
            cipher = metadata,
        )
        assertEquals("Fixture note", cipher.name)
        assertEquals("Fixture note body", cipher.notes)
        assertEquals(BitwardenCipher.Type.SecureNote, cipher.type)
    }

    @Test
    fun `seals a document that opens with the same key and no other`() {
        val data = SealedCipherDocument.seal(document, codec, itemKey())
        val entity = parse(data)
        assertEquals(
            document,
            SealedCipherDocument.open(entity, codec, itemKey()),
        )

        // Another cipher key, and the user key of an item that has no key of its own.
        assertFailsWith<DecodeException> {
            SealedCipherDocument.open(
                entity,
                codec,
                itemKey(key = ByteArray(64) { 1 }),
            )
        }
        assertFailsWith<DecodeException> {
            SealedCipherDocument.open(entity, codec, itemKey(key = null))
        }
    }

    @Test
    fun `writes the data of a sealed item`() {
        val data = SealedCipherDocument.seal(document, codec, itemKey())
        val obj = json.parseToJsonElement(data).jsonObject
        assertEquals(listOf("format_version", "wrapped_cek", "envelope"), obj.keys.toList())
        assertEquals(JsonPrimitive(1), obj["format_version"])
        // A 64-byte cipher key wraps the content key as a legacy value.
        assertTrue(obj.getValue("wrapped_cek").jsonPrimitive.content.startsWith("2."))
        // The envelope is one base64 value: a COSE_Encrypt0 is a CBOR array of three.
        val envelope = base64Service.decode(obj.getValue("envelope").jsonPrimitive.content)
        assertEquals(0x83.toByte(), envelope.first())

        // Every seal has a key and a nonce of its own.
        assertNotEquals(
            data,
            SealedCipherDocument.seal(document, codec, itemKey()),
        )
    }

    @Test
    fun `an item without a key is sealed with the user key`() {
        val data = SealedCipherDocument.seal(
            document,
            codec,
            itemKey(key = null),
        )
        val entity = parse(data)
        // The user key of an account of encryption v2 wraps as type 7.
        assertTrue(requireNotNull(entity.wrappedCek).startsWith("7."))
        assertEquals(
            document,
            SealedCipherDocument.open(entity, codec, itemKey(key = null)),
        )
    }

    @Test
    fun `does not open a tampered or foreign document`() {
        val entity = parse(SealedCipherDocument.seal(document, codec, itemKey()))
        val decrypt = itemKey()

        val envelope = base64Service.decode(requireNotNull(entity.envelope))
        envelope[envelope.lastIndex] = (envelope.last().toInt() xor 1).toByte()
        assertFailsWith<NativeCryptoException> {
            SealedCipherDocument.open(
                entity.copy(envelope = base64Service.encodeToString(envelope)),
                codec,
                decrypt,
            )
        }
        // The envelope of another item under the content key of this one.
        val other = parse(SealedCipherDocument.seal(document, codec, itemKey()))
        assertFailsWith<NativeCryptoException> {
            SealedCipherDocument.open(entity.copy(envelope = other.envelope), codec, decrypt)
        }
        // A wrapped key that is no key: the name of a legacy item.
        val name = codec.seal(
            plainText = "name".encodeToByteArray(),
            key = itemKey(key = null),
            contentFormat = NativeBitwardenContentFormat.UTF8,
        )
        assertFailsWith<DecodeException> {
            SealedCipherDocument.open(
                entity.copy(wrappedCek = name),
                codec,
                itemKey(key = null),
            )
        }
    }

    @Test
    fun `does not open a format it does not know or a document with missing parts`() {
        val entity = parse(SealedCipherDocument.seal(document, codec, itemKey()))
        val decrypt = itemKey()
        listOf(
            entity.copy(formatVersion = 2),
            entity.copy(formatVersion = null),
            entity.copy(wrappedCek = null),
            entity.copy(envelope = null),
        ).forEach { malformed ->
            assertFailsWith<IllegalArgumentException> {
                SealedCipherDocument.open(malformed, codec, decrypt)
            }
        }
    }

    @Test
    fun `tells a sealed document from the data of a legacy item`() {
        // The official server sends the data as a string, Vaultwarden as an object.
        val sealed = json.parseToJsonElement(BitwardenV2TestVectors.SEALED_BLOB).jsonObject
        listOf(
            cipherJson(JsonPrimitive(BitwardenV2TestVectors.SEALED_BLOB)),
            cipherJson(sealed),
        ).forEach { cipher ->
            val data = assertIs<SealedCipherDataEntity>(json.decodeFromString<CipherEntity>(cipher).data)
            assertEquals(1, data.formatVersion)
            assertEquals(sealed.getValue("wrapped_cek").jsonPrimitive.content, data.wrappedCek)
            assertEquals(sealed.getValue("envelope").jsonPrimitive.content, data.envelope)
        }

        val legacy = buildJsonObject {
            put("name", "2.name")
            put("notes", "2.notes")
        }
        listOf(
            cipherJson(JsonPrimitive(legacy.toString())),
            cipherJson(legacy),
        ).forEach { cipher ->
            val data = assertIs<CipherDataEntity>(json.decodeFromString<CipherEntity>(cipher).data)
            assertEquals("2.name", data.name)
        }
    }

    @Test
    fun `a document with a format version never reads as a legacy item`() {
        fun data(obj: JsonObject) = assertIs<SealedCipherDataEntity>(
            json.decodeFromString<CipherEntity>(cipherJson(obj)).data,
        )

        // A version of the future, with members of a legacy item next to it.
        val future = data(
            buildJsonObject {
                put("format_version", 2)
                put("name", "2.name")
            },
        )
        assertEquals(2, future.formatVersion)

        // A version that is no number, and parts that are no text.
        listOf(
            buildJsonObject { put("format_version", "1") },
            buildJsonObject { put("format_version", 1.5) },
            buildJsonObject {
                put("format_version", buildJsonObject { })
                put("wrapped_cek", 7)
                put("envelope", true)
            },
        ).forEach { obj ->
            val malformed = data(obj)
            assertNull(malformed.formatVersion)
            assertNull(malformed.wrappedCek)
            assertNull(malformed.envelope)
        }
    }
}
