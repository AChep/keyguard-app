package com.artemchep.keyguard.common.service.imports

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpPrivateKey
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpPublicKey
import com.artemchep.keyguard.common.service.crypto.GpgTestKeyFixtures
import com.artemchep.keyguard.common.service.crypto.publicKeyArmoredOf
import com.artemchep.keyguard.util.webauthn.PasskeyBase64
import com.artemchep.keyguard.util.webauthn.crypto.NativePasskeyCrypto
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyKeyInspectionResult
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyPublicKey
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest

private const val OTP_URI = "otpauth://totp/Example:alice?secret=MFRGGZDFMZTWQ2LK&issuer=Example"

/**
 * The CBOR passkeys of Android Password Store and Passless, imported from
 * stores built with Keyguard's own OpenPGP. `PassEntryCborPasskeyTest`
 * checks how they are read.
 */
class PassImporterCborPasskeyTest {
    private val service = importTestService()

    private val privateKey = GpgOpenPgpPrivateKey(GpgTestKeyFixtures.CV25519)
    private val publicKey = GpgOpenPgpPublicKey(publicKeyArmoredOf(GpgTestKeyFixtures.CV25519))

    private val apsName = "example.com/$CBOR_CREDENTIAL_ID_HEX.gpg"
    private val passlessName = "fido2/example.com/$CBOR_CREDENTIAL_ID_HEX.gpg"

    @Test
    fun `an android password store es256 passkey imports onto a login`() = runTest {
        val plan = parsePlan(apsName to text(apsPasskeyLine(), OTP_URI))
        plan.assertVaultStorable()
        assertTrue(plan.skips.isEmpty, "${plan.skips}")
        assertEquals(listOf("example.com"), plan.folderPaths())

        val request = plan.items.single().request
        assertEquals(DSecret.Type.Login, request.type)
        assertEquals("alice", request.title)
        assertEquals("alice", request.login.username)
        assertNull(request.login.password)
        assertEquals(OTP_URI, request.login.totp)
        assertEquals(listOf("https://example.com"), request.uris.map { it.uri })
        assertNull(request.note)

        val passkey = request.fido2Credentials.single()
        // A 32-byte id is stored as base64url.
        assertEquals(CBOR_CREDENTIAL_ID.toBase64Url(), passkey.credentialId)
        assertEquals("example.com", passkey.rpId)
        assertEquals("Example", passkey.rpName)
        assertEquals(0, passkey.counter)
        assertEquals(CBOR_USER_HANDLE.toBase64Url(), passkey.userHandle)
        assertEquals("alice", passkey.userName)
        assertEquals("Alice", passkey.userDisplayName)
        assertTrue(passkey.discoverable)
        assertEquals(Instant.fromEpochSeconds(CBOR_CREATED), passkey.creationDate)
        assertEquals("ECDSA", passkey.keyAlgorithm)
        assertEquals("P-256", passkey.keyCurve)
        assertNull(passkey.prfSecret)
        // The key is stored with the public key derived from the scalar.
        val material = inspect(passkey.keyValue)
        assertContentEquals(PASSKEY_P256_X, material.x)
        assertContentEquals(PASSKEY_P256_Y, material.y)
    }

    @Test
    fun `a passless es256 passkey imports with its counter flags and prf seed`() = runTest {
        val plan = parsePlan(passlessName to cborOf(passlessPasskeyMap("discoverable" to false)))
        plan.assertVaultStorable()
        assertTrue(plan.skips.isEmpty, "${plan.skips}")
        assertEquals(listOf("fido2", "fido2/example.com"), plan.folderPaths())

        val request = plan.items.single().request
        assertEquals("alice", request.title)
        assertEquals("alice", request.login.username)
        assertEquals(listOf("https://example.com"), request.uris.map { it.uri })

        val passkey = request.fido2Credentials.single()
        assertNull(passkey.rpName)
        assertEquals(42, passkey.counter)
        assertFalse(passkey.discoverable)
        assertEquals(CBOR_CRED_RANDOM.toBase64Url(), passkey.prfSecret)
        assertNull(passkey.prfSecretWithoutUv)
        assertContentEquals(PASSKEY_P256_X, inspect(passkey.keyValue).x)
    }

    @Test
    fun `a passkey without a user handle is never discoverable`() = runTest {
        val user = mapOf("id" to emptyList<Int>(), "name" to "alice")
        val plan = parsePlan(passlessName to cborOf(passlessPasskeyMap("user" to user)))

        val passkey = plan.items.single().request.fido2Credentials.single()
        assertNull(passkey.userHandle)
        assertFalse(passkey.discoverable)
    }

    @Test
    fun `a short scalar is left padded into a working key`() = runTest {
        val plan = parsePlan(apsName to text(apsPasskeyLine("private_key" to listOf(1))))

        val passkey = plan.items.single().request.fido2Credentials.single()
        assertContentEquals(P256_GENERATOR_X, inspect(passkey.keyValue).x)
    }

    @Test
    fun `a passless passkey keyguard cannot use is a passkey skip`() = runTest {
        val plan = parsePlan(
            passlessName to cborOf(passlessPasskeyMap("key_provider" to "tpm-v1".encodeToByteArray().cborUints())),
            "fido2/example.org/$CBOR_CREDENTIAL_ID_HEX.gpg" to cborOf(passlessPasskeyMap("alg" to -8)),
        )

        assertTrue(plan.items.isEmpty())
        assertTrue(plan.folderPaths().isEmpty())
        assertEquals(importSkips(ImportSkipReason.Passkey to 2), plan.skips)
        assertEquals(
            mapOf(
                "fido2/example.com/$CBOR_CREDENTIAL_ID_HEX" to 1,
                "fido2/example.org/$CBOR_CREDENTIAL_ID_HEX" to 1,
            ),
            plan.skips.titlesOf(ImportSkipReason.Passkey),
        )
    }

    @Test
    fun `a scalar that is no p-256 key is refused by the key check`() = runTest {
        val plan = parsePlan(
            apsName to text(apsPasskeyLine("private_key" to ByteArray(32).cborUints())),
            "example.com/order.gpg" to text(apsPasskeyLine("private_key" to P256_ORDER.cborUints())),
        )

        assertTrue(plan.items.isEmpty())
        assertEquals(importSkips(ImportSkipReason.Passkey to 2), plan.skips)
    }

    @Test
    fun `binary files that are no passkey stay files`() = runTest {
        val plan = parsePlan(
            "files/raw.gpg" to byteArrayOf(0x00, 0x01, 0x02),
            "files/map.gpg" to cborOf(mapOf("id" to CBOR_CREDENTIAL_ID, "alg" to -7)),
            "files/broken.gpg" to cborOf(passlessPasskeyMap()).let { it.copyOf(it.size - 1) },
        )

        assertTrue(plan.items.isEmpty())
        assertEquals(importSkips(ImportSkipReason.Attachment to 3), plan.skips)
    }

    private suspend fun parsePlan(
        vararg entries: Pair<String, ByteArray>,
    ): ImportPlan {
        val encrypted = entries
            .map { (name, bytes) -> name to encryptPassEntry(bytes, listOf(publicKey)) }
            .toTypedArray()
        val result = service.parse(
            format = ImportFormatId.Pass,
            input = BytesImportInput(zipPassStore(*encrypted)),
            gpgPrivateKeys = listOf(privateKey),
            now = IMPORT_TEST_NOW,
        )
        return assertIs<ImportResult.Success>(result, "$result").plan
    }

    private fun text(
        vararg lines: String,
    ): ByteArray = lines.joinToString(separator = "\n", postfix = "\n").encodeToByteArray()

    private fun inspect(
        keyValue: String,
    ): PasskeyPublicKey.EcP256 {
        val pkcs8 = PasskeyBase64.decodeStoredKeyOrNull(keyValue)!!
        val material = assertIs<PasskeyKeyInspectionResult.Success>(NativePasskeyCrypto.inspect(pkcs8))
            .keyMaterial
        return assertIs<PasskeyPublicKey.EcP256>(material.publicKey)
    }
}
