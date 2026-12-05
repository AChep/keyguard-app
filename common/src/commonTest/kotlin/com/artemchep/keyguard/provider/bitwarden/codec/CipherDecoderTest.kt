package com.artemchep.keyguard.provider.bitwarden.codec

import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.crypto.NativeCipherEncryptor
import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenSymmetricKey
import com.artemchep.keyguard.provider.bitwarden.crypto.EncStringCodec
import com.artemchep.keyguard.provider.bitwarden.crypto.FieldDecryptor
import com.artemchep.keyguard.provider.bitwarden.entity.CipherEntity
import com.artemchep.keyguard.provider.bitwarden.entity.CipherTypeEntity
import com.artemchep.keyguard.provider.bitwarden.entity.FieldEntity
import com.artemchep.keyguard.provider.bitwarden.entity.FieldTypeEntity
import com.artemchep.keyguard.provider.bitwarden.entity.LinkedIdTypeEntity
import com.artemchep.keyguard.provider.bitwarden.entity.LoginEntity
import com.artemchep.keyguard.provider.bitwarden.entity.PasswordHistoryEntity
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class CipherDecoderTest {
    @Test
    fun `nested object data response maps pascal-case canonical payload`() {
        val entity = cipherEntityFromJson(
            type = CipherTypeEntity.Login,
            extraJson = """,
                "Data": {
                  "Name": "Data Cipher",
                  "Notes": "Data Notes",
                  "Fields": [
                    {
                      "Type": 0,
                      "Name": "Security question",
                      "Value": "First school",
                      "LinkedId": 101
                    }
                  ],
                  "PasswordHistory": [
                    {
                      "Password": "old-password",
                      "LastUsedDate": "2023-12-31T00:00:00Z"
                    }
                  ],
                  "Uris": [
                    {
                      "Uri": "https://example.com",
                      "UriChecksum": "uri-checksum",
                      "Match": 0
                    }
                  ],
                  "Username": "login-user",
                  "Password": "login-password",
                  "PasswordRevisionDate": "2024-01-02T00:00:00Z",
                  "Totp": "totp-secret",
                  "Fido2Credentials": [
                    {
                      "CredentialId": "credential-id",
                      "KeyType": "public-key",
                      "KeyAlgorithm": "ECDSA",
                      "KeyCurve": "P-256",
                      "KeyValue": "key-value",
                      "RpId": "example.com",
                      "RpName": "Example",
                      "Counter": "1",
                      "UserHandle": "user-handle",
                      "UserName": "fido-user",
                      "UserDisplayName": "Fido User",
                      "Discoverable": "true",
                      "CreationDate": "2024-01-03T00:00:00Z"
                    }
                  ]
                }
            """,
        )

        val cipher = decode(entity)

        assertEquals("Data Cipher", cipher.name)
        assertEquals("Data Notes", cipher.notes)
        assertEquals(
            BitwardenCipher.Field(
                type = BitwardenCipher.Field.Type.Text,
                name = "Security question",
                value = "First school",
                linkedId = BitwardenCipher.Field.LinkedId.Login_Password,
            ),
            cipher.fields.single(),
        )
        assertEquals(
            BitwardenCipher.Login.PasswordHistory(
                password = "old-password",
                lastUsedDate = Instant.parse("2023-12-31T00:00:00Z"),
            ),
            cipher.passwordHistory.single(),
        )

        val login = assertNotNull(cipher.login)
        assertEquals("login-user", login.username)
        assertEquals("login-password", login.password)
        assertEquals(Instant.parse("2024-01-02T00:00:00Z"), login.passwordRevisionDate)
        assertEquals("totp-secret", login.totp)
        assertEquals(
            BitwardenCipher.Login.Uri(
                uri = "https://example.com",
                uriChecksumBase64 = "uri-checksum",
                match = BitwardenCipher.Login.Uri.MatchType.Domain,
            ),
            login.uris.single(),
        )
        assertEquals("credential-id", login.fido2Credentials.single().credentialId)
        assertEquals("example.com", login.fido2Credentials.single().rpId)
        assertEquals(Instant.parse("2024-01-03T00:00:00Z"), login.fido2Credentials.single().creationDate)
    }

    @Test
    fun `string data response maps camel-case canonical payload`() {
        val data = """
                {
                  "name": "String Data Cipher",
                  "notes": "String Data Notes",
                  "fields": [
                    {
                      "type": 1,
                      "name": "Secret question",
                      "value": "Second school"
                    }
                  ],
                  "passwordHistory": [
                    {
                      "password": "string-old-password",
                      "lastUsedDate": "2024-01-04T00:00:00Z"
                    }
                  ],
                  "uris": [
                    {
                      "uri": "https://string.example.com",
                      "uriChecksum": "string-uri-checksum",
                      "match": 1
                    }
                  ],
                  "username": "string-user",
                  "password": "string-password",
                  "passwordRevisionDate": "2024-01-05T00:00:00Z",
                  "totp": "string-totp-secret"
                }
            """.trimIndent()
        val entity = cipherEntityFromJson(
            type = CipherTypeEntity.Login,
            extraJson = """,
                "data": ${json.encodeToString(data)}
            """,
        )

        val cipher = decode(entity)

        assertEquals("String Data Cipher", cipher.name)
        assertEquals("String Data Notes", cipher.notes)
        assertEquals(
            BitwardenCipher.Field(
                type = BitwardenCipher.Field.Type.Hidden,
                name = "Secret question",
                value = "Second school",
                linkedId = null,
            ),
            cipher.fields.single(),
        )
        assertEquals(
            BitwardenCipher.Login.PasswordHistory(
                password = "string-old-password",
                lastUsedDate = Instant.parse("2024-01-04T00:00:00Z"),
            ),
            cipher.passwordHistory.single(),
        )

        val login = assertNotNull(cipher.login)
        assertEquals("string-user", login.username)
        assertEquals("string-password", login.password)
        assertEquals(Instant.parse("2024-01-05T00:00:00Z"), login.passwordRevisionDate)
        assertEquals("string-totp-secret", login.totp)
        assertEquals(
            BitwardenCipher.Login.Uri(
                uri = "https://string.example.com",
                uriChecksumBase64 = "string-uri-checksum",
                match = BitwardenCipher.Login.Uri.MatchType.Host,
            ),
            login.uris.single(),
        )
    }

    @Test
    fun `data payload takes precedence over legacy expanded fields`() {
        val entity = cipherEntityFromJson(
            type = CipherTypeEntity.Login,
            extraJson = """,
                "Name": "Legacy Cipher",
                "Notes": "Legacy Notes",
                "Fields": [
                  {
                    "Type": 0,
                    "Name": "Legacy field",
                    "Value": "Legacy value"
                  }
                ],
                "PasswordHistory": [
                  {
                    "Password": "legacy-password",
                    "LastUsedDate": "2024-01-01T00:00:00Z"
                  }
                ],
                "Login": {
                  "Username": "legacy-user",
                  "Password": "legacy-password"
                },
                "Data": {
                  "Name": "Data Cipher",
                  "Username": "data-user"
                }
            """,
        )

        val cipher = decode(entity)

        assertEquals("Data Cipher", cipher.name)
        assertNull(cipher.notes)
        assertTrue(cipher.fields.isEmpty())
        assertTrue(cipher.passwordHistory.isEmpty())
        assertEquals("data-user", assertNotNull(cipher.login).username)
        assertNull(assertNotNull(cipher.login).password)
    }

    @Test
    fun `legacy-only response still decodes expanded fields`() {
        val entity = cipherEntity(
            type = CipherTypeEntity.Login,
            name = "Legacy Cipher",
            notes = "Legacy Notes",
            fields = listOf(
                FieldEntity(
                    type = FieldTypeEntity.Linked,
                    name = "Legacy linked",
                    linkedId = LinkedIdTypeEntity.Login_Username,
                ),
            ),
            passwordHistory = listOf(
                PasswordHistoryEntity(
                    password = "legacy-password",
                    lastUsedDate = TEST_INSTANT,
                ),
            ),
            login = LoginEntity(
                username = "legacy-user",
                password = "legacy-password",
            ),
        )

        val cipher = decode(entity)

        assertEquals("Legacy Cipher", cipher.name)
        assertEquals("Legacy Notes", cipher.notes)
        assertEquals(BitwardenCipher.Field.Type.Linked, cipher.fields.single().type)
        assertEquals(BitwardenCipher.Field.LinkedId.Login_Username, cipher.fields.single().linkedId)
        assertEquals("legacy-password", cipher.passwordHistory.single().password)
        assertEquals("legacy-user", assertNotNull(cipher.login).username)
    }

    @Test
    fun `malformed data payload falls back to legacy expanded fields`() {
        val entity = cipherEntityFromJson(
            type = CipherTypeEntity.Login,
            extraJson = """,
                "Name": "Legacy Cipher",
                "Notes": "Legacy Notes",
                "Login": {
                  "Username": "legacy-user",
                  "Password": "legacy-password"
                },
                "Data": "{not-json"
            """,
        )

        val cipher = decode(entity)

        assertEquals("Legacy Cipher", cipher.name)
        assertEquals("Legacy Notes", cipher.notes)
        assertEquals("legacy-user", assertNotNull(cipher.login).username)
        assertEquals("legacy-password", assertNotNull(cipher.login).password)
    }

    @Test
    fun `identity data response maps server username field`() {
        val entity = cipherEntityFromJson(
            type = CipherTypeEntity.Identity,
            extraJson = """,
                "data": {
                  "Name": "Identity Cipher",
                  "FirstName": "Ada",
                  "LastName": "Lovelace",
                  "Username": "ada-user",
                  "PassportNumber": "P123"
                }
            """,
        )

        val cipher = decode(entity)

        assertEquals("Identity Cipher", cipher.name)
        val identity = assertNotNull(cipher.identity)
        assertEquals("Ada", identity.firstName)
        assertEquals("Lovelace", identity.lastName)
        assertEquals("ada-user", identity.username)
        assertEquals("P123", identity.passportNumber)
    }

    @Test
    fun `legacy bank account members decode as text`() {
        val entity = cipherEntityFromJson(
            type = CipherTypeEntity.BankAccount,
            extraJson = """,
                "name": "Bank Cipher",
                "bankAccount": {
                  "bankName": "Fixture Savings Bank",
                  "nameOnAccount": "Fixture Holder",
                  "accountType": "certificateOfDeposit",
                  "accountNumber": "0001234567",
                  "routingNumber": "110000000",
                  "branchNumber": "0007",
                  "pin": "0042",
                  "swiftCode": "FIXTGB2LXXX",
                  "iban": "GB82WEST12345698765432",
                  "bankContactPhone": "+1 555 0199"
                }
            """,
        )

        val cipher = decode(entity)

        assertEquals(BitwardenCipher.Type.BankAccount, cipher.type)
        assertEquals("Bank Cipher", cipher.name)
        assertEquals(BANK_ACCOUNT, cipher.bankAccount)
    }

    @Test
    fun `bank account data response maps pascal-case payload`() {
        val entity = cipherEntityFromJson(
            type = CipherTypeEntity.BankAccount,
            extraJson = """,
                "Name": "Legacy Cipher",
                "BankAccount": {
                  "BankName": "Legacy Bank"
                },
                "Data": {
                  "Name": "Bank Cipher",
                  "BankName": "Fixture Savings Bank",
                  "NameOnAccount": "Fixture Holder",
                  "AccountType": "certificateOfDeposit",
                  "AccountNumber": "0001234567",
                  "RoutingNumber": "110000000",
                  "BranchNumber": "0007",
                  "Pin": "0042",
                  "SwiftCode": "FIXTGB2LXXX",
                  "Iban": "GB82WEST12345698765432",
                  "BankContactPhone": "+1 555 0199"
                }
            """,
        )

        val cipher = decode(entity)

        assertEquals(BitwardenCipher.Type.BankAccount, cipher.type)
        assertEquals("Bank Cipher", cipher.name)
        assertEquals(BANK_ACCOUNT, cipher.bankAccount)
        // The members of a bank account belong to it only.
        assertNull(cipher.login)
        assertNull(cipher.identity)
    }

    @Test
    fun `decrypts a captured driver's license`() {
        val decrypted = decryptCaptured(
            cipherJson = DRIVERS_LICENSE_CIPHER_JSON,
            cipherKey = DRIVERS_LICENSE_CIPHER_KEY,
        )

        assertEquals(BitwardenCipher.Type.DriversLicense, decrypted.type)
        assertEquals("Fixture driver's license", decrypted.name)
        assertEquals("Fixture license notes", decrypted.notes)
        assertEquals(
            BitwardenCipher.DriversLicense(
                firstName = "Fixture",
                middleName = "Middle",
                lastName = "Holder",
                dateOfBirth = "1990-02-03",
                licenseNumber = "D0012345",
                issuingCountry = "NL",
                issuingState = "Noord-Holland",
                issueDate = "2021-04-05",
                expirationDate = "2031-04-05",
                issuingAuthority = "Fixture Licensing Office",
                licenseClass = "B",
            ),
            decrypted.driversLicense,
        )
    }

    @Test
    fun `legacy driver's license members decode as text`() {
        val entity = cipherEntityFromJson(
            type = CipherTypeEntity.DriversLicense,
            extraJson = """,
                "name": "License Cipher",
                "driversLicense": {
                  "firstName": "Fixture",
                  "middleName": "Middle",
                  "lastName": "Holder",
                  "dateOfBirth": "1990-02-03",
                  "licenseNumber": "0012345",
                  "issuingCountry": "NL",
                  "issuingState": "Noord-Holland",
                  "issueDate": "05/04/2021",
                  "expirationDate": "2031-04-05",
                  "issuingAuthority": "Fixture Licensing Office",
                  "licenseClass": "B"
                }
            """,
        )

        val cipher = decode(entity)

        assertEquals(BitwardenCipher.Type.DriversLicense, cipher.type)
        assertEquals("License Cipher", cipher.name)
        assertEquals(DRIVERS_LICENSE, cipher.driversLicense)
    }

    @Test
    fun `driver's license data response maps pascal-case payload`() {
        val entity = cipherEntityFromJson(
            type = CipherTypeEntity.DriversLicense,
            extraJson = """,
                "Name": "Legacy Cipher",
                "DriversLicense": {
                  "FirstName": "Legacy"
                },
                "Data": {
                  "Name": "License Cipher",
                  "FirstName": "Fixture",
                  "MiddleName": "Middle",
                  "LastName": "Holder",
                  "DateOfBirth": "1990-02-03",
                  "LicenseNumber": "0012345",
                  "IssuingCountry": "NL",
                  "IssuingState": "Noord-Holland",
                  "IssueDate": "05/04/2021",
                  "IssuingAuthority": "Fixture Licensing Office",
                  "ExpirationDate": "2031-04-05",
                  "LicenseClass": "B"
                }
            """,
        )

        val cipher = decode(entity)

        assertEquals(BitwardenCipher.Type.DriversLicense, cipher.type)
        assertEquals("License Cipher", cipher.name)
        assertEquals(DRIVERS_LICENSE, cipher.driversLicense)
        // The names and the license number of a driver's license belong to it only.
        assertNull(cipher.login)
        assertNull(cipher.identity)
    }

    @Test
    fun `driver's license data response leaves out missing members`() {
        val entity = cipherEntityFromJson(
            type = CipherTypeEntity.DriversLicense,
            extraJson = """,
                "Data": {
                  "Name": "License Cipher",
                  "LicenseNumber": "0012345"
                }
            """,
        )

        val cipher = decode(entity)

        assertEquals(BitwardenCipher.DriversLicense(licenseNumber = "0012345"), cipher.driversLicense)
    }

    @Test
    fun `decrypts a captured passport`() {
        val decrypted = decryptCaptured(
            cipherJson = PASSPORT_CIPHER_JSON,
            cipherKey = PASSPORT_CIPHER_KEY,
        )

        assertEquals(BitwardenCipher.Type.Passport, decrypted.type)
        assertEquals("Fixture passport", decrypted.name)
        assertEquals("Fixture passport notes", decrypted.notes)
        assertEquals(
            BitwardenCipher.Passport(
                surname = "Holder",
                givenName = "Fixture",
                dateOfBirth = "1988-07-09",
                sex = "X",
                birthPlace = "Fixture City",
                nationality = "Dutch",
                issuingCountry = "NL",
                passportNumber = "0F1234567",
                passportType = "P",
                nationalIdentificationNumber = "000123456",
                issuingAuthority = "Fixture Passport Office",
                issueDate = "2022-06-07",
                expirationDate = "2032-06-07",
            ),
            decrypted.passport,
        )
    }

    @Test
    fun `legacy passport members decode as text`() {
        val entity = cipherEntityFromJson(
            type = CipherTypeEntity.Passport,
            extraJson = """,
                "name": "Passport Cipher",
                "passport": {
                  "surname": "Holder",
                  "givenName": "Fixture",
                  "dateOfBirth": "1988-07-09",
                  "sex": "X",
                  "birthPlace": "Fixture City",
                  "nationality": "Dutch",
                  "issuingCountry": "NL",
                  "passportNumber": "0F1234567",
                  "passportType": "P",
                  "nationalIdentificationNumber": "000123456",
                  "issuingAuthority": "Fixture Passport Office",
                  "issueDate": "07/06/2022",
                  "expirationDate": "2032-06-07"
                }
            """,
        )

        val cipher = decode(entity)

        assertEquals(BitwardenCipher.Type.Passport, cipher.type)
        assertEquals("Passport Cipher", cipher.name)
        assertEquals(PASSPORT, cipher.passport)
    }

    @Test
    fun `passport data response maps pascal-case payload`() {
        val entity = cipherEntityFromJson(
            type = CipherTypeEntity.Passport,
            extraJson = """,
                "Name": "Legacy Cipher",
                "Passport": {
                  "Surname": "Legacy"
                },
                "Data": {
                  "Name": "Passport Cipher",
                  "Surname": "Holder",
                  "GivenName": "Fixture",
                  "DateOfBirth": "1988-07-09",
                  "Sex": "X",
                  "BirthPlace": "Fixture City",
                  "Nationality": "Dutch",
                  "PassportNumber": "0F1234567",
                  "PassportType": "P",
                  "IssuingCountry": "NL",
                  "IssuingAuthority": "Fixture Passport Office",
                  "IssueDate": "07/06/2022",
                  "ExpirationDate": "2032-06-07",
                  "NationalIdentificationNumber": "000123456"
                }
            """,
        )

        val cipher = decode(entity)

        assertEquals(BitwardenCipher.Type.Passport, cipher.type)
        assertEquals("Passport Cipher", cipher.name)
        assertEquals(PASSPORT, cipher.passport)
        // The passport number of a passport belongs to it only.
        assertNull(cipher.identity)
        assertNull(cipher.driversLicense)
    }

    @Test
    fun `passport data response leaves out missing members`() {
        val entity = cipherEntityFromJson(
            type = CipherTypeEntity.Passport,
            extraJson = """,
                "Data": {
                  "Name": "Passport Cipher",
                  "PassportNumber": "0F1234567"
                }
            """,
        )

        val cipher = decode(entity)

        assertEquals(BitwardenCipher.Passport(passportNumber = "0F1234567"), cipher.passport)
    }
}

/** A driver's license with every member, a non-ISO date and a number with leading zeros included. */
private val DRIVERS_LICENSE = BitwardenCipher.DriversLicense(
    firstName = "Fixture",
    middleName = "Middle",
    lastName = "Holder",
    dateOfBirth = "1990-02-03",
    licenseNumber = "0012345",
    issuingCountry = "NL",
    issuingState = "Noord-Holland",
    issueDate = "05/04/2021",
    expirationDate = "2031-04-05",
    issuingAuthority = "Fixture Licensing Office",
    licenseClass = "B",
)

/*
 * A driver's license of send-v1@keyguard.test, an account that is not v2, captured from the
 * pinned Lite server, see server/bw/lite/README.md. Its members are type 2 EncStrings under the
 * cipher key of the item.
 */

/** The cipher key of [DRIVERS_LICENSE_CIPHER_JSON], unwrapped from its `key` by the user key. */
private const val DRIVERS_LICENSE_CIPHER_KEY =
    "PY5bhgAmysUzv677czPiv8oydRDwtcFYfCv6vu7a+fKXVwWoVt0V0zMnfxzXptbGs1plStXAwPkHMWNxZohJNQ=="

/**
 * The driver's license as the server syncs it, without its wrapped `key` and its `data`, which
 * repeats the members.
 */
private val DRIVERS_LICENSE_CIPHER_JSON = """
    {
      "id": "1792e6a9-102c-4477-909c-b50400dc6e66",
      "organizationId": null,
      "folderId": null,
      "type": 7,
      "name": "2.WiAjxbGtHSiWF8cu1IFmAA==|bOxJrVK92GPG+kBAaViodel3sPN8p3ONa2KzUEajuGU=|BzD3EIklyqe+LQYR2mgolLuzPEQXdV755wum/wV6kZ0=",
      "notes": "2.ZvOzohCszsLk+QMJ6y0tEg==|19HeFF8Qm+Ut5FHsr0YSNsR61rggXJAwQFkBGjNiTMA=|ska8woroNlOdjRjYnVVMmpcmhk/Xp/3S6tkJOqgBb8w=",
      "driversLicense": {
        "firstName": "2.rEBoSWbPCAMy/V0h/e+/fg==|1rmCTOGvZek/HIgYt6OjDg==|Xo6NNHewvh3JROFz8aoBcXh+8h/n+Vr1pS2AJdS8chg=",
        "middleName": "2.lrHmwC6ZasrKAb2ZNj80iA==|+dEDeL1caZH4J3ZkbpsUPw==|6TLQfNrf2r14XEd5HQ3DyYFVtyO1GiOBp2HDlr9Z7jY=",
        "lastName": "2.Yt94+N0gOMkgwudqoAd1yw==|lGlJoVmw+GgFgH92/trdFA==|Opvfm+3w95zZw3QphHIsGqM3r7VIK89Meb5UVFJRZ1c=",
        "dateOfBirth": "2.nLl0Hk0ZNJ9jj3V+x9nZCw==|DxLu6xkB0J9rp14qzrCSdQ==|Qc09aTRr7yfIIkpkfm1/QlmyF3cL07+coMu+qSGzpog=",
        "licenseNumber": "2.ExkrgJi3Mgw+eAFwJuA+kw==|eqjyknRT96jwZW85n4YpGg==|oQC4GB2S4+xaMdZZuMpAraXq2SdvbHFzlXd1Me8ezzg=",
        "issuingCountry": "2.GT24SxsN4zCrC3lrGWGpuA==|8E96uqG5MSVFPmb1EjM0pQ==|LVmgCsSekHcBcNFB1OUpaYEWnT+oZmrhY+bP/qos0bw=",
        "issuingState": "2.odQf4/O/ZST3C5YGOVUj/A==|zyq1li3xetUDlsdPaySZxw==|x4KhZDmWj8EDcjjbHaCMO8GH7a3d3IL/2XKfqZZxaEY=",
        "issueDate": "2.POGZ1TywV4yBnhx7wFqPtQ==|5xpGy+cBurRCRr+h2+RDUw==|MDgOR8qDxU763J4TLfmF/dJjTmIa9J7La9PCLQKyGHE=",
        "issuingAuthority": "2.0D10r0aTVpYmgGa4gbNtgg==|9YClXGmufb7kLekONrQ8pVBi65ylYhoR6ZlLCtQoT14=|jvpQ7xEn5ey2BmCCcvvEvvUQO5DEZhP6XzeiU+DEhnI=",
        "expirationDate": "2.XgB9LLtTh1vPGfObYLaoGg==|I6AZC+iLUKPjLqP8rM0KgA==|g6GPkZRW/S2MDXTnM4lcm0huqBp5mKN+bMOpr6Nw1pI=",
        "licenseClass": "2.X4RH7QW9QrOB4YEb1V/DaQ==|LV7m4guw/E/tHqGNAxFKRQ==|xFQ0f2CbfBtlbTGHQ5MX0TaNtJGbaybC+Wzubm704iI="
      },
      "fields": [],
      "favorite": false,
      "reprompt": 0,
      "revisionDate": "2026-11-16T13:22:33.9285163Z",
      "creationDate": "2026-11-16T13:22:33.9285163Z"
    }
""".trimIndent()

/** A passport with every member, a non-ISO date and numbers with leading zeros included. */
private val PASSPORT = BitwardenCipher.Passport(
    surname = "Holder",
    givenName = "Fixture",
    dateOfBirth = "1988-07-09",
    sex = "X",
    birthPlace = "Fixture City",
    nationality = "Dutch",
    issuingCountry = "NL",
    passportNumber = "0F1234567",
    passportType = "P",
    nationalIdentificationNumber = "000123456",
    issuingAuthority = "Fixture Passport Office",
    issueDate = "07/06/2022",
    expirationDate = "2032-06-07",
)

/*
 * A passport of send-v1@keyguard.test, an account that is not v2, captured from the pinned Lite
 * server like the driver's license above.
 */

/** The cipher key of [PASSPORT_CIPHER_JSON], unwrapped from its `key` by the user key. */
private const val PASSPORT_CIPHER_KEY =
    "EBXZ1G3PlqPuYvh3bsXwFASDnGmmodNSkAchYoNXrOmRsarlcMI7aBtcip2p3SvvYKdLfeaSfesKCD4xN3mj4A=="

/**
 * The passport as the server syncs it, without its wrapped `key` and its `data`, which repeats
 * the members.
 */
private val PASSPORT_CIPHER_JSON = """
    {
      "id": "fe0b473e-8570-44cf-82da-b5050099b0dd",
      "organizationId": null,
      "folderId": null,
      "type": 8,
      "name": "2.bC62WKhUVA9FkD1ohOk0pA==|4IGNF0ZIvfxz7PoKtfb3T0Uhv6q1w7OAg0priIKNSBo=|umRv7eH43Oplh2+Zvk0xGfYVFHfOxeS79X0wfmQh8BM=",
      "notes": "2.5XhdaB/F6xcsr4P4UGJxPw==|MKMJrYMnozYzwAls0AYtjR6XCI1RTFEwlYNak9ybRKk=|Bc6GYMdYnRB0+/da+IQwJWU4Dy5zT9C+JBAm2xzUrw0=",
      "passport": {
        "surname": "2.cU2xBUqFXprVCQJCBkhbyw==|myL+Zd1pUPUd3fM8q1t9eA==|DWvcJl5AkjsN5ubK5y7tSqcUyZbv5SKhExVHFHq47Qs=",
        "givenName": "2.QIpaeOlC5aI6+k7dm3dARw==|Aa7WhPZOmyll/6+qUJf2ug==|hVjS91SEVJ7uZcbZBwKhlmMRQ7Njv19gS9XNyLSLIoE=",
        "dateOfBirth": "2.H7gxHakr++25H5CSgT0VZg==|5ucNGecjL1kqiv4FaVjSdQ==|eJzSr7mzrQCcEnFF8/vHo9u7xH68zHkHKL2fI6JFs2k=",
        "sex": "2.tscxR+6fg39jicisbO1/eQ==|wsqec8lmNNag+O1UDTz+fA==|BqsPvAe5/MIq+MNj/sYYnFs0HVEm8g4BvIliHM9xTcM=",
        "birthPlace": "2.YiCri7z6z5GnIbDRMWeo3g==|iQtsUnTB2v9Ptt0dylO//A==|w+ZtoNp6ke5bV8XKBtFp7HTgGHeTBWLcbBZRFBGCUhc=",
        "nationality": "2.VJeeBY1k/vGlgcZWW/Pmow==|w3GA42XGA6UNPFz8t/w8Nw==|ITU1DN3KM/SErU3vxxT80jUydWTSzl1/9GQa6/NWPFQ=",
        "passportNumber": "2.thD1M54JCn+hEOJivxB7uw==|LYXWY8tpkwF/ESi1VvWGjg==|mGOySYPhwoav/zDBB8Eobnp9OHHdgyJ0ecrMYIcVtjg=",
        "passportType": "2.XHo3L8HzO4HEw5q5O6HIXw==|ZvfdvsJgrXkN+90tvm9hcw==|2jp1WVScEOGl4IfWD9eHM6aBEeacDeTYlUm8x79pQ54=",
        "issuingCountry": "2.SehzHYKU1XMMEqZ3hMI8Fw==|jMZ/7u1YGwPHjn+h9E4mGQ==|Ocl7mBe1+M24/0amwdTC5nwPrVAaXObDbMaREZ7NdNA=",
        "issuingAuthority": "2.63SjlvUFh9QnLYc3vqj1cg==|vBvtylBLHx+nxc6Bo1XIPnIC5CMgrQaWgSWiYpPgqZs=|KwUkUUdvfWRWozeRe/ai+Yob6X8sA7N2kMXfRlCOuME=",
        "issueDate": "2.qDIERlOhL9hkqmE1uRyjqw==|TvUhihUsq8OKT4skucpO3Q==|QZ9eC49c6B3umpzvqJKWbfyOyowXmZuC91d1X5RCwHM=",
        "expirationDate": "2.1EkK7xhXdYXCb1oFDnsKIA==|g6H7ffS3hrDN8CpzczR3aA==|rjN8Pefz4YjCW5SbzUg5BXsz4AJw0JkZtAwAGeIP46Y=",
        "nationalIdentificationNumber": "2.n3k7FpynYKXxkrZKYAD0ng==|5TGLNOzus/oh1OK5XOnicw==|/YGl+LGQ4M4C1+DcgKVOlSNQheLkTgRA8lQP5YkUSI0="
      },
      "fields": [],
      "favorite": false,
      "reprompt": 0,
      "revisionDate": "2026-11-17T09:19:34.2803684Z",
      "creationDate": "2026-11-17T09:19:34.2803684Z"
    }
""".trimIndent()

/** A bank account with every member, numbers with leading zeros included. */
private val BANK_ACCOUNT = BitwardenCipher.BankAccount(
    bankName = "Fixture Savings Bank",
    nameOnAccount = "Fixture Holder",
    accountType = "certificateOfDeposit",
    accountNumber = "0001234567",
    routingNumber = "110000000",
    branchNumber = "0007",
    pin = "0042",
    swiftCode = "FIXTGB2LXXX",
    iban = "GB82WEST12345698765432",
    bankContactPhone = "+1 555 0199",
)

private val TEST_INSTANT = Instant.parse("2024-01-01T00:00:00Z")

private fun decode(entity: CipherEntity): BitwardenCipher =
    BitwardenCipher.encrypted(
        accountId = "account-1",
        cipherId = "cipher-local-1",
        folderId = entity.folderId,
        entity = entity,
    )

/** Decodes the captured [cipherJson] and decrypts it with its unwrapped [cipherKey]. */
private fun decryptCaptured(
    cipherJson: String,
    cipherKey: String,
): BitwardenCipher {
    val cipher = decode(json.decodeFromString<CipherEntity>(cipherJson))
    val base64Service = Base64ServiceImpl()
    val codec = EncStringCodec(
        cipherEncryptor = NativeCipherEncryptor(
            cryptoGenerator = NativeCryptoGenerator(),
            base64Service = base64Service,
        ),
        base64Service = base64Service,
    )
    val key = BitwardenSymmetricKey.of(base64Service.decode(cipherKey))
    return cipher.decrypt(
        item = FieldDecryptor(codec, key),
        global = FieldDecryptor(codec, key),
    )
}

private fun cipherEntity(
    type: CipherTypeEntity,
    name: String? = null,
    notes: String? = null,
    fields: List<FieldEntity>? = null,
    passwordHistory: List<PasswordHistoryEntity>? = null,
    login: LoginEntity? = null,
) = CipherEntity(
    id = "cipher-remote-1",
    revisionDate = TEST_INSTANT,
    type = type,
    name = name,
    notes = notes,
    fields = fields,
    passwordHistory = passwordHistory,
    login = login,
)

private fun cipherEntityFromJson(
    type: CipherTypeEntity,
    extraJson: String,
) = json.decodeFromString<CipherEntity>(
    """
    {
      "id": "cipher-remote-1",
      "revisionDate": "$TEST_INSTANT",
      "type": ${type.int}
      $extraJson
    }
    """.trimIndent(),
)

private val json = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    isLenient = true
}
