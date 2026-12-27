package com.artemchep.keyguard.provider.bitwarden.crypto

import com.artemchep.keyguard.common.exception.DecodeException
import com.artemchep.keyguard.common.service.crypto.CipherEncryptor
import com.artemchep.keyguard.common.service.crypto.SymmetricCryptoKey2
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.crypto.NativeCipherEncryptor
import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.nativecrypto.NativeBitwardenContentFormat
import com.artemchep.keyguard.nativecrypto.NativeCrypto
import com.artemchep.keyguard.provider.bitwarden.api.generateSecrets
import com.artemchep.keyguard.provider.bitwarden.model.PreLogin
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class EncStringCodecTest {
    private val base64Service = Base64ServiceImpl()
    private val cryptoGenerator = NativeCryptoGenerator()
    private val cipherEncryptor = NativeCipherEncryptor(
        cryptoGenerator = cryptoGenerator,
        base64Service = base64Service,
    )
    private val codec = EncStringCodec(
        cipherEncryptor = cipherEncryptor,
        base64Service = base64Service,
    )

    private val xaesKey = base64Service.decode(BitwardenV2TestVectors.ACCOUNT_USER_KEY)
    private val otherXaesKey = BitwardenV2TestVectors.generatedXaesKey(seed = 2)
    private val xchachaKey = BitwardenV2TestVectors.generatedXChaChaKey(seed = 3)
    private val legacyKey = ByteArray(64) { (it * 3 + 1).toByte() }

    private fun encrypt(key: ByteArray) = FieldEncryptor(codec, BitwardenSymmetricKey.of(key))

    private fun decrypt(key: ByteArray) = FieldDecryptor(codec, BitwardenSymmetricKey.of(key))

    /** What the [sealed] value says it holds. The codec itself checks that only for a key. */
    private fun contentFormatOf(sealed: String): NativeBitwardenContentFormat = NativeCrypto.bitwarden
        .openEncString(
            key = xaesKey,
            coseEncrypt0 = base64Service.decode(sealed.removePrefix("7.")),
        )
        .contentFormat

    @Test
    fun `a v2 user key encrypts as type 7 and a 64-byte one as type 2`() {
        val sealed = encrypt(xaesKey).transformString("héllo")
        assertTrue(sealed.startsWith("7."))
        assertFalse("|" in sealed)
        assertEquals(NativeBitwardenContentFormat.UTF8, contentFormatOf(sealed))
        assertEquals("héllo", decrypt(xaesKey).transformString(sealed))

        val encrypted = encrypt(legacyKey).transformString("héllo")
        assertTrue(encrypted.startsWith("2."))
        assertEquals("héllo", decrypt(legacyKey).transformString(encrypted))
    }

    @Test
    fun `every encryption of the same text differs`() {
        val v2 = encrypt(xaesKey)
        assertFalse(v2.transformString("text") == v2.transformString("text"))
    }

    @Test
    fun `a wrapped key keeps its encoded form`() {
        listOf(
            // A cipher key, and the key of another kind that a v2 key may wrap.
            legacyKey,
            xchachaKey,
        ).forEach { key ->
            val keyBase64 = base64Service.encodeToString(key)
            val wrapped = encrypt(xaesKey).transformKey(keyBase64)
            assertTrue(wrapped.startsWith("7."))
            assertEquals(keyBase64, decrypt(xaesKey).transformKey(wrapped))
        }

        // A 64-byte key wraps a COSE key as type 2 over its padded form.
        val wrapped = encrypt(legacyKey).transformKey(BitwardenV2TestVectors.ACCOUNT_USER_KEY)
        assertTrue(wrapped.startsWith("2."))
        assertEquals(BitwardenV2TestVectors.ACCOUNT_USER_KEY, decrypt(legacyKey).transformKey(wrapped))
    }

    @Test
    fun `binary data keeps its content format`() {
        val seedBase64 = base64Service.encodeToString(ByteArray(16) { 7 })
        val sealed = encrypt(xaesKey).transformBase64(seedBase64)
        assertEquals(NativeBitwardenContentFormat.OCTET_STREAM, contentFormatOf(sealed))
        assertEquals(seedBase64, decrypt(xaesKey).transformBase64(sealed))
        assertContentEquals(
            ByteArray(16) { 7 },
            codec.open(sealed, BitwardenSymmetricKey.of(xaesKey), NativeBitwardenContentFormat.OCTET_STREAM),
        )
    }

    @Test
    fun `only a key must have been sealed as one`() {
        val v2 = encrypt(xaesKey)
        val name = v2.transformString("name")
        val key = v2.transformKey(base64Service.encodeToString(legacyKey))
        val seed = v2.transformBase64(base64Service.encodeToString(ByteArray(64)))

        val decrypt = decrypt(xaesKey)
        assertFailsWith<DecodeException> { decrypt.transformKey(name) }
        // 64 bytes of data are not a key unless they were sealed as one.
        assertFailsWith<DecodeException> { decrypt.transformKey(seed) }
        // Any other value opens as its bytes.
        assertEquals(base64Service.encodeToString(legacyKey), decrypt.transformBase64(key))
        assertEquals("name", decrypt.transformBase64(name).let(base64Service::decode).decodeToString())
    }

    @Test
    fun `a type 7 value fails to decode with another key`() {
        val sealed = encrypt(xaesKey).transformString("text")
        assertFailsWith<DecodeException> { decrypt(otherXaesKey).transformString(sealed) }
        assertFailsWith<DecodeException> { decrypt(legacyKey).transformString(sealed) }
        assertFailsWith<DecodeException> { decrypt(xaesKey).transformString("7.text") }
    }

    @Test
    fun `the account unwraps from its master password`() {
        val secrets = generateSecrets(
            cryptoGenerator = cryptoGenerator,
            password = BitwardenV2TestVectors.ACCOUNT_PASSWORD,
            hashConfig = PreLogin.Hash.Argon2id(
                iterationsCount = BitwardenV2TestVectors.ACCOUNT_KDF_ITERATIONS,
                memoryMb = BitwardenV2TestVectors.ACCOUNT_KDF_MEMORY_MIB,
                parallelism = BitwardenV2TestVectors.ACCOUNT_KDF_PARALLELISM,
            ),
            salt = BitwardenV2TestVectors.ACCOUNT_EMAIL,
        )
        val masterKey = secrets.encryptionKey + secrets.macKey
        // The master key wraps the user key as type 2, also for a v2 account.
        val unwrapped = cipherEncryptor.decode2(
            cipher = BitwardenV2TestVectors.ACCOUNT_PROTECTED_USER_KEY,
            symmetricCryptoKey = SymmetricCryptoKey2(masterKey),
        )
        assertEquals(CipherEncryptor.Type.AesCbc256_HmacSha256_B64, unwrapped.type)
        assertContentEquals(
            base64Service.decode(BitwardenV2TestVectors.ACCOUNT_USER_KEY),
            unwrapped.data,
        )

        // Another password does not.
        val other = generateSecrets(
            cryptoGenerator = cryptoGenerator,
            password = BitwardenV2TestVectors.ACCOUNT_PASSWORD + "!",
            hashConfig = PreLogin.Hash.Argon2id(
                iterationsCount = BitwardenV2TestVectors.ACCOUNT_KDF_ITERATIONS,
                memoryMb = BitwardenV2TestVectors.ACCOUNT_KDF_MEMORY_MIB,
                parallelism = BitwardenV2TestVectors.ACCOUNT_KDF_PARALLELISM,
            ),
            salt = BitwardenV2TestVectors.ACCOUNT_EMAIL,
        )
        assertFailsWith<DecodeException> {
            cipherEncryptor.decode2(
                cipher = BitwardenV2TestVectors.ACCOUNT_PROTECTED_USER_KEY,
                symmetricCryptoKey = SymmetricCryptoKey2(other.encryptionKey + other.macKey),
            )
        }
    }

    @Test
    fun `the folder name decrypts to its text`() {
        assertEquals(
            "Fixture folder",
            decrypt(xaesKey).transformString(BitwardenV2TestVectors.FOLDER_NAME_ENC_STRING),
        )
        assertFailsWith<DecodeException> {
            decrypt(otherXaesKey).transformString(BitwardenV2TestVectors.FOLDER_NAME_ENC_STRING)
        }
    }

    @Test
    fun `the account keys open under the user key`() {
        val userKeyBytes = base64Service.decode(BitwardenV2TestVectors.ACCOUNT_USER_KEY)
        val unwrappedUserKey = BitwardenSymmetricKey.of(userKeyBytes)
        assertIs<BitwardenSymmetricKey.Cose>(unwrappedUserKey)
        val privateKey = codec.open(
            cipherText = BitwardenV2TestVectors.ACCOUNT_PRIVATE_KEY_ENC_STRING,
            key = unwrappedUserKey,
            contentFormat = NativeBitwardenContentFormat.PKCS8_PRIVATE_KEY,
        )
        // A PKCS#8 private key is a DER sequence.
        assertEquals(0x30.toByte(), privateKey.first())
        // A private key is not a symmetric key.
        assertFailsWith<DecodeException> {
            codec.open(
                cipherText = BitwardenV2TestVectors.ACCOUNT_PRIVATE_KEY_ENC_STRING,
                key = unwrappedUserKey,
                contentFormat = NativeBitwardenContentFormat.SYMMETRIC_KEY,
            )
        }
        assertTrue(FieldEncryptor(codec, unwrappedUserKey).transformString("text").startsWith("7."))
    }

    @Test
    fun `the shared cipher encryptor does not read or write type 7`() {
        val key = SymmetricCryptoKey2(xaesKey)
        val sealed = encrypt(xaesKey).transformString("text")
        assertFailsWith<DecodeException> { cipherEncryptor.decode2(sealed, key) }
        // A v2 key does not encrypt as type 2 either.
        assertFailsWith<IllegalArgumentException> {
            cipherEncryptor.encode2(CipherEncryptor.Type.AesCbc256_HmacSha256_B64, ByteArray(1), key)
        }
    }

    @Test
    fun `tells a user key from other keys`() {
        assertTrue(BitwardenSymmetricKey.isUserKey(legacyKey))
        assertTrue(BitwardenSymmetricKey.isUserKey(xaesKey))
        assertFalse(BitwardenSymmetricKey.isUserKey(xchachaKey))
        assertFalse(BitwardenSymmetricKey.isUserKey(ByteArray(32)))
        assertFalse(BitwardenSymmetricKey.isUserKey(ByteArray(70) { 1 }))
        assertFalse(BitwardenSymmetricKey.isUserKey(ByteArray(0)))

        assertIs<BitwardenSymmetricKey.Cose>(BitwardenSymmetricKey.of(xaesKey))
        assertIs<BitwardenSymmetricKey.Legacy>(BitwardenSymmetricKey.of(legacyKey))
        assertContentEquals(xaesKey, BitwardenSymmetricKey.of(xaesKey).encoded)
    }
}
