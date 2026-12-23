package com.artemchep.keyguard.provider.bitwarden.sync.v2

import com.artemchep.keyguard.common.exception.ApiException
import com.artemchep.keyguard.common.model.DMeta
import com.artemchep.keyguard.common.model.SyncRecovery
import com.artemchep.keyguard.common.service.editor.DraftTarget
import com.artemchep.keyguard.common.service.editor.EditorDraftStore
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenMeta
import com.artemchep.keyguard.core.store.bitwarden.BitwardenSend
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.provider.bitwarden.ServerEnv
import com.artemchep.keyguard.provider.bitwarden.codec.transform
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenSymmetricKey
import com.artemchep.keyguard.provider.bitwarden.crypto.FieldCrypto
import com.artemchep.keyguard.provider.bitwarden.crypto.transformKey
import com.artemchep.keyguard.provider.bitwarden.entity.CipherEntity
import com.artemchep.keyguard.provider.bitwarden.entity.CipherTypeEntity
import com.artemchep.keyguard.provider.bitwarden.entity.CollectionEntity
import com.artemchep.keyguard.provider.bitwarden.entity.FolderEntity
import com.artemchep.keyguard.provider.bitwarden.entity.request.CipherRequest
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

@Suppress("TooManyFunctions", "LargeClass")
class SyncByBitwardenTokenV2IntegrationTest {
    @Test
    fun `full sync orchestrates folders ciphers collections organizations and sends in one run`() = runTest {
        val server = UploadTestServer()
        server.revisionDate = "rev-all-entities"
        val fixture = createFullSyncFixture(server)
        val organizationKey = ByteArray(64) { index -> (index + 31).toByte() }
        val organization =
            fixture.organizationEntity(
                id = "organization-remote-1",
                keyData = organizationKey,
                name = "Engineering",
            )
        fixture.addOrganizationKey(
            id = organization.id,
            keyData = organizationKey,
        )
        server.profile = fixture.profile.copy(organizations = listOf(organization))
        server.seedFolder(
            FolderEntity(
                id = "folder-remote-1",
                name = fixture.encryptUserString("Remote folder"),
                revisionDate = T1,
            ),
        )
        server.seedCollection(
            CollectionEntity(
                id = "collection-remote-1",
                organizationId = organization.id,
                name = fixture.encryptOrganizationString(
                    organizationId = organization.id,
                    value = "Engineering vault",
                ),
                externalId = null,
                readOnly = true,
                hidePasswords = false,
            ),
        )

        fixture.sync.invoke(fixture.user).invoke()

        val logMessages = fixture.logRepository.messages()
        assertTrue(
            listOf(
                "Syncing folder entities.",
                "Syncing cipher entities.",
                "Syncing collection entities.",
                "Syncing organization entities.",
                "Syncing send entities.",
            ).all { it in logMessages },
        )
        assertTrue(logMessages.any { it.contains("sync_response_received account_id=$ACCOUNT_ID") })
        assertTrue(logMessages.any { it.contains("entity_plan_built entity=folders") })
        assertTrue(logMessages.any { it.contains("entity_plan_built entity=ciphers") })
        assertEquals(
            listOf(HttpMethod.Get to "/api/accounts/revision-date", HttpMethod.Get to "/api/sync"),
            server.requests.map { it.method to it.path },
        )
        assertEquals(
            listOf("no-cache, no-store", "no-cache, no-store"),
            server.requests
                .filter { it.path == "/api/accounts/revision-date" || it.path == "/api/sync" }
                .map { it.cacheControl },
        )
        assertEquals(
            listOf("Remote folder"),
            fixture.database.folderQueries
                .getByAccountId(ACCOUNT_ID)
                .executeAsList()
                .map { it.data_.name },
        )
        assertEquals(
            listOf("Engineering vault"),
            fixture.database.collectionQueries
                .getByAccountId(ACCOUNT_ID)
                .executeAsList()
                .map { it.data_.name },
        )
        val savedOrganization =
            fixture.database.organizationQueries
                .getByAccountId(ACCOUNT_ID)
                .executeAsList()
                .single()
                .data_
        assertEquals("Engineering", savedOrganization.name)
        assertEquals(fixture.base64Service.encodeToString(organizationKey), savedOrganization.keyBase64)
        val meta =
            fixture.database.metaQueries
                .getByAccountId(ACCOUNT_ID)
                .executeAsOne()
                .data_
        assertIs<BitwardenMeta.LastSyncResult.Success>(meta.lastSyncResult)
        assertEquals("rev-all-entities", meta.lastServerRevisionDate)
    }

    @Test
    fun `full sync resolves cipher folder references to local folders and converges`() = runTest {
        val server = UploadTestServer()
        server.revisionDate = "rev-foldered-ciphers-1"
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        server.seedFolder(
            FolderEntity(
                id = "folder-remote-1",
                name = fixture.encryptUserString("Remote folder"),
                revisionDate = T1,
            ),
        )
        server.seedCipher(
            fixture.encryptedCipherEntity(remoteId = "cipher-remote-1")
                .copy(folderId = "folder-remote-1"),
        )
        server.seedCipher(
            fixture.encryptedCipherEntity(remoteId = "cipher-remote-2")
                .copy(folderId = "folder-remote-missing"),
        )

        fixture.sync.invoke(fixture.user).invoke()

        val localFolder =
            fixture.database.folderQueries
                .getByAccountId(ACCOUNT_ID)
                .executeAsList()
                .single()
                .data_
        assertEquals("folder-remote-1", localFolder.service.remote?.id)
        assertNotEquals("folder-remote-1", localFolder.folderId)
        val ciphersByRemoteId =
            fixture.database.cipherQueries
                .getByAccountId(ACCOUNT_ID)
                .executeAsList()
                .map { it.data_ }
                .associateBy { it.service.remote?.id }
        assertEquals(
            localFolder.folderId,
            ciphersByRemoteId.getValue("cipher-remote-1").folderId,
        )
        assertNull(ciphersByRemoteId.getValue("cipher-remote-2").folderId)

        // A repeated sync with unchanged server content must not plan
        // any cipher work: an unresolvable server folder reference used
        // to re-trigger a local refresh on every sync.
        server.revisionDate = "rev-foldered-ciphers-2"
        fixture.sync.invoke(fixture.user).invoke()

        val cipherPlans =
            fixture.logRepository.messages()
                .filter { it.contains("entity_plan_built entity=ciphers") }
        assertEquals(2, cipherPlans.size)
        assertTrue(
            cipherPlans.last().contains("total_actions=0"),
            "Expected a no-op cipher plan, got: ${cipherPlans.last()}",
        )
    }

    @Test
    fun `sync skips unknown cipher types and preserves existing local copies`() = runTest {
        val server = UploadTestServer()
        server.revisionDate = "rev-unknown-ciphers"
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        val preservedCipher =
            testCipher(
                localId = "cipher-local-preserved",
                remoteId = "cipher-unknown-existing",
                localRevisionDate = T0,
                remoteRevisionDate = T0,
                attachments = emptyList(),
            ).copy(
                name = "Preserved Cipher",
                notes = "Local content",
            )
        fixture.database.cipherQueries.insert(
            cipherId = preservedCipher.cipherId,
            accountId = preservedCipher.accountId,
            folderId = preservedCipher.folderId,
            data = preservedCipher,
            updatedAt = preservedCipher.revisionDate,
        )
        val profileJson = UploadTestServer.json.encodeToString(server.profile)
        server.syncResponseOverride =
            """
            {
              "profile": $profileJson,
              "folders": [],
              "ciphers": [
                {
                  "id": "cipher-unknown-new",
                  "type": 999,
                  "revisionDate": "2024-01-01T00:00:01Z",
                  "name": "Ignored new cipher"
                },
                {
                  "id": "cipher-unknown-existing",
                  "type": 999,
                  "revisionDate": "2024-01-01T00:00:02Z",
                  "name": "Ignored existing cipher"
                }
              ],
              "collections": [],
              "sends": []
            }
            """.trimIndent()

        fixture.sync.invoke(fixture.user).invoke()

        assertEquals(
            listOf(HttpMethod.Get to "/api/accounts/revision-date", HttpMethod.Get to "/api/sync"),
            server.requests.map { it.method to it.path },
        )
        val savedCiphers =
            fixture.database.cipherQueries
                .getByAccountId(ACCOUNT_ID)
                .executeAsList()
                .map { it.data_ }
        assertEquals(listOf("cipher-local-preserved"), savedCiphers.map { it.cipherId })
        val savedCipher = savedCiphers.single()
        assertEquals("Preserved Cipher", savedCipher.name)
        assertEquals("Local content", savedCipher.notes)
        assertEquals("cipher-unknown-existing", savedCipher.service.remote?.id)

        val logMessages = fixture.logRepository.messages()
        assertTrue(
            logMessages.any { message ->
                message.contains("unknown_cipher_types_skipped") &&
                    message.contains("count=2") &&
                    message.contains("cipher-unknown-existing") &&
                    message.contains("cipher-unknown-new")
            },
        )
        assertTrue(
            logMessages.any { message ->
                message.contains("entity_plan_built entity=ciphers") &&
                    message.contains("local_count=0") &&
                    message.contains("server_count=0") &&
                    message.contains("total_actions=0")
            },
        )
    }

    @Test
    fun `sync stores bank accounts and still skips the types after them`() = runTest {
        val server = UploadTestServer()
        server.revisionDate = "rev-bank-accounts"
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        val preservedCipher =
            testCipher(
                localId = "cipher-local-preserved",
                remoteId = "cipher-future",
                localRevisionDate = T0,
                remoteRevisionDate = T0,
                attachments = emptyList(),
            ).copy(
                name = "Preserved Cipher",
                notes = "Local content",
            )
        fixture.insertLocal(preservedCipher)
        server.syncResponseOverride = syncResponseWithFutureType(
            profileJson = UploadTestServer.json.encodeToString(server.profile),
            cipherJson = UploadTestServer.json.encodeToString(
                fixture.bankAccountEntity(remoteId = "cipher-bank"),
            ),
        )

        fixture.sync.invoke(fixture.user).invoke()

        val savedCiphers = fixture.savedCiphers().associateBy { it.service.remote?.id }
        assertEquals(setOf("cipher-bank", "cipher-future"), savedCiphers.keys)
        val savedBankAccount = savedCiphers.getValue("cipher-bank")
        assertEquals(BitwardenCipher.Type.BankAccount, savedBankAccount.type)
        assertEquals("Bank account", savedBankAccount.name)
        assertEquals(TEST_BANK_ACCOUNT, savedBankAccount.bankAccount)
        assertNull(savedBankAccount.service.error)
        // A type after the bank account is still skipped.
        assertEquals(preservedCipher, savedCiphers.getValue("cipher-future"))
        assertTrue(
            fixture.logRepository.messages().any { message ->
                message.contains("unknown_cipher_types_skipped") &&
                    message.contains("count=1") &&
                    message.contains("cipher-future")
            },
        )
    }

    @Test
    fun `an organized bank account is pushed with all of its members`() = runTest {
        val server = UploadTestServer()
        server.revisionDate = "rev-bank-account-1"
        server.cipherPutAppliesRequestBody = true
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        server.seedCipher(fixture.bankAccountEntity(remoteId = "cipher-bank"))
        fixture.sync.invoke(fixture.user).invoke()
        val synced = fixture.savedCipher("cipher-bank")
        // The user marks the item as a favorite.
        fixture.insertLocal(synced.copy(revisionDate = T3, favorite = true))
        server.requests.clear()

        server.revisionDate = "rev-bank-account-2"
        fixture.sync.invoke(fixture.user).invoke()

        val request = server.requests.single { it.method == HttpMethod.Put }
        assertEquals("/api/ciphers/cipher-bank", request.path)
        val body = UploadTestServer.json.decodeFromString<CipherRequest>(request.body)
        assertEquals(CipherTypeEntity.BankAccount, body.type)
        assertTrue(body.favorite)
        assertEquals(TEST_BANK_ACCOUNT, fixture.decryptBankAccount(body))
        // The server keeps what it got, and so does the app.
        val saved = fixture.savedCipher("cipher-bank")
        assertNull(saved.service.error)
        assertTrue(saved.favorite)
        assertEquals(TEST_BANK_ACCOUNT, saved.bankAccount)
    }

    @Test
    fun `an edited bank account is pushed with all of its members`() = runTest {
        val server = UploadTestServer()
        server.revisionDate = "rev-bank-account-1"
        server.cipherPutAppliesRequestBody = true
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        server.seedCipher(fixture.bankAccountEntity(remoteId = "cipher-bank"))
        fixture.sync.invoke(fixture.user).invoke()
        val synced = fixture.savedCipher("cipher-bank")
        // The user changes two of the members.
        val edited = TEST_BANK_ACCOUNT.copy(pin = "9876", iban = "DE89370400440532013000")
        fixture.insertLocal(synced.copy(revisionDate = T3, bankAccount = edited))
        server.requests.clear()

        server.revisionDate = "rev-bank-account-2"
        fixture.sync.invoke(fixture.user).invoke()

        val request = server.requests.single { it.method == HttpMethod.Put }
        assertEquals("/api/ciphers/cipher-bank", request.path)
        val body = UploadTestServer.json.decodeFromString<CipherRequest>(request.body)
        assertEquals(CipherTypeEntity.BankAccount, body.type)
        assertEquals(edited, fixture.decryptBankAccount(body))
        val saved = fixture.savedCipher("cipher-bank")
        assertNull(saved.service.error)
        assertEquals(edited, saved.bankAccount)
    }

    @Test
    fun `a new bank account is created with all of its members`() = runTest {
        val server = UploadTestServer()
        server.revisionDate = "rev-bank-account-new"
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        // A copy of a bank account: an item that the server does not have yet.
        fixture.insertLocal(
            BitwardenCipher(
                accountId = ACCOUNT_ID,
                cipherId = "cipher-local-bank",
                revisionDate = T2,
                service = BitwardenService(version = BitwardenService.VERSION),
                name = "Bank account",
                notes = null,
                favorite = false,
                reprompt = BitwardenCipher.RepromptType.None,
                type = BitwardenCipher.Type.BankAccount,
                bankAccount = TEST_BANK_ACCOUNT,
            ),
        )

        fixture.sync.invoke(fixture.user).invoke()

        val request = server.requests.single { it.method == HttpMethod.Post && it.path == "/api/ciphers/" }
        val json = UploadTestServer.json.parseToJsonElement(request.body).jsonObject
        assertEquals(JsonPrimitive(6), json["type"])
        assertTrue("bankAccount" in json)
        val body = UploadTestServer.json.decodeFromString<CipherRequest>(request.body)
        assertEquals(TEST_BANK_ACCOUNT, fixture.decryptBankAccount(body))
        val saved = fixture.savedCipher("cipher-created-1")
        assertEquals("cipher-local-bank", saved.cipherId)
        assertNull(saved.service.error)
        assertEquals(BitwardenCipher.Type.BankAccount, saved.type)
        assertEquals(TEST_BANK_ACCOUNT, saved.bankAccount)
    }

    @Test
    fun `sync stores driver's licenses and still skips the types after them`() = runTest {
        val server = UploadTestServer()
        server.revisionDate = "rev-drivers-licenses"
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        val preservedCipher =
            testCipher(
                localId = "cipher-local-preserved",
                remoteId = "cipher-future",
                localRevisionDate = T0,
                remoteRevisionDate = T0,
                attachments = emptyList(),
            ).copy(
                name = "Preserved Cipher",
                notes = "Local content",
            )
        fixture.insertLocal(preservedCipher)
        server.syncResponseOverride = syncResponseWithFutureType(
            profileJson = UploadTestServer.json.encodeToString(server.profile),
            cipherJson = UploadTestServer.json.encodeToString(
                fixture.driversLicenseEntity(remoteId = "cipher-license"),
            ),
        )

        fixture.sync.invoke(fixture.user).invoke()

        val savedCiphers = fixture.savedCiphers().associateBy { it.service.remote?.id }
        assertEquals(setOf("cipher-license", "cipher-future"), savedCiphers.keys)
        val savedDriversLicense = savedCiphers.getValue("cipher-license")
        assertEquals(BitwardenCipher.Type.DriversLicense, savedDriversLicense.type)
        assertEquals("Driver's license", savedDriversLicense.name)
        assertEquals(TEST_DRIVERS_LICENSE, savedDriversLicense.driversLicense)
        assertNull(savedDriversLicense.service.error)
        // A type after the driver's license is still skipped.
        assertEquals(preservedCipher, savedCiphers.getValue("cipher-future"))
        assertTrue(
            fixture.logRepository.messages().any { message ->
                message.contains("unknown_cipher_types_skipped") &&
                    message.contains("count=1") &&
                    message.contains("cipher-future")
            },
        )
    }

    @Test
    fun `an organized driver's license is pushed with all of its members`() = runTest {
        val server = UploadTestServer()
        server.revisionDate = "rev-drivers-license-1"
        server.cipherPutAppliesRequestBody = true
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        server.seedCipher(fixture.driversLicenseEntity(remoteId = "cipher-license"))
        fixture.sync.invoke(fixture.user).invoke()
        val synced = fixture.savedCipher("cipher-license")
        // The user marks the item as a favorite.
        fixture.insertLocal(synced.copy(revisionDate = T3, favorite = true))
        server.requests.clear()

        server.revisionDate = "rev-drivers-license-2"
        fixture.sync.invoke(fixture.user).invoke()

        val request = server.requests.single { it.method == HttpMethod.Put }
        assertEquals("/api/ciphers/cipher-license", request.path)
        val body = UploadTestServer.json.decodeFromString<CipherRequest>(request.body)
        assertEquals(CipherTypeEntity.DriversLicense, body.type)
        assertTrue(body.favorite)
        assertEquals(TEST_DRIVERS_LICENSE, fixture.decryptDriversLicense(body))
        // The server keeps what it got, and so does the app.
        val saved = fixture.savedCipher("cipher-license")
        assertNull(saved.service.error)
        assertTrue(saved.favorite)
        assertEquals(TEST_DRIVERS_LICENSE, saved.driversLicense)
    }

    @Test
    fun `an edited driver's license is pushed with all of its members`() = runTest {
        val server = UploadTestServer()
        server.revisionDate = "rev-drivers-license-1"
        server.cipherPutAppliesRequestBody = true
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        server.seedCipher(fixture.driversLicenseEntity(remoteId = "cipher-license"))
        fixture.sync.invoke(fixture.user).invoke()
        val synced = fixture.savedCipher("cipher-license")
        // The user changes every member, one date to a non-ISO text.
        val edited = BitwardenCipher.DriversLicense(
            firstName = "Jane",
            middleName = "Ann",
            lastName = "Roe",
            dateOfBirth = "1990-02-03",
            licenseNumber = "0099999",
            issuingCountry = "CA",
            issuingState = "ON",
            issueDate = "03/04/2021",
            expirationDate = "2031-04-03",
            issuingAuthority = "ServiceOntario",
            licenseClass = "G",
        )
        fixture.insertLocal(synced.copy(revisionDate = T3, driversLicense = edited))
        server.requests.clear()

        server.revisionDate = "rev-drivers-license-2"
        fixture.sync.invoke(fixture.user).invoke()

        val request = server.requests.single { it.method == HttpMethod.Put }
        assertEquals("/api/ciphers/cipher-license", request.path)
        val body = UploadTestServer.json.decodeFromString<CipherRequest>(request.body)
        assertEquals(CipherTypeEntity.DriversLicense, body.type)
        assertEquals(edited, fixture.decryptDriversLicense(body))
        val saved = fixture.savedCipher("cipher-license")
        assertNull(saved.service.error)
        assertEquals(edited, saved.driversLicense)
    }

    @Test
    fun `a new driver's license is created with all of its members`() = runTest {
        val server = UploadTestServer()
        server.revisionDate = "rev-drivers-license-new"
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        // A copy of a driver's license: an item that the server does not have yet.
        fixture.insertLocal(
            BitwardenCipher(
                accountId = ACCOUNT_ID,
                cipherId = "cipher-local-license",
                revisionDate = T2,
                service = BitwardenService(version = BitwardenService.VERSION),
                name = "Driver's license",
                notes = null,
                favorite = false,
                reprompt = BitwardenCipher.RepromptType.None,
                type = BitwardenCipher.Type.DriversLicense,
                driversLicense = TEST_DRIVERS_LICENSE,
            ),
        )

        fixture.sync.invoke(fixture.user).invoke()

        val request = server.requests.single { it.method == HttpMethod.Post && it.path == "/api/ciphers/" }
        val json = UploadTestServer.json.parseToJsonElement(request.body).jsonObject
        assertEquals(JsonPrimitive(7), json["type"])
        assertTrue("driversLicense" in json)
        val body = UploadTestServer.json.decodeFromString<CipherRequest>(request.body)
        assertEquals(TEST_DRIVERS_LICENSE, fixture.decryptDriversLicense(body))
        val saved = fixture.savedCipher("cipher-created-1")
        assertEquals("cipher-local-license", saved.cipherId)
        assertNull(saved.service.error)
        assertEquals(BitwardenCipher.Type.DriversLicense, saved.type)
        assertEquals(TEST_DRIVERS_LICENSE, saved.driversLicense)
    }

    @Test
    fun `sync stores passports and still skips the types after them`() = runTest {
        val server = UploadTestServer()
        server.revisionDate = "rev-passports"
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        val preservedCipher =
            testCipher(
                localId = "cipher-local-preserved",
                remoteId = "cipher-future",
                localRevisionDate = T0,
                remoteRevisionDate = T0,
                attachments = emptyList(),
            ).copy(
                name = "Preserved Cipher",
                notes = "Local content",
            )
        fixture.insertLocal(preservedCipher)
        server.syncResponseOverride = syncResponseWithFutureType(
            profileJson = UploadTestServer.json.encodeToString(server.profile),
            cipherJson = UploadTestServer.json.encodeToString(
                fixture.passportEntity(remoteId = "cipher-passport"),
            ),
        )

        fixture.sync.invoke(fixture.user).invoke()

        val savedCiphers = fixture.savedCiphers().associateBy { it.service.remote?.id }
        assertEquals(setOf("cipher-passport", "cipher-future"), savedCiphers.keys)
        val savedPassport = savedCiphers.getValue("cipher-passport")
        assertEquals(BitwardenCipher.Type.Passport, savedPassport.type)
        assertEquals("Passport", savedPassport.name)
        assertEquals(TEST_PASSPORT, savedPassport.passport)
        assertNull(savedPassport.service.error)
        // A type after the passport is still skipped.
        assertEquals(preservedCipher, savedCiphers.getValue("cipher-future"))
        assertTrue(
            fixture.logRepository.messages().any { message ->
                message.contains("unknown_cipher_types_skipped") &&
                    message.contains("count=1") &&
                    message.contains("cipher-future")
            },
        )
    }

    @Test
    fun `an organized passport is pushed with all of its members`() = runTest {
        val server = UploadTestServer()
        server.revisionDate = "rev-passport-1"
        server.cipherPutAppliesRequestBody = true
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        server.seedCipher(fixture.passportEntity(remoteId = "cipher-passport"))
        fixture.sync.invoke(fixture.user).invoke()
        val synced = fixture.savedCipher("cipher-passport")
        // The user marks the item as a favorite.
        fixture.insertLocal(synced.copy(revisionDate = T3, favorite = true))
        server.requests.clear()

        server.revisionDate = "rev-passport-2"
        fixture.sync.invoke(fixture.user).invoke()

        val request = server.requests.single { it.method == HttpMethod.Put }
        assertEquals("/api/ciphers/cipher-passport", request.path)
        val body = UploadTestServer.json.decodeFromString<CipherRequest>(request.body)
        assertEquals(CipherTypeEntity.Passport, body.type)
        assertTrue(body.favorite)
        assertEquals(TEST_PASSPORT, fixture.decryptPassport(body))
        // The server keeps what it got, and so does the app.
        val saved = fixture.savedCipher("cipher-passport")
        assertNull(saved.service.error)
        assertTrue(saved.favorite)
        assertEquals(TEST_PASSPORT, saved.passport)
    }

    @Test
    fun `an edited passport is pushed with all of its members`() = runTest {
        val server = UploadTestServer()
        server.revisionDate = "rev-passport-1"
        server.cipherPutAppliesRequestBody = true
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        server.seedCipher(fixture.passportEntity(remoteId = "cipher-passport"))
        fixture.sync.invoke(fixture.user).invoke()
        val synced = fixture.savedCipher("cipher-passport")
        // The user changes every member, one date to a non-ISO text.
        val edited = BitwardenCipher.Passport(
            surname = "Roe",
            givenName = "Jane",
            dateOfBirth = "1991-03-04",
            sex = "F",
            birthPlace = "Toronto",
            nationality = "Canadian",
            issuingCountry = "CA",
            passportNumber = "P0975318",
            passportType = "PD",
            nationalIdentificationNumber = "0042",
            issuingAuthority = "Passport Canada",
            issueDate = "04/03/2023",
            expirationDate = "2033-03-04",
        )
        fixture.insertLocal(synced.copy(revisionDate = T3, passport = edited))
        server.requests.clear()

        server.revisionDate = "rev-passport-2"
        fixture.sync.invoke(fixture.user).invoke()

        val request = server.requests.single { it.method == HttpMethod.Put }
        assertEquals("/api/ciphers/cipher-passport", request.path)
        val body = UploadTestServer.json.decodeFromString<CipherRequest>(request.body)
        assertEquals(CipherTypeEntity.Passport, body.type)
        assertEquals(edited, fixture.decryptPassport(body))
        val saved = fixture.savedCipher("cipher-passport")
        assertNull(saved.service.error)
        assertEquals(edited, saved.passport)
    }

    @Test
    fun `a new passport is created with all of its members`() = runTest {
        val server = UploadTestServer()
        server.revisionDate = "rev-passport-new"
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        // A copy of a passport: an item that the server does not have yet.
        fixture.insertLocal(
            BitwardenCipher(
                accountId = ACCOUNT_ID,
                cipherId = "cipher-local-passport",
                revisionDate = T2,
                service = BitwardenService(version = BitwardenService.VERSION),
                name = "Passport",
                notes = null,
                favorite = false,
                reprompt = BitwardenCipher.RepromptType.None,
                type = BitwardenCipher.Type.Passport,
                passport = TEST_PASSPORT,
            ),
        )

        fixture.sync.invoke(fixture.user).invoke()

        val request = server.requests.single { it.method == HttpMethod.Post && it.path == "/api/ciphers/" }
        val json = UploadTestServer.json.parseToJsonElement(request.body).jsonObject
        assertEquals(JsonPrimitive(8), json["type"])
        assertTrue("passport" in json)
        val body = UploadTestServer.json.decodeFromString<CipherRequest>(request.body)
        assertEquals(TEST_PASSPORT, fixture.decryptPassport(body))
        val saved = fixture.savedCipher("cipher-created-1")
        assertEquals("cipher-local-passport", saved.cipherId)
        assertNull(saved.service.error)
        assertEquals(BitwardenCipher.Type.Passport, saved.type)
        assertEquals(TEST_PASSPORT, saved.passport)
    }

    @Test
    fun `sync skips unknown send types and preserves existing local copies`() = runTest {
        val server = UploadTestServer()
        server.revisionDate = "rev-unknown-sends"
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        val preservedSend =
            testSend(
                localId = "send-local-preserved",
                remoteId = "send-unknown-existing",
                localRevisionDate = T0,
                remoteRevisionDate = T0,
                file = BitwardenSend.File(
                    id = "unused",
                    fileName = "unused",
                ),
            ).copy(
                name = "Preserved Send",
                type = BitwardenSend.Type.Text,
                file = null,
                text = BitwardenSend.Text(text = "Local content"),
            )
        fixture.database.sendQueries.insert(
            accountId = preservedSend.accountId,
            sendId = preservedSend.sendId,
            data = preservedSend,
        )
        server.syncResponseOverride = unknownSendsSyncResponse(
            profileJson = UploadTestServer.json.encodeToString(server.profile),
        )

        fixture.sync.invoke(fixture.user).invoke()

        assertEquals(
            listOf(HttpMethod.Get to "/api/accounts/revision-date", HttpMethod.Get to "/api/sync"),
            server.requests.map { it.method to it.path },
        )
        val savedSends =
            fixture.database.sendQueries
                .getByAccountId(ACCOUNT_ID)
                .executeAsList()
                .map { it.data_ }
        assertEquals(listOf(preservedSend), savedSends)

        val logMessages = fixture.logRepository.messages()
        assertTrue(
            logMessages.any { message ->
                message.contains("unknown_send_types_skipped") &&
                    message.contains("count=2") &&
                    message.contains("send-unknown-existing") &&
                    message.contains("send-unknown-new")
            },
        )
        assertTrue(
            logMessages.any { message ->
                message.contains("entity_plan_built entity=sends") &&
                    message.contains("local_count=0") &&
                    message.contains("server_count=0") &&
                    message.contains("total_actions=0")
            },
        )
    }

    @Test
    fun `pending Send edits refresh despite an unchanged account revision`() = runTest {
        val server = UploadTestServer()
        server.revisionDate = "stable"
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        val db = fixture.database
        val store = EditorDraftStore(UploadTestVaultDatabaseManager(db))

        suspend fun syncPaths(): List<String> {
            server.requests.clear()
            fixture.sync(fixture.user)()
            return server.requests.map { it.path }
        }

        val full = listOf("/api/accounts/revision-date", "/api/sync")
        val skipped = full.take(1)
        assertEquals(full, syncPaths())
        for (recovering in listOf(false, true)) {
            // The server has deleted the Send without changing its revision endpoint.
            val send = testSend("local", "remote", T0, T0, BitwardenSend.File(id = "file", fileName = "file"))
            db.sendQueries.insert(accountId = ACCOUNT_ID, sendId = send.sendId, data = send)
            val target = DraftTarget(ACCOUNT_ID, "File:file", sendId = send.sendId)
            val empty = requireNotNull(store.open(target, null))
            empty.release()
            assertEquals(skipped, syncPaths())
            val draft = requireNotNull(store.open(target, null))
            if (recovering) {
                draft.checkpoint("edited")
                draft.release()
            }
            assertEquals(full, syncPaths())
            assertNull(db.sendQueries.getBySendId(send.sendId).executeAsOneOrNull())
            draft.discard()
            assertEquals(skipped, syncPaths())
        }
    }

    @Test
    fun `sync stores item sends with their item and never pushes them`() = runTest {
        val server = UploadTestServer()
        server.revisionDate = "rev-item-sends"
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        val item = sharedLogin()
        val readable = fixture.itemSendEntity(
            id = "send-item",
            name = "Readable item send",
            item = item,
        )
        val unreadable = fixture.itemSendEntity(
            id = "send-item-unreadable",
            name = "Unreadable item send",
            item = item,
        ).let { entity ->
            entity.copy(
                data = entity.data?.copy(
                    data = JsonPrimitive("""{"format_version":99}"""),
                ),
            )
        }
        server.seedSend(readable)
        server.seedSend(unreadable)

        fixture.sync.invoke(fixture.user).invoke()
        // A second sync finds nothing to change.
        server.revisionDate = "rev-item-sends-2"
        fixture.sync.invoke(fixture.user).invoke()

        assertTrue(server.requests.all { it.method == HttpMethod.Get })
        val savedSends =
            fixture.database.sendQueries
                .getByAccountId(ACCOUNT_ID)
                .executeAsList()
                .map { it.data_ }
                .associateBy { it.service.remote?.id }
        val savedReadable = savedSends.getValue("send-item")
        assertEquals(BitwardenSend.Type.Item, savedReadable.type)
        assertEquals("Readable item send", savedReadable.name)
        assertEquals("cipher-shared", savedReadable.item?.itemId)
        assertEquals("Shared login", savedReadable.item?.cipher?.name)
        assertEquals("shared-password", savedReadable.item?.cipher?.login?.password)
        val savedUnreadable = savedSends.getValue("send-item-unreadable")
        assertEquals(BitwardenSend.Type.Item, savedUnreadable.type)
        assertEquals("Unreadable item send", savedUnreadable.name)
        assertEquals("cipher-shared", savedUnreadable.item?.itemId)
        assertNull(savedUnreadable.item?.cipher)
    }

    @Test
    fun `a locally changed item send is never pushed`() = runTest {
        val server = UploadTestServer()
        server.revisionDate = "rev-item-send-changed"
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        server.seedSend(
            fixture.itemSendEntity(
                id = "send-item",
                name = "Item send",
                item = sharedLogin(),
            ),
        )
        fixture.sync.invoke(fixture.user).invoke()
        val synced = fixture.database.sendQueries
            .getByAccountId(ACCOUNT_ID)
            .executeAsList()
            .single()
            .data_
        // A local change makes the sync push the send.
        val changed = synced.copy(
            revisionDate = T1,
            name = "Changed locally",
        )
        fixture.database.sendQueries.insert(
            accountId = changed.accountId,
            sendId = changed.sendId,
            data = changed,
        )
        server.requests.clear()

        server.revisionDate = "rev-item-send-changed-2"
        // The refused push fails the sync, nothing reaches the server.
        assertFailsWith<IllegalStateException> {
            fixture.sync.invoke(fixture.user).invoke()
        }

        assertTrue(server.requests.all { it.method == HttpMethod.Get })
        val saved = fixture.database.sendQueries
            .getByAccountId(ACCOUNT_ID)
            .executeAsList()
            .single()
            .data_
        assertEquals(synced.item, saved.item)
        // The sync tried to push the send, and the guard refused it.
        assertTrue(saved.service.error != null)
    }

    @Test
    fun `sync preserves the account and asks for sign in only when the refresh grant is rejected`() = runTest {
        for ((error, recovery) in listOf(
            (HttpStatusCode.BadRequest to "invalid_grant") to SyncRecovery.SIGN_IN,
            (HttpStatusCode.Unauthorized to "unauthorized") to SyncRecovery.SIGN_IN,
            (HttpStatusCode.Forbidden to "forbidden") to SyncRecovery.SIGN_IN,
            (HttpStatusCode.BadRequest to "invalid_request") to SyncRecovery.RETRY,
        )) {
            val server = UploadTestServer()
            server.refreshError = error
            val fixture = createFullSyncFixture(server) { user ->
                user.copy(token = requireNotNull(user.token).copy(expirationDate = T1))
            }
            assertFailsWith<ApiException> { fixture.sync(fixture.user).invoke() }
            assertEquals(listOf("/identity/connect/token"), server.requests.map { it.path })
            assertEquals(fixture.user, fixture.savedUser())
            val meta = fixture.database.metaQueries.getByAccountId(ACCOUNT_ID)
                .executeAsOne().data_.toDomain()
            assertEquals(recovery, assertIs<DMeta.LastSyncResult.Failure>(meta.lastSyncResult).recovery)
        }
    }

    @Test
    fun `a delayed unauthorized response cannot sign out a freshly refreshed account`() = runTest {
        val server = UploadTestServer()
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        server.syncUnauthorizedTokens += requireNotNull(fixture.user.token).accessToken
        server.syncUnauthorizedTokens += server.refreshedAccessToken
        var requests = 0
        server.beforeResponse = { request ->
            if (request.path == "/api/sync" && ++requests == 2) {
                val current = fixture.savedUser()
                val newer = current.copy(token = requireNotNull(current.token).copy(accessToken = "newer"))
                fixture.database.accountQueries.insert(accountId = current.id, data = newer)
            }
        }
        assertFailsWith<ApiException> { fixture.sync(fixture.user).invoke() }
        assertEquals("newer", fixture.savedUser().token?.accessToken)
        assertNull(fixture.database.metaQueries.getByAccountId(ACCOUNT_ID).executeAsOneOrNull())
    }

    @Test
    fun `repeated unauthorized sync prompts sign in and the next successful sync clears the failure`() = runTest {
        val server = UploadTestServer()
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        server.syncUnauthorizedTokens += requireNotNull(fixture.user.token).accessToken
        server.syncUnauthorizedTokens += server.refreshedAccessToken

        assertFailsWith<ApiException> { fixture.sync(fixture.user).invoke() }

        fun lastResult() = fixture.database.metaQueries.getByAccountId(ACCOUNT_ID)
            .executeAsOne().data_.toDomain().lastSyncResult
        assertEquals(1, server.requests.count { it.path == "/identity/connect/token" })
        assertEquals(2, server.requests.count { it.path == "/api/sync" })
        assertEquals(SyncRecovery.SIGN_IN, assertIs<DMeta.LastSyncResult.Failure>(lastResult()).recovery)

        server.syncUnauthorizedTokens.clear()
        fixture.sync(fixture.savedUser()).invoke()
        assertIs<DMeta.LastSyncResult.Success>(lastResult())
    }

    @Test
    fun `queued sync reloads the account and keeps a routine refresh during download`() = runTest {
        val server = UploadTestServer()
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        val queued = fixture.user
        val login = queued.copy(loginGeneration = 1, token = requireNotNull(queued.token).copy(accessToken = "fresh"))
        val refreshed = login.copy(token = requireNotNull(login.token).copy(accessToken = "refreshed"))
        val database = fixture.database
        database.accountQueries.insert(accountId = login.id, data = login)
        server.beforeResponse = { request ->
            if (request.path == "/api/sync") {
                database.accountQueries.insert(accountId = login.id, data = refreshed)
            }
        }
        fixture.sync(queued).invoke()
        assertEquals("fresh", server.requests.single { it.path == "/api/sync" }.bearerToken())
        assertEquals(refreshed, fixture.savedUser())
        val meta = database.metaQueries.getByAccountId(login.id).executeAsOne().data_
        assertEquals(BitwardenMeta.LastSyncResult.Success, meta.lastSyncResult)
        assertEquals(server.revisionDate, meta.lastServerRevisionDate)
        database.accountQueries.deleteByAccountId(login.id)
        server.requests.clear()
        fixture.sync(queued).invoke()
        assertTrue(server.requests.isEmpty())
    }

    @Test
    fun `superseded sync cannot publish profile revision or completion after a new login`() = runTest {
        val server = UploadTestServer()
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        val active = fixture.user
        val newer = active.copy(
            loginGeneration = 1,
            token = requireNotNull(active.token).copy(accessToken = "new-login"),
        )
        server.beforeResponse = { request ->
            if (request.path == "/api/sync") {
                fixture.database.accountQueries.insert(accountId = active.id, data = newer)
            }
        }

        assertFailsWith<IllegalStateException> { fixture.sync.invoke(active).invoke() }
        assertEquals(newer, fixture.savedUser())
        assertEquals(null, fixture.database.profileQueries.getByAccountId(active.id).executeAsOneOrNull())
        assertEquals(null, fixture.database.metaQueries.getByAccountId(active.id).executeAsOneOrNull())
    }

    @Test
    fun `a certificate replacement during upload keeps the revision invalidated for verification`() = runTest {
        val server = UploadTestServer()
        val fixture = createFullSyncFixture(server)
        server.profile = fixture.profile
        server.seedCipher(fixture.bankAccountEntity(remoteId = "cipher-bank"))
        fixture.sync(fixture.user).invoke()
        val edited = fixture.savedCipher("cipher-bank").copy(revisionDate = T3, favorite = true)
        fixture.insertLocal(edited)
        val previous = fixture.user
        val certificate = ServerEnv.MutualTls.ImportedPkcs12("replacement")
        val replacement = previous.copy(env = previous.env.copy(mutualTls = certificate))
        val database = fixture.database
        fun meta() = database.metaQueries.getByAccountId(previous.id).executeAsOne().data_
        val invalidated = meta().copy(lastServerRevisionDate = null, lastSyncResult = null)
        server.beforeResponse = { request ->
            if (request.method == HttpMethod.Put) {
                database.accountQueries.insert(accountId = previous.id, data = replacement)
                database.metaQueries.insert(accountId = previous.id, data = invalidated)
            }
        }
        server.revisionDate = "new-revision"
        fixture.sync(previous).invoke()
        assertEquals(replacement, fixture.savedUser())
        assertEquals(invalidated, meta())
    }

    @Test
    fun `expired access token is refreshed before sync requests`() = runTest {
        val server = UploadTestServer()
        server.refreshedAccessToken = "access-token-refreshed-before-sync"
        val fixture =
            createFullSyncFixture(server) { user ->
                user.copy(
                    token =
                        requireNotNull(user.token).copy(
                            accessToken = "access-token-expired",
                            refreshToken = "refresh-token-expired",
                            expirationDate = Instant.parse("2000-01-01T00:00:00Z"),
                        ),
                )
            }
        server.profile = fixture.profile

        fixture.sync.invoke(fixture.user).invoke()

        assertEquals(
            listOf(
                HttpMethod.Post to "/identity/connect/token",
                HttpMethod.Get to "/api/accounts/revision-date",
                HttpMethod.Get to "/api/sync",
            ),
            server.requests.map { it.method to it.path },
        )
        assertEquals(
            listOf(
                "Bearer ${server.refreshedAccessToken}",
                "Bearer ${server.refreshedAccessToken}",
            ),
            server.requests
                .filter { it.path != "/identity/connect/token" }
                .map { it.authorization },
        )
        assertEquals(server.refreshedAccessToken, fixture.savedUser().token?.accessToken)
    }

    @Test
    fun `unauthorized response during sync refreshes token and retries full sync`() = runTest {
        val server = UploadTestServer()
        server.refreshedAccessToken = "access-token-refreshed-after-401"
        server.syncUnauthorizedTokens += "access-token-stale"
        val fixture =
            createFullSyncFixture(server) { user ->
                user.copy(
                    token =
                        requireNotNull(user.token).copy(
                            accessToken = "access-token-stale",
                            refreshToken = "refresh-token-stale",
                        ),
                )
            }
        server.profile = fixture.profile

        fixture.sync.invoke(fixture.user).invoke()

        assertEquals(
            listOf(
                HttpMethod.Get to "/api/accounts/revision-date",
                HttpMethod.Get to "/api/sync",
                HttpMethod.Post to "/identity/connect/token",
                HttpMethod.Get to "/api/accounts/revision-date",
                HttpMethod.Get to "/api/sync",
            ),
            server.requests.map { it.method to it.path },
        )
        assertEquals(
            listOf(
                "Bearer access-token-stale",
                "Bearer ${server.refreshedAccessToken}",
            ),
            server.requests
                .filter { it.path == "/api/sync" }
                .map { it.authorization },
        )
        assertEquals(server.refreshedAccessToken, fixture.savedUser().token?.accessToken)
    }
}

/** The bank account [TEST_BANK_ACCOUNT] of the user, as the server sends it. */
private fun FullSyncFixture.bankAccountEntity(remoteId: String): CipherEntity =
    testCipher(
        localId = "cipher-local-ignored",
        remoteId = remoteId,
        localRevisionDate = T1,
        remoteRevisionDate = T1,
        attachments = emptyList(),
    )
        .copy(
            name = "Bank account",
            type = BitwardenCipher.Type.BankAccount,
            secureNote = null,
            bankAccount = TEST_BANK_ACCOUNT,
            // Encrypt with the user key instead of an item key.
            keyBase64 = null,
        )
        .toEncryptedCipherEntity(
            crypto = crypto,
            base64Service = base64Service,
        )

/**
 * The decryptor of a cipher that the app sent: its item key, or the user
 * key if it has none.
 */
private fun FullSyncFixture.itemDecryptor(body: CipherRequest): FieldCrypto {
    val userCrypto = crypto.decryptor(crypto.keyring.userKey)
    return body.key
        ?.let { key -> BitwardenSymmetricKey.of(base64Service.decode(userCrypto.transformKey(key))) }
        ?.let { key -> crypto.decryptor(key) }
        ?: userCrypto
}

/** The bank account of a cipher that the app sent, decrypted. */
private fun FullSyncFixture.decryptBankAccount(body: CipherRequest): BitwardenCipher.BankAccount {
    val bankAccount = requireNotNull(body.bankAccount)
    return BitwardenCipher.BankAccount(
        bankName = bankAccount.bankName,
        nameOnAccount = bankAccount.nameOnAccount,
        accountType = bankAccount.accountType,
        accountNumber = bankAccount.accountNumber,
        routingNumber = bankAccount.routingNumber,
        branchNumber = bankAccount.branchNumber,
        pin = bankAccount.pin,
        swiftCode = bankAccount.swiftCode,
        iban = bankAccount.iban,
        bankContactPhone = bankAccount.bankContactPhone,
    ).transform(itemDecryptor(body))
}

/** The driver's license [TEST_DRIVERS_LICENSE] of the user, as the server sends it. */
private fun FullSyncFixture.driversLicenseEntity(remoteId: String): CipherEntity =
    testCipher(
        localId = "cipher-local-ignored",
        remoteId = remoteId,
        localRevisionDate = T1,
        remoteRevisionDate = T1,
        attachments = emptyList(),
    )
        .copy(
            name = "Driver's license",
            type = BitwardenCipher.Type.DriversLicense,
            secureNote = null,
            driversLicense = TEST_DRIVERS_LICENSE,
            // Encrypt with the user key instead of an item key.
            keyBase64 = null,
        )
        .toEncryptedCipherEntity(
            crypto = crypto,
            base64Service = base64Service,
        )

/** The driver's license of a cipher that the app sent, decrypted. */
private fun FullSyncFixture.decryptDriversLicense(body: CipherRequest): BitwardenCipher.DriversLicense {
    val driversLicense = requireNotNull(body.driversLicense)
    return BitwardenCipher.DriversLicense(
        firstName = driversLicense.firstName,
        middleName = driversLicense.middleName,
        lastName = driversLicense.lastName,
        dateOfBirth = driversLicense.dateOfBirth,
        licenseNumber = driversLicense.licenseNumber,
        issuingCountry = driversLicense.issuingCountry,
        issuingState = driversLicense.issuingState,
        issueDate = driversLicense.issueDate,
        expirationDate = driversLicense.expirationDate,
        issuingAuthority = driversLicense.issuingAuthority,
        licenseClass = driversLicense.licenseClass,
    ).transform(itemDecryptor(body))
}

/** The passport [TEST_PASSPORT] of the user, as the server sends it. */
private fun FullSyncFixture.passportEntity(remoteId: String): CipherEntity =
    testCipher(
        localId = "cipher-local-ignored",
        remoteId = remoteId,
        localRevisionDate = T1,
        remoteRevisionDate = T1,
        attachments = emptyList(),
    )
        .copy(
            name = "Passport",
            type = BitwardenCipher.Type.Passport,
            secureNote = null,
            passport = TEST_PASSPORT,
            // Encrypt with the user key instead of an item key.
            keyBase64 = null,
        )
        .toEncryptedCipherEntity(
            crypto = crypto,
            base64Service = base64Service,
        )

/** The passport of a cipher that the app sent, decrypted. */
private fun FullSyncFixture.decryptPassport(body: CipherRequest): BitwardenCipher.Passport {
    val passport = requireNotNull(body.passport)
    return BitwardenCipher.Passport(
        surname = passport.surname,
        givenName = passport.givenName,
        dateOfBirth = passport.dateOfBirth,
        sex = passport.sex,
        birthPlace = passport.birthPlace,
        nationality = passport.nationality,
        issuingCountry = passport.issuingCountry,
        passportNumber = passport.passportNumber,
        passportType = passport.passportType,
        nationalIdentificationNumber = passport.nationalIdentificationNumber,
        issuingAuthority = passport.issuingAuthority,
        issueDate = passport.issueDate,
        expirationDate = passport.expirationDate,
    ).transform(itemDecryptor(body))
}

/** A login that an item send copies. */
private fun sharedLogin() = BitwardenCipher(
    accountId = ACCOUNT_ID,
    cipherId = "cipher-shared",
    revisionDate = T0,
    service = BitwardenService(),
    name = "Shared login",
    notes = "Shared notes",
    favorite = false,
    reprompt = BitwardenCipher.RepromptType.None,
    type = BitwardenCipher.Type.Login,
    login = BitwardenCipher.Login(
        username = "shared-user",
        password = "shared-password",
        uris = emptyList(),
    ),
)

/**
 * A sync response with the item [cipherJson] and an item of the type after
 * the ones the app knows.
 */
private fun syncResponseWithFutureType(
    profileJson: String,
    cipherJson: String,
) = """
    {
      "profile": $profileJson,
      "folders": [],
      "ciphers": [
        $cipherJson,
        {
          "id": "cipher-future",
          "type": 9,
          "revisionDate": "2024-01-01T00:00:02Z",
          "name": "Ignored future item"
        }
      ],
      "collections": [],
      "sends": []
    }
""".trimIndent()

/**
 * A sync response with two Sends of types from the future.
 */
private fun unknownSendsSyncResponse(
    profileJson: String,
) = """
    {
      "profile": $profileJson,
      "folders": [],
      "ciphers": [],
      "collections": [],
      "sends": [
        {
          "id": "send-unknown-new",
          "accessId": "access-send-unknown-new",
          "type": 998,
          "authType": 0,
          "name": "Ignored new send",
          "data": {
            "encryptionVersion": 1,
            "data": "sealed",
            "metadata": { "itemId": "cipher-1" }
          },
          "key": "send-key",
          "accessCount": 0,
          "emails": "a@example.com",
          "disabled": false,
          "revisionDate": "2024-01-01T00:00:01Z",
          "deletionDate": "2024-01-08T00:00:00Z"
        },
        {
          "id": "send-unknown-existing",
          "accessId": "access-send-unknown-existing",
          "type": 999,
          "name": "Ignored existing send",
          "key": "send-key",
          "accessCount": 0,
          "disabled": false,
          "revisionDate": "2024-01-01T00:00:02Z",
          "deletionDate": "2024-01-08T00:00:00Z"
        }
      ]
    }
""".trimIndent()
