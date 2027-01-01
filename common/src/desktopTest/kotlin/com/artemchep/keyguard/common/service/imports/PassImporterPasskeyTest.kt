package com.artemchep.keyguard.common.service.imports

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.credentialexchange.impl.mapKey
import com.artemchep.keyguard.common.service.credentialexchange.passkeyPkcs8
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpPrivateKey
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpPublicKey
import com.artemchep.keyguard.common.service.crypto.GpgTestKeyFixtures
import com.artemchep.keyguard.common.service.crypto.publicKeyArmoredOf
import com.artemchep.keyguard.common.util.useAndClear
import com.artemchep.keyguard.util.webauthn.PasskeyBase64
import com.artemchep.keyguard.util.webauthn.crypto.NativePasskeyCrypto
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyKeyInspectionResult
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyPublicKey
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyKeyProfile
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo
import org.bouncycastle.pqc.crypto.mldsa.MLDSAParameters
import org.bouncycastle.pqc.crypto.mldsa.MLDSAPrivateKeyParameters
import org.bouncycastle.pqc.crypto.util.PrivateKeyInfoFactory

/**
 * The passkeys of a pass store, as gopass keeps them, imported from stores
 * built with Keyguard's own OpenPGP. `PassEntryPasskeyTest` checks how the
 * lines are read.
 */
class PassImporterPasskeyTest {
    private val service = importTestService()

    private val privateKey = GpgOpenPgpPrivateKey(GpgTestKeyFixtures.CV25519)
    private val publicKey = GpgOpenPgpPublicKey(publicKeyArmoredOf(GpgTestKeyFixtures.CV25519))

    @Test
    fun `a gopass es256 passkey imports onto a login of its own`() = runTest {
        val plan = parsePlan(
            "passkeys/example.com/xavier.gpg" to entry("", gopassPasskeyLine("signCount" to JsonPrimitive(7))),
        )
        plan.assertVaultStorable()
        assertTrue(plan.skips.isEmpty, "${plan.skips}")
        assertEquals(listOf("passkeys", "passkeys/example.com"), plan.folderPaths())

        val request = plan.items.single().request
        assertEquals(DSecret.Type.Login, request.type)
        assertEquals("xavier", request.title)
        // The passkey names the account and the site; the path comes after.
        assertEquals("alice", request.login.username)
        assertNull(request.login.password)
        assertEquals(listOf("https://example.com"), request.uris.map { it.uri })
        assertNull(request.note)

        val passkey = request.fido2Credentials.single()
        // A 16-byte id is stored in the UUID form.
        assertEquals("00010203-0405-0607-0809-0a0b0c0d0e0f", passkey.credentialId)
        assertEquals("example.com", passkey.rpId)
        assertNull(passkey.rpName)
        assertEquals(7, passkey.counter)
        assertEquals(GOPASS_USER_HANDLE.toBase64Url(), passkey.userHandle)
        assertEquals("alice", passkey.userName)
        assertEquals("Alice", passkey.userDisplayName)
        assertTrue(passkey.discoverable)
        assertEquals(Instant.parse(GOPASS_CREATION_DATE), passkey.creationDate)
        assertEquals("ECDSA", passkey.keyAlgorithm)
        assertEquals("P-256", passkey.keyCurve)
        assertNull(passkey.prfSecret)

        val pkcs8 = PasskeyBase64.decodeStoredKeyOrNull(passkey.keyValue)!!
        val material = assertIs<PasskeyKeyInspectionResult.Success>(NativePasskeyCrypto.inspect(pkcs8))
            .keyMaterial
        val publicKey = assertIs<PasskeyPublicKey.EcP256>(material.publicKey)
        assertContentEquals(PASSKEY_P256_X, publicKey.x)
        assertContentEquals(PASSKEY_P256_Y, publicKey.y)
    }

    @Test
    fun `gopass accepts every supported key only when the declared algorithm agrees`() = runTest {
        for (profile in PasskeyKeyProfile.entries - PasskeyKeyProfile.EC_P256) {
            val key = JsonPrimitive(passkeyPkcs8(profile).useAndClear { it.toBase64Url() })
            val plan = parsePlan(
                "passkeys/example.com/alice.gpg" to entry(
                    "",
                    gopassPasskeyLine("coseAlg" to JsonPrimitive(profile.signatureAlgorithm.coseValue), "key" to key),
                    gopassPasskeyLine("coseAlg" to JsonPrimitive(-7), "key" to key, "credentialId" to id(1)),
                    gopassPasskeyLine("coseAlg" to null, "key" to key, "credentialId" to id(2)),
                ),
            )
            val imported = plan.items.single().request.fido2Credentials
            val actual = imported.map { PasskeyKeyProfile.fromStored(it.keyAlgorithm, it.keyCurve) }
            assertEquals(listOf(profile, profile), actual)
            // The one that declares ES256 is the one left out.
            assertEquals(
                listOf("00010203-0405-0607-0809-0a0b0c0d0e0f", id(2).content),
                imported.map { it.credentialId },
            )
            assertEquals(importSkips(ImportSkipReason.Passkey to 1), plan.skips)
        }
    }

    @Test
    fun `gopass import and CXF export normalize combined ML-DSA keys to the seed`() = runTest {
        for ((parameters, profile) in listOf(
            MLDSAParameters.ml_dsa_65 to PasskeyKeyProfile.ML_DSA_65,
            MLDSAParameters.ml_dsa_87 to PasskeyKeyProfile.ML_DSA_87,
        )) {
            val key = MLDSAPrivateKeyParameters(parameters, ByteArray(32) { it.toByte() })
            fun encode(format: Int) = PrivateKeyInfoFactory.createPrivateKeyInfo(key.getParametersWithFormat(format))
            val both = encode(MLDSAPrivateKeyParameters.BOTH)
            // With the optional public key, ML-DSA-87 is the largest key Keyguard accepts.
            val combined = PrivateKeyInfo(both.privateKeyAlgorithm, both.parsePrivateKey(), null, key.publicKey)
                .encoded.toBase64Url()
            val seedOnly = encode(MLDSAPrivateKeyParameters.SEED_ONLY).encoded
            val plan = parsePlan(
                "passkeys/example.com/alice.gpg" to entry(
                    "",
                    gopassPasskeyLine(
                        "coseAlg" to JsonPrimitive(profile.signatureAlgorithm.coseValue),
                        "key" to JsonPrimitive(combined),
                    ),
                ),
            )
            assertTrue(plan.skips.isEmpty)
            val stored = plan.items.single().request.fido2Credentials.single()
            assertEquals(profile.keyAlgorithm, stored.keyAlgorithm)
            assertContentEquals(seedOnly, PasskeyBase64.decodeStoredKeyOrNull(stored.keyValue))
            assertEquals(seedOnly.toBase64Url(), mapKey(combined, NativePasskeyCrypto, profile))
        }
    }

    @Test
    fun `a passkey without a creation date is dated at the import`() = runTest {
        val plan = parsePlan(
            "passkeys/example.com/xavier.gpg" to entry("", gopassPasskeyLine("creationDate" to null)),
        )

        val passkey = plan.items.single().request.fido2Credentials.single()
        assertEquals(IMPORT_TEST_NOW, passkey.creationDate)
    }

    @Test
    fun `a passkey keyguard cannot sign with is counted and the others import`() = runTest {
        val x25519 = JsonPrimitive(x25519Pkcs8().toBase64Url())
        val plan = parsePlan(
            "passkeys/example.com/xavier.gpg" to entry(
                "",
                gopassPasskeyLine(),
                gopassPasskeyLine("coseAlg" to JsonPrimitive(-8), "key" to x25519, "credentialId" to id(1)),
                // An algorithm gopass does not name is up to the key.
                gopassPasskeyLine("coseAlg" to null, "key" to x25519, "credentialId" to id(2)),
                gopassPasskeyLine("key" to JsonPrimitive("AAECAwQF"), "credentialId" to id(3)),
                gopassPasskeyLine(
                    "key" to JsonPrimitive(p256Pkcs8(d = ByteArray(32) { 1 }).toBase64Url()),
                    "credentialId" to id(4),
                ),
                gopassPasskeyLine("rpId" to JsonPrimitive(" "), "credentialId" to id(5)),
                gopassPasskeyLine("userHandle" to JsonPrimitive("%%%"), "credentialId" to id(6)),
                gopassPasskeyLine("coseAlg" to JsonPrimitive(-257), "credentialId" to id(7)),
            ),
        )

        val item = plan.items.single().request
        assertEquals(
            listOf("00010203-0405-0607-0809-0a0b0c0d0e0f"),
            item.fido2Credentials.map { it.credentialId },
        )
        assertEquals(importSkips(ImportSkipReason.Passkey to 7), plan.skips)
        assertEquals(
            mapOf("passkeys/example.com/xavier" to 7),
            plan.skips.titlesOf(ImportSkipReason.Passkey),
        )
    }

    @Test
    fun `an entry of passkeys keyguard cannot sign with plans no item`() = runTest {
        val x25519 = JsonPrimitive(x25519Pkcs8().toBase64Url())
        val plan = parsePlan(
            "passkeys/example.com/bob.gpg" to entry(
                "",
                gopassPasskeyLine("coseAlg" to JsonPrimitive(-8), "key" to x25519),
                gopassPasskeyLine(
                    "coseAlg" to JsonPrimitive(-8),
                    "key" to x25519,
                    "credentialId" to JsonPrimitive("${GOPASS_CREDENTIAL_ID.toBase64Url()}=="),
                ),
                gopassPasskeyLine("coseAlg" to null, "key" to x25519, "credentialId" to id(1)),
            ),
            "notes/example.com.gpg" to entry(
                "",
                gopassPasskeyLine("coseAlg" to null, "key" to x25519),
                "Recovery codes are in the safe.",
            ),
        )

        // With a note, the entry is that note.
        val note = plan.items.single().request
        assertEquals(DSecret.Type.SecureNote, note.type)
        assertEquals("Recovery codes are in the safe.", note.note)
        assertTrue(note.fido2Credentials.isEmpty())
        assertEquals(listOf("notes"), plan.folderPaths())
        assertEquals(importSkips(ImportSkipReason.Passkey to 3), plan.skips)
    }

    @Test
    fun `a passkey in a login entry goes onto that login`() = runTest {
        val plan = parsePlan(
            "sites/login.example.org.gpg" to entry(
                "Login-1",
                "user: bob",
                gopassPasskeyLine(),
                "Second factor: this passkey.",
            ),
        )

        val request = plan.items.single().request
        assertEquals("Login-1", request.login.password)
        assertEquals("bob", request.login.username)
        // Its relying party comes before the file name.
        assertEquals(listOf("https://example.com"), request.uris.map { it.uri })
        assertEquals("Second factor: this passkey.", request.note)
        assertEquals("alice", request.fido2Credentials.single().userName)
        assertTrue(plan.skips.isEmpty, "${plan.skips}")
    }

    @Test
    fun `valid and rejected copies of the same passkey each count once regardless of padding`() = runTest {
        val padded = "${GOPASS_CREDENTIAL_ID.toBase64Url()}=="
        val plan = parsePlan(
            "passkeys/example.com/xavier.gpg" to entry(
                "",
                // The P-256 key is mislabeled. It must not hide the valid copies below.
                gopassPasskeyLine("coseAlg" to JsonPrimitive(-35)),
                gopassPasskeyLine("coseAlg" to JsonPrimitive(-35), "credentialId" to JsonPrimitive(padded)),
                gopassPasskeyLine(),
                gopassPasskeyLine("credentialId" to JsonPrimitive(padded)),
                gopassPasskeyLine(),
            ),
        )

        assertEquals("P-256", plan.items.single().request.fido2Credentials.single().keyCurve)
        assertEquals(importSkips(ImportSkipReason.Passkey to 1), plan.skips)
    }

    @Test
    fun `the prf seeds of a passkey become its prf secret`() = runTest {
        val withUv = ByteArray(32) { 7 }
        val withoutUv = ByteArray(32) { 9 }
        val extensions = buildJsonObject {
            putJsonObject("hmacCredentials") {
                put("algorithm", "hmac-sha256")
                put("credWithUV", withUv.toBase64Url())
                put("credWithoutUV", withoutUv.toBase64Url())
            }
        }
        val broken = buildJsonObject {
            putJsonObject("hmacCredentials") {
                put("algorithm", "hmac-sha256")
                put("credWithUV", "%%%")
            }
        }
        val plan = parsePlan(
            "passkeys/example.com/xavier.gpg" to entry(
                "",
                gopassPasskeyLine("fido2Extensions" to extensions),
                gopassPasskeyLine("fido2Extensions" to broken, "credentialId" to id(1)),
            ),
        )

        val passkey = plan.items.single().request.fido2Credentials.single()
        assertEquals(PasskeyBase64.encodeToString(withUv), passkey.prfSecret)
        assertEquals(PasskeyBase64.encodeToString(withoutUv), passkey.prfSecretWithoutUv)
        assertEquals(importSkips(ImportSkipReason.Passkey to 1), plan.skips)
    }

    private suspend fun parsePlan(
        vararg entries: Pair<String, ByteArray>,
    ): ImportPlan {
        val result = service.parse(
            format = ImportFormatId.Pass,
            input = BytesImportInput(zipPassStore(*entries)),
            gpgPrivateKeys = listOf(privateKey),
            now = IMPORT_TEST_NOW,
        )
        return assertIs<ImportResult.Success>(result, "$result").plan
    }

    private fun entry(
        vararg lines: String,
    ): ByteArray = encryptPassEntry(
        bytes = lines.joinToString(separator = "\n", postfix = "\n").encodeToByteArray(),
        publicKeys = listOf(publicKey),
    )
}

/** Another credential id of 32 bytes, which Keyguard stores as base64url. */
private fun id(
    n: Int,
) = JsonPrimitive(ByteArray(32) { n.toByte() }.toBase64Url())
