package com.artemchep.keyguard.provider.bitwarden.sync.v2

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenMeta
import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.core.store.bitwarden.BitwardenProfile
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.nativecrypto.NativeCrypto
import com.artemchep.keyguard.nativecrypto.NativeRsaOaepHash
import com.artemchep.keyguard.nativecrypto.NativeBitwardenContentFormat
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenAccountCrypto
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenSymmetricKey
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenV2TestVectors
import com.artemchep.keyguard.provider.bitwarden.crypto.FieldCrypto
import com.artemchep.keyguard.provider.bitwarden.codec.blob.CborValue
import com.artemchep.keyguard.provider.bitwarden.codec.blob.CipherBlob
import com.artemchep.keyguard.provider.bitwarden.codec.blob.SealedCipherDocument
import com.artemchep.keyguard.provider.bitwarden.crypto.coseEncrypt0Base64OrNull
import com.artemchep.keyguard.provider.bitwarden.crypto.transformKey
import com.artemchep.keyguard.provider.bitwarden.crypto.transformString
import com.artemchep.keyguard.provider.bitwarden.entity.CipherEntity
import com.artemchep.keyguard.provider.bitwarden.entity.CipherTypeEntity
import com.artemchep.keyguard.provider.bitwarden.entity.FolderEntity
import com.artemchep.keyguard.provider.bitwarden.entity.OrganizationEntity
import com.artemchep.keyguard.provider.bitwarden.entity.OrganizationUserStatusTypeEntity
import com.artemchep.keyguard.provider.bitwarden.entity.OrganizationUserTypeEntity
import com.artemchep.keyguard.provider.bitwarden.entity.ProfileEntity
import com.artemchep.keyguard.provider.bitwarden.entity.SealedCipherDataEntity
import com.artemchep.keyguard.provider.bitwarden.entity.request.CipherCreateRequest
import com.artemchep.keyguard.provider.bitwarden.entity.request.CipherRequest
import com.artemchep.keyguard.provider.bitwarden.entity.requireWrappedPrivateKey
import io.ktor.http.HttpMethod
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest

/** The key of the items of the tests: a cipher key is a 64-byte key in a v2 account too. */
private val CIPHER_KEY = ByteArray(64) { index -> (index + 7).toByte() }

/**
 * Syncs an account of Bitwarden account encryption v2 against the fake server. The account
 * is a captured v2 test account: an XAES-256-GCM user key and a state signed with ML-DSA-44.
 */
@Suppress("TooManyFunctions", "LargeClass")
class SyncV2AccountEncryptionIntegrationTest {
    @Test
    fun `a v2 account syncs its sealed items its folders and the items of an organization`() = runTest {
        val server = UploadTestServer()
        val fixture = V2Fixture(server)
        val organizationKey = ByteArray(64) { index -> (index + 31).toByte() }
        val organization = fixture.organizationEntity(id = "organization-1", keyData = organizationKey)
        server.profile = fixture.profile.copy(organizations = listOf(organization))
        fixture.addOrganizationKey(id = organization.id, keyData = organizationKey)

        server.seedFolder(
            FolderEntity(id = "folder-1", name = fixture.encryptString("Sealed folder"), revisionDate = T1),
        )
        server.seedCipher(fixture.sealedCipherEntity(id = "cipher-sealed", cipher = LOGIN))
        // An item that no client sealed yet, and that has no key of its own.
        server.seedCipher(
            CipherEntity(
                id = "cipher-legacy",
                revisionDate = T1,
                type = CipherTypeEntity.SecureNote,
                name = fixture.encryptString("Legacy note"),
            ),
        )
        server.seedCipher(
            CipherEntity(
                id = "cipher-organization",
                organizationId = organization.id,
                revisionDate = T1,
                type = CipherTypeEntity.SecureNote,
                name = fixture.encryptString("Shared note", organizationId = organization.id),
            ),
        )

        fixture.sync()

        fixture.assertSyncSucceeded()
        // The folder name and the wrapped keys of the account are v2 values.
        assertTrue(server.folders.getValue("folder-1").name.startsWith("7."))
        assertTrue(fixture.profile.requireWrappedPrivateKey().startsWith("7."))
        assertEquals(2L, fixture.savedProfile().securityVersion)
        assertEquals(BitwardenV2TestVectors.ACCOUNT_USER_KEY, fixture.savedProfile().keyBase64)
        assertEquals(
            listOf("Sealed folder"),
            fixture.database.folderQueries.getByAccountId(ACCOUNT_ID).executeAsList().map { it.data_.name },
        )

        val sealed = fixture.savedCipher("cipher-sealed")
        assertNull(sealed.service.error)
        assertEquals(BitwardenCipher.Type.Login, sealed.type)
        assertEquals("Sealed login", sealed.name)
        assertEquals("notes", sealed.notes)
        assertEquals(LOGIN.login?.username, sealed.login?.username)
        assertEquals(LOGIN.login?.password, sealed.login?.password)
        assertEquals(listOf("https://example.com"), sealed.login?.uris?.map { it.uri })
        assertEquals(LOGIN.fields, sealed.fields)
        // The remote snapshot is the base of a later merge, so it has the content too.
        assertEquals("Sealed login", sealed.remoteEntity?.name)
        assertEquals(fixture.base64Service.encodeToString(CIPHER_KEY), sealed.keyBase64)

        assertEquals("Legacy note", fixture.savedCipher("cipher-legacy").name)
        assertEquals("Shared note", fixture.savedCipher("cipher-organization").name)
        // Nothing was written back.
        assertEquals(
            listOf(HttpMethod.Get to "/api/accounts/revision-date", HttpMethod.Get to "/api/sync"),
            server.requests.map { it.method to it.path },
        )
    }

    @Test
    fun `a new item of a v2 account is created as a sealed document`() = runTest {
        val server = UploadTestServer()
        val fixture = V2Fixture(server)
        fixture.insertLocal(
            LOGIN.copy(
                cipherId = "cipher-local",
                keyBase64 = fixture.base64Service.encodeToString(CIPHER_KEY),
                revisionDate = T2,
            ),
        )

        fixture.sync()

        fixture.assertSyncSucceeded()
        val request = server.requests.single { it.method == HttpMethod.Post && it.path == "/api/ciphers/" }
        val body = UploadTestServer.json.decodeFromString<CipherRequest>(request.body)
        // As the official clients send it: the name is in the document only.
        assertNull(body.name)
        assertNull(body.notes)
        assertNull(body.login)
        assertNull(body.fields)
        assertNull(body.passwordHistory)
        assertEquals(CipherTypeEntity.Login, body.type)
        assertEquals("profile-1", body.encryptedFor)
        // The user key wraps the cipher key, which wraps the key of the document.
        assertTrue(requireNotNull(body.key).startsWith("7."))
        assertEquals(
            fixture.base64Service.encodeToString(CIPHER_KEY),
            fixture.userDecryptor().transformKey(requireNotNull(body.key)),
        )
        val document = fixture.openSealedData(requireNotNull(body.data))
        assertEquals(CipherBlob.build(LOGIN), document)

        val saved = fixture.savedCipher("cipher-created-1")
        assertEquals("cipher-local", saved.cipherId)
        assertNull(saved.service.error)
        assertEquals("Sealed login", saved.name)
        assertEquals(LOGIN.login?.password, saved.login?.password)
        // The next sync has nothing to do.
        server.requests.clear()
        fixture.sync()
        assertEquals(
            listOf(HttpMethod.Get to "/api/accounts/revision-date"),
            server.requests.map { it.method to it.path },
        )
    }

    @Test
    fun `sealed creates and edits send no name outside of the document`() = runTest {
        for (isEdit in listOf(false, true)) {
            val server = UploadTestServer()
            server.cipherPutAppliesRequestBody = true
            val fixture = V2Fixture(server)
            if (isEdit) {
                server.seedCipher(fixture.sealedCipherEntity(id = "cipher-sealed", cipher = LOGIN))
                fixture.sync()
                fixture.insertLocal(fixture.savedCipher("cipher-sealed").copy(name = "Renamed", revisionDate = T3))
                server.requests.clear()
            } else {
                fixture.insertLocal(
                    LOGIN.copy(
                        cipherId = "cipher-local",
                        keyBase64 = fixture.base64Service.encodeToString(CIPHER_KEY),
                        revisionDate = T2,
                    ),
                )
            }

            fixture.sync()

            fixture.assertSyncSucceeded()
            val method = if (isEdit) HttpMethod.Put else HttpMethod.Post
            val request = server.requests.single { it.method == method }
            val body = UploadTestServer.json.decodeFromString<CipherRequest>(request.body)
            assertNull(body.name)
            val name = if (isEdit) "Renamed" else requireNotNull(LOGIN.name)
            val document = fixture.openSealedData(requireNotNull(body.data))
            assertEquals(CborValue.Text(name), document.member("content")["name"])
            val remoteId = if (isEdit) "cipher-sealed" else "cipher-created-1"
            assertEquals(name, fixture.savedCipher(remoteId).name)
            assertNull(fixture.savedCipher(remoteId).service.error)
        }
    }

    @Test
    fun `an item without a key gets one when it is sealed`() = runTest {
        val server = UploadTestServer()
        val fixture = V2Fixture(server)
        fixture.insertLocal(LOGIN.copy(cipherId = "cipher-local", keyBase64 = null, revisionDate = T2))

        fixture.sync()

        fixture.assertSyncSucceeded()
        val request = server.requests.single { it.method == HttpMethod.Post && it.path == "/api/ciphers/" }
        val body = UploadTestServer.json.decodeFromString<CipherRequest>(request.body)
        val cipherKey = fixture.base64Service.decode(
            fixture.userDecryptor().transformKey(requireNotNull(body.key)),
        )
        assertEquals(64, cipherKey.size)
        assertEquals(
            CipherBlob.build(LOGIN),
            fixture.openSealedData(requireNotNull(body.data), cipherKey = cipherKey),
        )
        assertEquals(
            fixture.base64Service.encodeToString(cipherKey),
            fixture.savedCipher("cipher-created-1").keyBase64,
        )
    }

    @Test
    fun `an edit keeps what the app has no model for in a sealed item`() = runTest {
        val server = UploadTestServer()
        server.cipherPutAppliesRequestBody = true
        val fixture = V2Fixture(server)
        // What an official client wrote: members this app does not know, at
        // every level, and a date in a precision of its own.
        val official = CipherBlob.build(LOGIN).with(
            "content",
        ) { content ->
            content
                .with("typeData") { typeData ->
                    typeData
                        .plus("autofillOnPageLoad" to CborValue.True)
                        .plus("httpAuthenticationEnabled" to CborValue.False)
                        .plus("passwordRevisionDate" to CborValue.Text("2024-01-15T12:00:00.123456789+00:00"))
                }
                .plus("future" to CborValue.Text("kept"))
        }
        server.seedCipher(fixture.sealedCipherEntity(id = "cipher-sealed", document = official))
        fixture.sync()
        val synced = fixture.savedCipher("cipher-sealed")
        // The app keeps a date with microseconds at most.
        assertEquals(Instant.parse("2024-01-15T12:00:00.123456Z"), synced.login?.passwordRevisionDate)

        // The user renames the item and changes its password.
        fixture.insertLocal(
            synced.copy(
                name = "Renamed",
                revisionDate = T3,
                login = synced.login?.copy(password = "new-password"),
            ),
        )
        server.requests.clear()
        fixture.sync()

        fixture.assertSyncSucceeded()
        val request = server.requests.single { it.method == HttpMethod.Put }
        assertEquals("/api/ciphers/cipher-sealed", request.path)
        val body = UploadTestServer.json.decodeFromString<CipherRequest>(request.body)
        assertNull(body.name)
        assertNull(body.login)
        val written = fixture.openSealedData(requireNotNull(body.data))
        val content = written.member("content")
        val typeData = content.member("typeData")
        assertEquals(CborValue.Text("Renamed"), content["name"])
        assertEquals(CborValue.Text("new-password"), typeData["password"])
        assertEquals(CborValue.Text("kept"), content["future"])
        assertEquals(CborValue.True, typeData["autofillOnPageLoad"])
        assertEquals(CborValue.False, typeData["httpAuthenticationEnabled"])
        // The date did not change, so it is still the text the official client wrote.
        assertEquals(
            CborValue.Text("2024-01-15T12:00:00.123456789+00:00"),
            typeData["passwordRevisionDate"],
        )
        // Everything else is as it was.
        assertEquals(
            official.member("content").member("typeData").entries.map { it.first },
            typeData.entries.map { it.first },
        )
        assertEquals(official.member("content")["fields"], content["fields"])

        val saved = fixture.savedCipher("cipher-sealed")
        assertNull(saved.service.error)
        assertEquals("Renamed", saved.name)
        assertEquals("new-password", saved.login?.password)
    }

    @Test
    fun `a sealed bank account syncs and an organizing push keeps its document`() = runTest {
        val server = UploadTestServer()
        server.cipherPutAppliesRequestBody = true
        val fixture = V2Fixture(server)
        // A sealed document with a member this app has no model for.
        val document = CipherBlob.build(BANK_ACCOUNT).with("content") { content ->
            content.with("typeData") { typeData ->
                typeData.plus("future" to CborValue.Text("kept"))
            }
        }
        server.seedCipher(
            fixture.sealedCipherEntity(id = "cipher-bank", document = document)
                .copy(type = CipherTypeEntity.BankAccount),
        )
        fixture.sync()

        fixture.assertSyncSucceeded()
        val synced = fixture.savedCipher("cipher-bank")
        assertNull(synced.service.error)
        assertEquals(BitwardenCipher.Type.BankAccount, synced.type)
        assertEquals("Sealed bank account", synced.name)
        assertEquals(BANK_ACCOUNT.bankAccount, synced.bankAccount)

        // The user marks the item as a favorite.
        fixture.insertLocal(synced.copy(favorite = true, revisionDate = T3))
        server.requests.clear()
        fixture.sync()

        fixture.assertSyncSucceeded()
        val request = server.requests.single { it.method == HttpMethod.Put }
        assertEquals("/api/ciphers/cipher-bank", request.path)
        val body = UploadTestServer.json.decodeFromString<CipherRequest>(request.body)
        assertEquals(CipherTypeEntity.BankAccount, body.type)
        assertTrue(body.favorite)
        // The content is in the document only, and the document did not change.
        assertNull(body.name)
        assertNull(body.bankAccount)
        assertEquals(document, fixture.openSealedData(requireNotNull(body.data)))

        val saved = fixture.savedCipher("cipher-bank")
        assertNull(saved.service.error)
        assertTrue(saved.favorite)
        assertEquals(BANK_ACCOUNT.bankAccount, saved.bankAccount)
    }

    @Test
    fun `a new bank account of a v2 account is created as a sealed document`() = runTest {
        val server = UploadTestServer()
        val fixture = V2Fixture(server)
        // A copy of a bank account: an item that the server does not have yet.
        fixture.insertLocal(
            BANK_ACCOUNT.copy(
                cipherId = "cipher-local",
                keyBase64 = fixture.base64Service.encodeToString(CIPHER_KEY),
                revisionDate = T2,
            ),
        )

        fixture.sync()

        fixture.assertSyncSucceeded()
        val request = server.requests.single { it.method == HttpMethod.Post && it.path == "/api/ciphers/" }
        val body = UploadTestServer.json.decodeFromString<CipherRequest>(request.body)
        assertEquals(CipherTypeEntity.BankAccount, body.type)
        // The content is in the document only.
        assertNull(body.name)
        assertNull(body.bankAccount)
        val typeData = fixture.openSealedData(requireNotNull(body.data))
            .member("content")
            .member("typeData")
        assertEquals(CborValue.Text("bankAccount"), typeData["type"])
        with(TEST_BANK_ACCOUNT) {
            listOf(
                "bankName" to bankName,
                "nameOnAccount" to nameOnAccount,
                "accountType" to accountType,
                "accountNumber" to accountNumber,
                "routingNumber" to routingNumber,
                "branchNumber" to branchNumber,
                "pin" to pin,
                "swiftCode" to swiftCode,
                "iban" to iban,
                "bankContactPhone" to bankContactPhone,
            )
        }.forEach { (name, value) ->
            assertEquals(CborValue.Text(requireNotNull(value)), typeData[name], name)
        }

        val saved = fixture.savedCipher("cipher-created-1")
        assertEquals("cipher-local", saved.cipherId)
        assertNull(saved.service.error)
        assertEquals(BitwardenCipher.Type.BankAccount, saved.type)
        assertEquals(TEST_BANK_ACCOUNT, saved.bankAccount)
    }

    @Test
    fun `a sealed driver's license syncs and an organizing push keeps its document`() = runTest {
        val server = UploadTestServer()
        server.cipherPutAppliesRequestBody = true
        val fixture = V2Fixture(server)
        // A sealed document with a member this app has no model for.
        val document = CipherBlob.build(DRIVERS_LICENSE).with("content") { content ->
            content.with("typeData") { typeData ->
                typeData.plus("future" to CborValue.Text("kept"))
            }
        }
        server.seedCipher(
            fixture.sealedCipherEntity(id = "cipher-license", document = document)
                .copy(type = CipherTypeEntity.DriversLicense),
        )
        fixture.sync()

        fixture.assertSyncSucceeded()
        val synced = fixture.savedCipher("cipher-license")
        assertNull(synced.service.error)
        assertEquals(BitwardenCipher.Type.DriversLicense, synced.type)
        assertEquals("Sealed driver's license", synced.name)
        assertEquals(DRIVERS_LICENSE.driversLicense, synced.driversLicense)

        // The user marks the item as a favorite.
        fixture.insertLocal(synced.copy(favorite = true, revisionDate = T3))
        server.requests.clear()
        fixture.sync()

        fixture.assertSyncSucceeded()
        val request = server.requests.single { it.method == HttpMethod.Put }
        assertEquals("/api/ciphers/cipher-license", request.path)
        val body = UploadTestServer.json.decodeFromString<CipherRequest>(request.body)
        assertEquals(CipherTypeEntity.DriversLicense, body.type)
        assertTrue(body.favorite)
        // The content is in the document only, and the document did not change.
        assertNull(body.name)
        assertNull(body.driversLicense)
        assertEquals(document, fixture.openSealedData(requireNotNull(body.data)))

        val saved = fixture.savedCipher("cipher-license")
        assertNull(saved.service.error)
        assertTrue(saved.favorite)
        assertEquals(DRIVERS_LICENSE.driversLicense, saved.driversLicense)
    }

    @Test
    fun `a new driver's license of a v2 account is created as a sealed document`() = runTest {
        val server = UploadTestServer()
        val fixture = V2Fixture(server)
        // A copy of a driver's license: an item that the server does not have yet.
        fixture.insertLocal(
            DRIVERS_LICENSE.copy(
                cipherId = "cipher-local",
                keyBase64 = fixture.base64Service.encodeToString(CIPHER_KEY),
                revisionDate = T2,
            ),
        )

        fixture.sync()

        fixture.assertSyncSucceeded()
        val request = server.requests.single { it.method == HttpMethod.Post && it.path == "/api/ciphers/" }
        val body = UploadTestServer.json.decodeFromString<CipherRequest>(request.body)
        assertEquals(CipherTypeEntity.DriversLicense, body.type)
        // The content is in the document only.
        assertNull(body.name)
        assertNull(body.driversLicense)
        val typeData = fixture.openSealedData(requireNotNull(body.data))
            .member("content")
            .member("typeData")
        assertEquals(CborValue.Text("driversLicense"), typeData["type"])
        with(TEST_DRIVERS_LICENSE) {
            listOf(
                "firstName" to firstName,
                "middleName" to middleName,
                "lastName" to lastName,
                "dateOfBirth" to dateOfBirth,
                "licenseNumber" to licenseNumber,
                "issuingCountry" to issuingCountry,
                "issuingState" to issuingState,
                "issueDate" to issueDate,
                "expirationDate" to expirationDate,
                "issuingAuthority" to issuingAuthority,
                "licenseClass" to licenseClass,
            )
        }.forEach { (name, value) ->
            assertEquals(CborValue.Text(requireNotNull(value)), typeData[name], name)
        }

        val saved = fixture.savedCipher("cipher-created-1")
        assertEquals("cipher-local", saved.cipherId)
        assertNull(saved.service.error)
        assertEquals(BitwardenCipher.Type.DriversLicense, saved.type)
        assertEquals(TEST_DRIVERS_LICENSE, saved.driversLicense)
    }

    @Test
    fun `a new partial driver's license of a v2 account writes its missing members as null`() = runTest {
        val server = UploadTestServer()
        val fixture = V2Fixture(server)
        val partial = BitwardenCipher.DriversLicense(licenseNumber = "0012345")
        fixture.insertLocal(
            DRIVERS_LICENSE.copy(
                cipherId = "cipher-local",
                keyBase64 = fixture.base64Service.encodeToString(CIPHER_KEY),
                revisionDate = T2,
                driversLicense = partial,
            ),
        )

        fixture.sync()

        fixture.assertSyncSucceeded()
        val request = server.requests.single { it.method == HttpMethod.Post && it.path == "/api/ciphers/" }
        val body = UploadTestServer.json.decodeFromString<CipherRequest>(request.body)
        val typeData = fixture.openSealedData(requireNotNull(body.data))
            .member("content")
            .member("typeData")
        assertEquals(CborValue.Text("0012345"), typeData["licenseNumber"])
        listOf(
            "firstName",
            "middleName",
            "lastName",
            "dateOfBirth",
            "issuingCountry",
            "issuingState",
            "issueDate",
            "expirationDate",
            "issuingAuthority",
            "licenseClass",
        ).forEach { name ->
            assertEquals(CborValue.Null, typeData[name], name)
        }
        assertEquals(partial, fixture.savedCipher("cipher-created-1").driversLicense)
    }

    @Test
    fun `a sealed passport syncs and an organizing push keeps its document`() = runTest {
        val server = UploadTestServer()
        server.cipherPutAppliesRequestBody = true
        val fixture = V2Fixture(server)
        // A sealed document with a member this app has no model for.
        val document = CipherBlob.build(PASSPORT).with("content") { content ->
            content.with("typeData") { typeData ->
                typeData.plus("future" to CborValue.Text("kept"))
            }
        }
        server.seedCipher(
            fixture.sealedCipherEntity(id = "cipher-passport", document = document)
                .copy(type = CipherTypeEntity.Passport),
        )
        fixture.sync()

        fixture.assertSyncSucceeded()
        val synced = fixture.savedCipher("cipher-passport")
        assertNull(synced.service.error)
        assertEquals(BitwardenCipher.Type.Passport, synced.type)
        assertEquals("Sealed passport", synced.name)
        assertEquals(PASSPORT.passport, synced.passport)

        // The user marks the item as a favorite.
        fixture.insertLocal(synced.copy(favorite = true, revisionDate = T3))
        server.requests.clear()
        fixture.sync()

        fixture.assertSyncSucceeded()
        val request = server.requests.single { it.method == HttpMethod.Put }
        assertEquals("/api/ciphers/cipher-passport", request.path)
        val body = UploadTestServer.json.decodeFromString<CipherRequest>(request.body)
        assertEquals(CipherTypeEntity.Passport, body.type)
        assertTrue(body.favorite)
        // The content is in the document only, and the document did not change.
        assertNull(body.name)
        assertNull(body.passport)
        assertEquals(document, fixture.openSealedData(requireNotNull(body.data)))

        val saved = fixture.savedCipher("cipher-passport")
        assertNull(saved.service.error)
        assertTrue(saved.favorite)
        assertEquals(PASSPORT.passport, saved.passport)
    }

    @Test
    fun `a new passport of a v2 account is created as a sealed document`() = runTest {
        val server = UploadTestServer()
        val fixture = V2Fixture(server)
        // A copy of a passport: an item that the server does not have yet.
        fixture.insertLocal(
            PASSPORT.copy(
                cipherId = "cipher-local",
                keyBase64 = fixture.base64Service.encodeToString(CIPHER_KEY),
                revisionDate = T2,
            ),
        )

        fixture.sync()

        fixture.assertSyncSucceeded()
        val request = server.requests.single { it.method == HttpMethod.Post && it.path == "/api/ciphers/" }
        val body = UploadTestServer.json.decodeFromString<CipherRequest>(request.body)
        assertEquals(CipherTypeEntity.Passport, body.type)
        // The content is in the document only.
        assertNull(body.name)
        assertNull(body.passport)
        val typeData = fixture.openSealedData(requireNotNull(body.data))
            .member("content")
            .member("typeData")
        assertEquals(CborValue.Text("passport"), typeData["type"])
        with(TEST_PASSPORT) {
            listOf(
                "surname" to surname,
                "givenName" to givenName,
                "dateOfBirth" to dateOfBirth,
                "sex" to sex,
                "birthPlace" to birthPlace,
                "nationality" to nationality,
                "issuingCountry" to issuingCountry,
                "passportNumber" to passportNumber,
                "passportType" to passportType,
                "nationalIdentificationNumber" to nationalIdentificationNumber,
                "issuingAuthority" to issuingAuthority,
                "issueDate" to issueDate,
                "expirationDate" to expirationDate,
            )
        }.forEach { (name, value) ->
            assertEquals(CborValue.Text(requireNotNull(value)), typeData[name], name)
        }

        val saved = fixture.savedCipher("cipher-created-1")
        assertEquals("cipher-local", saved.cipherId)
        assertNull(saved.service.error)
        assertEquals(BitwardenCipher.Type.Passport, saved.type)
        assertEquals(TEST_PASSPORT, saved.passport)
    }

    @Test
    fun `a new partial passport of a v2 account writes its missing members as null`() = runTest {
        val server = UploadTestServer()
        val fixture = V2Fixture(server)
        val partial = BitwardenCipher.Passport(passportNumber = "P0246813")
        fixture.insertLocal(
            PASSPORT.copy(
                cipherId = "cipher-local",
                keyBase64 = fixture.base64Service.encodeToString(CIPHER_KEY),
                revisionDate = T2,
                passport = partial,
            ),
        )

        fixture.sync()

        fixture.assertSyncSucceeded()
        val request = server.requests.single { it.method == HttpMethod.Post && it.path == "/api/ciphers/" }
        val body = UploadTestServer.json.decodeFromString<CipherRequest>(request.body)
        val typeData = fixture.openSealedData(requireNotNull(body.data))
            .member("content")
            .member("typeData")
        assertEquals(CborValue.Text("P0246813"), typeData["passportNumber"])
        listOf(
            "surname",
            "givenName",
            "dateOfBirth",
            "sex",
            "birthPlace",
            "nationality",
            "issuingCountry",
            "passportType",
            "nationalIdentificationNumber",
            "issuingAuthority",
            "issueDate",
            "expirationDate",
        ).forEach { name ->
            assertEquals(CborValue.Null, typeData[name], name)
        }
        assertEquals(partial, fixture.savedCipher("cipher-created-1").passport)
    }

    @Test
    fun `a sealed item that comes back without its document keeps the local content`() = runTest {
        // A server that lost the document sends the outer name it stores:
        // none, or an empty string as Vaultwarden keeps it.
        for (name in listOf(null, "")) {
            val server = UploadTestServer()
            val fixture = V2Fixture(server)
            server.seedCipher(fixture.sealedCipherEntity(id = "cipher-sealed", cipher = LOGIN))
            fixture.sync()

            server.seedCipher(
                fixture.sealedCipherEntity(id = "cipher-sealed", cipher = LOGIN, revisionDate = T2)
                    .copy(data = null, name = name),
            )
            server.revisionDate = "rev-2"
            fixture.sync()

            val saved = fixture.savedCipher("cipher-sealed")
            assertEquals("Sealed login", saved.name, "name = $name")
            assertEquals(LOGIN.login?.password, saved.login?.password, "name = $name")
            assertEquals(BitwardenService.Error.CODE_CONTENT_MISSING, saved.service.error?.code, "name = $name")
        }
    }

    @Test
    fun `a date of an official client is not pushed back for its precision`() = runTest {
        val server = UploadTestServer()
        val fixture = V2Fixture(server)
        val official = CipherBlob.build(LOGIN).with("content") { content ->
            content.with("typeData") { typeData ->
                typeData.plus("passwordRevisionDate" to CborValue.Text("2024-01-15T12:00:00.123456789Z"))
            }
        }
        server.seedCipher(fixture.sealedCipherEntity(id = "cipher-sealed", document = official))

        fixture.sync()
        // A new revision on the server makes the next sync a full one.
        server.revisionDate = "rev-2"
        fixture.sync()

        fixture.assertSyncSucceeded()
        // The app keeps a date with microseconds at most, so it has nothing to repair.
        assertEquals(
            Instant.parse("2024-01-15T12:00:00.123456Z"),
            fixture.savedCipher("cipher-sealed").login?.passwordRevisionDate,
        )
        assertTrue(server.requests.none { it.method == HttpMethod.Put || it.method == HttpMethod.Post })
    }

    @Test
    fun `an item of an organization is never sealed`() = runTest {
        val server = UploadTestServer()
        val fixture = V2Fixture(server)
        val organizationKey = ByteArray(64) { index -> (index + 31).toByte() }
        val organization = fixture.organizationEntity(id = "organization-1", keyData = organizationKey)
        server.profile = fixture.profile.copy(organizations = listOf(organization))
        fixture.insertLocal(
            LOGIN.copy(
                cipherId = "cipher-local",
                organizationId = organization.id,
                keyBase64 = fixture.base64Service.encodeToString(CIPHER_KEY),
                revisionDate = T2,
            ),
        )

        fixture.sync()

        fixture.assertSyncSucceeded()
        val request = server.requests.single { it.method == HttpMethod.Post && it.path == "/api/ciphers/create" }
        val body = UploadTestServer.json.decodeFromString<CipherCreateRequest>(request.body).cipher
        assertNull(body.data)
        // Every member is encrypted apart, with the key of the item, as before.
        assertTrue(requireNotNull(body.name).startsWith("2."))
        assertTrue(requireNotNull(body.login?.password).startsWith("2."))
        assertTrue(requireNotNull(body.key).startsWith("2."))
    }

    @Test
    fun `an item that the app can not read is kept and not written over`() = runTest {
        val server = UploadTestServer()
        val fixture = V2Fixture(server)
        val future = CipherBlob.build(LOGIN).plus("version" to CborValue.Text("2"))
        server.seedCipher(fixture.sealedCipherEntity(id = "cipher-future", document = future))
        server.seedCipher(fixture.sealedCipherEntity(id = "cipher-sealed", cipher = LOGIN))

        fixture.sync()

        // The other items sync, and this one is marked as not decoded.
        assertEquals("Sealed login", fixture.savedCipher("cipher-sealed").name)
        val unreadable = fixture.savedCipher("cipher-future")
        assertEquals(BitwardenService.Error.CODE_DECODING_FAILED, unreadable.service.error?.code)
        assertTrue(server.requests.none { it.method == HttpMethod.Put || it.method == HttpMethod.Post })
    }

    @Test
    fun `a state that the account did not sign fails the sync`() = runTest {
        val server = UploadTestServer()
        val fixture = V2Fixture(server)
        val accountKeys = requireNotNull(fixture.profile.accountKeys)
        // The server swaps the security state for another signed object of the account.
        server.profile = fixture.profile.copy(
            accountKeys = accountKeys.copy(
                securityState = accountKeys.securityState?.copy(
                    securityState = BitwardenV2TestVectors.ACCOUNT_SIGNED_PUBLIC_KEY,
                ),
            ),
        )
        server.seedCipher(fixture.sealedCipherEntity(id = "cipher-sealed", cipher = LOGIN))

        fixture.sync()

        val failure = assertIs<BitwardenMeta.LastSyncResult.Failure>(fixture.lastSyncResult())
        assertEquals(SyncFailureCause.UNTRUSTED_PROFILE.code, failure.causeCode)
        assertNull(fixture.savedProfileOrNull())
        assertTrue(fixture.savedCiphers().isEmpty())
    }

    @Test
    fun `a v2 account that lost its signed keys fails the sync`() = runTest {
        val server = UploadTestServer()
        val fixture = V2Fixture(server)
        server.profile = fixture.profile.copy(
            privateKey = fixture.profile.requireWrappedPrivateKey(),
            accountKeys = null,
        )

        fixture.sync()

        val failure = assertIs<BitwardenMeta.LastSyncResult.Failure>(fixture.lastSyncResult())
        assertEquals(SyncFailureCause.UNTRUSTED_PROFILE.code, failure.causeCode)
        assertNull(fixture.savedProfileOrNull())
    }

    @Test
    fun `a v1 account that becomes a v2 account keeps syncing and never goes back`() = runTest {
        val server = UploadTestServer()
        val fixture = V2Fixture(server)
        // The account as it was before the upgrade: a 64-byte user key under
        // the same master key, and an item with its members encrypted apart.
        val legacy = fixture.legacy
        server.profile = legacy.profile
        server.seedCipher(
            CipherEntity(
                id = "cipher-1",
                revisionDate = T1,
                type = CipherTypeEntity.SecureNote,
                name = legacy.encryptUserString("Note"),
            ),
        )
        fixture.sync()
        fixture.assertSyncSucceeded()
        assertNull(fixture.savedProfile().securityVersion)
        assertEquals("Note", fixture.savedCipher("cipher-1").name)

        // Another client upgrades the account, which seals every item of its own.
        server.profile = fixture.profile
        server.ciphers.clear()
        server.seedCipher(
            fixture.sealedCipherEntity(
                id = "cipher-1",
                cipher = LOGIN.copy(name = "Note", type = BitwardenCipher.Type.SecureNote, login = null),
                revisionDate = T2,
            ),
        )
        server.revisionDate = "rev-upgraded"
        fixture.sync()
        fixture.assertSyncSucceeded()
        assertEquals(2L, fixture.savedProfile().securityVersion)
        assertEquals("Note", fixture.savedCipher("cipher-1").name)

        // The server offers the old account again.
        server.profile = legacy.profile
        server.revisionDate = "rev-downgraded"
        fixture.sync()
        val failure = assertIs<BitwardenMeta.LastSyncResult.Failure>(fixture.lastSyncResult())
        assertEquals(SyncFailureCause.UNTRUSTED_PROFILE.code, failure.causeCode)
        assertEquals(2L, fixture.savedProfile().securityVersion)
        assertEquals(BitwardenV2TestVectors.ACCOUNT_USER_KEY, fixture.savedProfile().keyBase64)
    }

    private companion object {
        /** A decrypted login as the app keeps it. */
        val LOGIN = BitwardenCipher(
            accountId = ACCOUNT_ID,
            cipherId = "cipher-local-ignored",
            revisionDate = T1,
            service = BitwardenService(version = BitwardenService.VERSION),
            name = "Sealed login",
            notes = "notes",
            favorite = false,
            reprompt = BitwardenCipher.RepromptType.None,
            type = BitwardenCipher.Type.Login,
            login = BitwardenCipher.Login(
                username = "user",
                password = "password",
                uris = listOf(BitwardenCipher.Login.Uri(uri = "https://example.com")),
            ),
            fields = listOf(
                BitwardenCipher.Field(
                    name = "field",
                    value = "value",
                    type = BitwardenCipher.Field.Type.Text,
                ),
            ),
        )

        /** A decrypted bank account as the app keeps it, numbers with leading zeros included. */
        val BANK_ACCOUNT = BitwardenCipher(
            accountId = ACCOUNT_ID,
            cipherId = "cipher-local-ignored",
            revisionDate = T1,
            service = BitwardenService(version = BitwardenService.VERSION),
            name = "Sealed bank account",
            notes = "notes",
            favorite = false,
            reprompt = BitwardenCipher.RepromptType.None,
            type = BitwardenCipher.Type.BankAccount,
            bankAccount = TEST_BANK_ACCOUNT,
        )

        /** A decrypted driver's license as the app keeps it. */
        val DRIVERS_LICENSE = BitwardenCipher(
            accountId = ACCOUNT_ID,
            cipherId = "cipher-local-ignored",
            revisionDate = T1,
            service = BitwardenService(version = BitwardenService.VERSION),
            name = "Sealed driver's license",
            notes = "notes",
            favorite = false,
            reprompt = BitwardenCipher.RepromptType.None,
            type = BitwardenCipher.Type.DriversLicense,
            driversLicense = TEST_DRIVERS_LICENSE,
        )

        /** A decrypted passport as the app keeps it. */
        val PASSPORT = BitwardenCipher(
            accountId = ACCOUNT_ID,
            cipherId = "cipher-local-ignored",
            revisionDate = T1,
            service = BitwardenService(version = BitwardenService.VERSION),
            name = "Sealed passport",
            notes = "notes",
            favorite = false,
            reprompt = BitwardenCipher.RepromptType.None,
            type = BitwardenCipher.Type.Passport,
            passport = TEST_PASSPORT,
        )
    }
}

/** Replaces the member [name] of a document. */
private fun CborValue.with(
    name: String,
    change: (CborValue.Map) -> CborValue,
): CborValue.Map = CborValue.Map(
    (this as CborValue.Map).entries.map { (key, value) ->
        key to if (key == CborValue.Text(name)) change(value as CborValue.Map) else value
    },
)

/** Sets the member of a document, in its place if it has one and at the end otherwise. */
private fun CborValue.plus(member: Pair<String, CborValue>): CborValue.Map {
    val key = CborValue.Text(member.first)
    val entries = (this as CborValue.Map).entries
    return CborValue.Map(
        if (entries.any { it.first == key }) {
            entries.map { if (it.first == key) key to member.second else it }
        } else {
            entries + (key to member.second)
        },
    )
}

private fun CborValue.member(name: String): CborValue.Map =
    requireNotNull((this as CborValue.Map)[name]) as CborValue.Map

/**
 * The captured v2 test account, as a user of the fake server: the
 * server sends its profile for the user of a [FullSyncFixture].
 */
@Suppress("TooManyFunctions")
private class V2Fixture(
    private val server: UploadTestServer,
) {
    /** The same user before the upgrade of the account: a 64-byte user key under the same master key. */
    val legacy = createFullSyncFixture(server)

    val database: Database get() = legacy.database
    val base64Service get() = legacy.base64Service

    val profile: ProfileEntity = legacy.profile.copy(
        // The master key wraps the user key as a legacy value, also in a v2 account.
        key = legacy.codec.seal(
            plainText = base64Service.decode(BitwardenV2TestVectors.ACCOUNT_USER_KEY),
            key = legacy.masterKey,
            contentFormat = NativeBitwardenContentFormat.SYMMETRIC_KEY,
        ),
        privateKey = null,
        accountKeys = BitwardenV2TestVectors.accountKeys(securityVersion = 2),
    )
    val crypto: BitwardenAccountCrypto get() = legacy.cryptoOf(profile)

    /** The public key that the account signed, which wraps the keys of its organizations. */
    private val publicKeySpki: ByteArray = NativeCrypto.bitwarden
        .verifyAccountState(
            userKey = base64Service.decode(BitwardenV2TestVectors.ACCOUNT_USER_KEY),
            wrappedSigningKey = base64Service.decode(
                requireNotNull(BitwardenV2TestVectors.ACCOUNT_SIGNING_KEY_ENC_STRING.coseEncrypt0Base64OrNull()),
            ),
            signedPublicKey = base64Service.decode(BitwardenV2TestVectors.ACCOUNT_SIGNED_PUBLIC_KEY),
            signedSecurityState = base64Service.decode(BitwardenV2TestVectors.ACCOUNT_SECURITY_STATE),
        ).publicKeySpki

    init {
        server.profile = profile
    }

    /** Runs a sync. A failure of it is recorded in the meta of the account. */
    suspend fun sync() {
        runCatching { legacy.sync.invoke(legacy.user).invoke() }
    }

    fun addOrganizationKey(
        id: String,
        keyData: ByteArray,
    ) = legacy.addOrganizationKey(id, keyData)

    fun userEncryptor(organizationId: String? = null): FieldCrypto = crypto.encryptor(organizationId)

    fun userDecryptor(organizationId: String? = null): FieldCrypto = crypto.decryptor(organizationId)

    private fun itemKey(cipherKey: ByteArray) = BitwardenSymmetricKey.of(cipherKey)

    fun encryptString(
        value: String,
        organizationId: String? = null,
    ): String = userEncryptor(organizationId).transformString(value)

    /** An organization whose key the public key of the account wraps. */
    fun organizationEntity(
        id: String,
        keyData: ByteArray,
    ) = OrganizationEntity(
        id = id,
        key = "4." + base64Service.encodeToString(
            NativeCrypto.primitives.rsaOaepEncrypt(
                publicKeySpki = publicKeySpki,
                plaintext = keyData,
                hash = NativeRsaOaepHash.SHA_1,
            ),
        ),
        privateKey = null,
        name = "Organization",
        avatarColor = null,
        status = OrganizationUserStatusTypeEntity.Confirmed,
        type = OrganizationUserTypeEntity.User,
        enabled = true,
    )

    /** An item as an official client seals it: nothing but its key and its document. */
    fun sealedCipherEntity(
        id: String,
        cipher: BitwardenCipher? = null,
        document: CborValue = CipherBlob.build(requireNotNull(cipher)),
        revisionDate: Instant = T1,
    ): CipherEntity {
        val data = SealedCipherDocument.seal(
            document = document,
            codec = legacy.codec,
            itemKey = itemKey(CIPHER_KEY),
        )
        return CipherEntity(
            id = id,
            revisionDate = revisionDate,
            type = CipherTypeEntity.Login,
            key = userEncryptor()
                .transformKey(base64Service.encodeToString(CIPHER_KEY)),
            data = cipherDataOf(data),
        )
    }

    /** Opens the data of a cipher that the app sent. */
    fun openSealedData(
        data: String,
        cipherKey: ByteArray = CIPHER_KEY,
    ): CborValue = SealedCipherDocument.open(
        data = assertIs<SealedCipherDataEntity>(cipherDataOf(data)),
        codec = legacy.codec,
        itemKey = itemKey(cipherKey),
    )

    fun insertLocal(cipher: BitwardenCipher) = legacy.insertLocal(cipher)

    fun savedCiphers(): List<BitwardenCipher> = legacy.savedCiphers()

    fun savedCipher(remoteId: String): BitwardenCipher = legacy.savedCipher(remoteId)

    fun savedProfileOrNull(): BitwardenProfile? =
        database.profileQueries.getByAccountId(ACCOUNT_ID).executeAsOneOrNull()?.data_

    fun savedProfile(): BitwardenProfile = assertNotNull(savedProfileOrNull())

    fun lastSyncResult(): BitwardenMeta.LastSyncResult? =
        database.metaQueries.getByAccountId(ACCOUNT_ID).executeAsOneOrNull()?.data_?.lastSyncResult

    fun assertSyncSucceeded() {
        val result = lastSyncResult()
        assertIs<BitwardenMeta.LastSyncResult.Success>(result, result.toString())
    }
}
