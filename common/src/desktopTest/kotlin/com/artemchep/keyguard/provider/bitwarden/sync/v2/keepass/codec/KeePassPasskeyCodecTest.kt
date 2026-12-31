package com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.codec

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import com.artemchep.keyguard.common.service.credentialexchange.passkeyPkcs8
import com.artemchep.keyguard.common.service.passkey.testAuthenticator
import com.artemchep.keyguard.common.service.passkey.toWebAuthnCredential
import com.artemchep.keyguard.common.util.useAndClear
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.ED25519_PKCS8
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.ED25519_PKCS8_WITH_PUBLIC_KEY
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.createTestCipherCodec
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.keePassXcPasskeyFields
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.pem
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.testBase64Service
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.testBitwardenCipher
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.testPasskey
import com.artemchep.keyguard.util.webauthn.PasskeyBase64
import com.artemchep.keyguard.util.webauthn.WebAuthnAllowedCredentialDescriptors
import com.artemchep.keyguard.util.webauthn.WebAuthnAssertionHashRequest
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyKeyProfile
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid

@Suppress("TooManyFunctions")
class KeePassPasskeyCodecTest {
    private val codec = KeePassPasskeyCodec(testBase64Service)

    @Test
    fun `a passkey of every algorithm another app wrote signs in`() {
        val authenticator = testAuthenticator()
        PasskeyKeyProfile.entries.forEach { profile ->
            val credential = decode(keePassXcEntry(keyValue = KEYS.getValue(profile))).single()
            assertEquals(profile, PasskeyKeyProfile.fromStored(credential.keyAlgorithm, credential.keyCurve))

            val assertion = authenticator.getAssertion(
                request = WebAuthnAssertionHashRequest(
                    rpId = "example.com",
                    clientDataHash = ByteArray(32),
                    userVerification = null,
                    allowedCredentials = WebAuthnAllowedCredentialDescriptors.NONE,
                ),
                credential = credential.toDomain().toWebAuthnCredential(),
                userVerified = true,
            )
            assertTrue(assertion.signature.isNotEmpty(), profile.name)
        }
    }

    @Test
    fun `a passkey of every algorithm crosses the KPEX fields`() {
        PasskeyKeyProfile.entries.forEach { profile ->
            val passkey = passkey(profile)
            val encoded = codec.encode(listOf(passkey), sourceData = null)
            assertEquals(1, encoded.encodedCount, profile.name)

            val entry = entry(encoded.writes)
            val scope = DecodeToCipherScope(entry)
            assertEquals(listOf(passkey), codec.decode(scope, entry, CREATION_DATE).credentials)
            assertTrue(scope.getAvailableFields().isEmpty(), profile.name)
        }
    }

    // KeePassXC loads an Ed25519 key only without its public key.
    @Test
    fun `encode writes the key in the form other apps read`() {
        val passkey = passkey(PasskeyKeyProfile.ED25519)
            .copy(keyValue = PasskeyBase64.encodeToString(ED25519_PKCS8_WITH_PUBLIC_KEY))
        val writes = codec.encode(listOf(passkey), sourceData = null).writes
        assertEquals(pem(ED25519_PKCS8), writes.content(PRIVATE_KEY_FIELD_KEY))
    }

    // Older versions took every key for a P-256 one.
    @Test
    fun `a passkey stored under the wrong algorithm stays in the KPEX fields`() {
        val stored = passkey().copy(keyValue = KEYS.getValue(PasskeyKeyProfile.ED25519))

        val encoded = codec.encode(listOf(stored), sourceData = null)
        assertEquals(1, encoded.encodedCount)

        assertEquals(listOf(passkey(PasskeyKeyProfile.ED25519)), decode(entry(encoded.writes)))
    }

    @Test
    fun `decode keeps a passkey with an unusable key as custom fields`() {
        listOf(UNSUPPORTED_KEY, MALFORMED_KEY).forEach { keyValue ->
            val entry = keePassXcEntry(keyValue = keyValue)
            val scope = DecodeToCipherScope(entry)

            val decoded = codec.decode(scope, entry, CREATION_DATE)
            assertTrue(decoded.credentials.isEmpty())
            assertTrue(decoded.bindings.isEmpty())
            assertEquals(entry.fields.keys, scope.getAvailableFields().keys)
        }
    }

    // Older versions offered these, so the vault may still hold them as passkeys.
    @Test
    fun `an unusable key returns to the KPEX fields it came from`() {
        val stored = passkey().copy(keyValue = UNSUPPORTED_KEY)
        val source = codec.encode(listOf(passkey()), sourceData = null).sourceData

        val encoded = codec.encode(listOf(stored), sourceData = source)
        assertEquals(1, encoded.encodedCount)
        assertEquals(pem(PasskeyBase64.decode(UNSUPPORTED_KEY)), encoded.writes.content(PRIVATE_KEY_FIELD_KEY))

        // Any other one takes the blob.
        assertEquals(0, codec.encode(listOf(stored), sourceData = null).encodedCount)
    }

    @Test
    fun `an edit and a new passkey leave the KPEX fields of an unusable passkey alone`() = runTest {
        val cipherCodec = createTestCipherCodec()
        val entry = keePassXcEntry(keyValue = UNSUPPORTED_KEY)
        val decoded = cipherCodec.decode(entry)
        val login = assertNotNull(decoded.login)
        assertTrue(login.fido2Credentials.isEmpty())

        val passkey = passkey(credentialId = "BwgJ")
        val edited = decoded.copy(
            name = "Edited",
            login = login.copy(fido2Credentials = listOf(passkey)),
        )
        val encoded = cipherCodec.encode(local = edited, remote = entry, existingBinaries = emptyMap()).entry
        entry.fields.forEach { (key, value) ->
            assertEquals(value.content, encoded.fields[key]?.content, key)
        }
        assertTrue(encoded.fields.keys.none { it.startsWith("KPEX_") && it !in entry.fields })
        assertEquals(listOf(passkey), cipherCodec.decode(encoded).login?.fido2Credentials)
    }

    // The next decode would give the leftover secret to the new passkey.
    @Test
    fun `a leftover KPEX field keeps a new passkey out of the KPEX fields`() {
        val leftover = BitwardenCipher.Field(
            name = PRF_FIELD_KEY,
            value = SECRET,
            type = BitwardenCipher.Field.Type.Hidden,
        )
        val passkey = passkey(prfSecret = null)
        assertEquals(0, codec.encode(listOf(passkey), sourceData = null, listOf(leftover)).encodedCount)

        // One that came from the KPEX fields stays there, next to a field decode could not read.
        val source = codec.encode(listOf(passkey), sourceData = null).sourceData
        val malformed = leftover.copy(value = "not base64url!")
        assertEquals(1, codec.encode(listOf(passkey), source, listOf(malformed)).encodedCount)
    }

    @Test
    fun `encode writes the PRF secret as a concealed KeePassXC field`() {
        val writes = codec.encode(listOf(passkey()), sourceData = null).writes

        val value = assertNotNull(writes.firstOrNull { it.key == PRF_FIELD_KEY }?.value)
        assertEquals(SECRET, value.content)
        assertTrue(value is EntryValue.Encrypted)
    }

    @Test
    fun `encode writes a standard base64 secret as base64url`() {
        val writes = codec.encode(listOf(passkey(prfSecret = "+/+/")), sourceData = null).writes

        assertEquals("-_-_", writes.content(PRF_FIELD_KEY))
    }

    @Test
    fun `encode writes a passkey without a PRF secret`() {
        val encoded = codec.encode(listOf(passkey(prfSecret = null)), sourceData = null)

        // Only the field of the secret is missing, not the passkey.
        assertEquals(1, encoded.encodedCount)
        assertEquals(
            setOf(
                "KPEX_PASSKEY_USERNAME",
                CREDENTIAL_ID_FIELD_KEY,
                PRIVATE_KEY_FIELD_KEY,
                "KPEX_PASSKEY_RELYING_PARTY",
                "KPEX_PASSKEY_USER_HANDLE",
                "KPEX_PASSKEY_FLAG_BE",
                "KPEX_PASSKEY_FLAG_BS",
            ),
            encoded.writes.map { it.key }.toSet(),
        )
    }

    @Test
    fun `decode reads the PRF secret of a KeePassXC passkey`() {
        assertEquals(listOf(SECRET), decode(keePassXcEntry(prfSecret = SECRET)).map { it.prfSecret })
    }

    @Test
    fun `decode keeps a malformed PRF secret as a custom field`() {
        val entry = keePassXcEntry(prfSecret = "not base64url!")
        val scope = DecodeToCipherScope(entry)

        val decoded = codec.decode(scope, entry, CREATION_DATE)
        assertEquals(listOf(null), decoded.credentials.map { it.prfSecret })
        assertTrue(PRF_FIELD_KEY in scope.getAvailableFields().keys)
    }

    // KeePassXC uses the field as is, and the site knows the ID by its bytes.
    @Test
    fun `a UUID credential ID crosses the KPEX fields as the base64url of its bytes`() {
        val writes = codec.encode(listOf(passkey(credentialId = UUID_CREDENTIAL_ID)), sourceData = null).writes
        assertEquals(UUID_CREDENTIAL_ID_BASE64URL, writes.content(CREDENTIAL_ID_FIELD_KEY))

        // Keyguard keeps the UUID form, and reads the one that older versions wrote.
        listOf(UUID_CREDENTIAL_ID_BASE64URL, UUID_CREDENTIAL_ID).forEach { credentialId ->
            val decoded = decode(keePassXcEntry(credentialId = credentialId))
            assertEquals(listOf(UUID_CREDENTIAL_ID), decoded.map { it.credentialId }, credentialId)
        }
    }

    @Test
    fun `the blob fallback preserves PRF secrets and passkeys sharing an ID across sites`() = runTest {
        val cipherCodec = createTestCipherCodec()
        val otherSite = passkey(PasskeyKeyProfile.EC_P384).copy(rpId = "example.org")
        val mlDsa = passkey(PasskeyKeyProfile.ML_DSA_65, credentialId = "BwgJ")
        val local = testBitwardenCipher(cipherId = "b0eebc99-9c0b-4ef8-bb6d-6bb9bd380a12").copy(
            type = BitwardenCipher.Type.Login,
            secureNote = null,
            login = BitwardenCipher.Login(
                uris = emptyList(),
                fido2Credentials = listOf(
                    passkey(),
                    passkey(credentialId = "BAUG", prfSecret = "c2Vjb25k"),
                    mlDsa,
                    otherSite,
                ),
            ),
        )

        val encoded = cipherCodec.encode(
            local = local,
            remote = null,
            existingBinaries = emptyMap(),
        )
        val decoded = cipherCodec.decode(encoded.entry)

        val credentials = assertNotNull(decoded.login).fido2Credentials
        assertEquals(listOf(SECRET, "c2Vjb25k", SECRET, SECRET), credentials.map { it.prfSecret })
        assertEquals(mlDsa, credentials[2])
        assertEquals(otherSite, credentials.last())
        assertTrue(encoded.entry.fields["FIDO2 Credentials Blob #1"] is EntryValue.Encrypted)
        assertTrue(decoded.fields.isEmpty())
    }

    @Test
    fun `a PRF secret without user verification takes the blob`() = runTest {
        val cipherCodec = createTestCipherCodec()
        val passkey = passkey(prfSecretWithoutUv = SECRET_WITHOUT_UV)
        val local = testBitwardenCipher(cipherId = "b0eebc99-9c0b-4ef8-bb6d-6bb9bd380a12").copy(
            type = BitwardenCipher.Type.Login,
            secureNote = null,
            login = BitwardenCipher.Login(
                uris = emptyList(),
                fido2Credentials = listOf(passkey),
            ),
        )
        // KPEX has no field for it, so the KPEX fields would lose it.
        assertTrue(codec.encode(listOf(passkey), sourceData = null).writes.isEmpty())

        val encoded = cipherCodec.encode(
            local = local,
            remote = null,
            existingBinaries = emptyMap(),
        )
        val decoded = cipherCodec.decode(encoded.entry)

        val credential = assertNotNull(decoded.login?.fido2Credentials?.singleOrNull())
        assertEquals(SECRET, credential.prfSecret)
        assertEquals(SECRET_WITHOUT_UV, credential.prfSecretWithoutUv)
    }

    private suspend fun KeePassCipherCodec.decode(entry: Entry) = decode(
        accountId = "account",
        folderId = null,
        cipherId = "b0eebc99-9c0b-4ef8-bb6d-6bb9bd380a12",
        remote = entry,
        local = null,
        revisionDate = CREATION_DATE,
        binaries = emptyMap(),
    )

    private fun decode(entry: Entry) = codec.decode(DecodeToCipherScope(entry), entry, CREATION_DATE).credentials

    private fun List<KeePassFieldWrite>.content(key: String) = firstOrNull { it.key == key }?.value?.content

    private fun entry(writes: List<KeePassFieldWrite>) = Entry(
        uuid = Uuid.parse("00000000-0000-0000-0000-000000000001"),
        fields = EntryFields(writes.associate { it.key to it.value }),
    )

    private fun keePassXcEntry(
        prfSecret: String = SECRET,
        credentialId: String = "AQID",
        keyValue: String = KEYS.getValue(PasskeyKeyProfile.EC_P256),
    ) = Entry(
        uuid = Uuid.parse("00000000-0000-0000-0000-000000000001"),
        fields = EntryFields(
            keePassXcPasskeyFields(PasskeyBase64.decode(keyValue)) + mapOf(
                CREDENTIAL_ID_FIELD_KEY to EntryValue.Encrypted(EncryptedValue.fromString(credentialId)),
                PRF_FIELD_KEY to EntryValue.Encrypted(EncryptedValue.fromString(prfSecret)),
            ),
        ),
    )

    private fun passkey(
        profile: PasskeyKeyProfile = PasskeyKeyProfile.EC_P256,
        credentialId: String = "AQID",
        prfSecret: String? = SECRET,
        prfSecretWithoutUv: String? = null,
    ) = testPasskey(profile, PasskeyBase64.decode(KEYS.getValue(profile))).copy(
        credentialId = credentialId,
        prfSecret = prfSecret,
        prfSecretWithoutUv = prfSecretWithoutUv,
    )

    private companion object {
        // Spelled out independently of the production constant: KeePassXC reads it.
        const val PRF_FIELD_KEY = "KPEX_PASSKEY_PRF"
        const val CREDENTIAL_ID_FIELD_KEY = "KPEX_PASSKEY_CREDENTIAL_ID"
        const val PRIVATE_KEY_FIELD_KEY = "KPEX_PASSKEY_PRIVATE_KEY_PEM"

        const val UUID_CREDENTIAL_ID = "123e4567-e89b-12d3-a456-426614174000"
        const val UUID_CREDENTIAL_ID_BASE64URL = "Ej5FZ-ibEtOkVkJmFBdAAA"

        const val SECRET = "Q34GXnI6mLLwjznYuvfFPss8NjxeUQS9qvXVyi4CgVQ"
        const val SECRET_WITHOUT_UV = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8"

        val KEYS: Map<PasskeyKeyProfile, String> = PasskeyKeyProfile.entries.associateWith { profile ->
            passkeyPkcs8(profile).useAndClear(PasskeyBase64::encodeToString)
        }

        /** An X25519 key, which can't sign. */
        val UNSUPPORTED_KEY = PasskeyBase64.encodeToString(
            "302e020100300506032b656e04220420".hexToByteArray() + ByteArray(32) { 1 },
        )
        const val MALFORMED_KEY = "AQID"

        val CREATION_DATE = Instant.parse("2024-01-01T00:00:00Z")
    }
}
