package com.artemchep.keyguard.provider.bitwarden.entity

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Instant

class BitwardenResponseEntityCompatibilityTest {
    @Test
    fun `cipher list decodes camel and pascal data keys`() {
        val camel = json.decodeFromString<CipherListEntity>(
            """
            {
              "data": [
                {
                  "id": "cipher-1",
                  "type": 2,
                  "revisionDate": "2024-01-01T00:00:00Z"
                }
              ]
            }
            """.trimIndent(),
        )
        val pascal = json.decodeFromString<CipherListEntity>(
            """
            {
              "Data": [
                {
                  "Id": "cipher-2",
                  "Type": 2,
                  "RevisionDate": "2024-01-01T00:00:00Z"
                }
              ]
            }
            """.trimIndent(),
        )

        assertEquals("cipher-1", camel.data.single().id)
        assertEquals("cipher-2", pascal.data.single().id)
    }

    @Test
    fun `cipher decodes unknown type as unknown`() {
        val entity = json.decodeFromString<CipherEntity>(
            """
            {
              "id": "cipher-unknown",
              "type": 999,
              "revisionDate": "2024-01-01T00:00:00Z"
            }
            """.trimIndent(),
        )

        assertEquals(CipherTypeEntity.Unknown, entity.type)
    }

    @Test
    fun `cipher decodes a bank account with camel and pascal keys`() {
        val camel = json.decodeFromString<CipherEntity>(
            """
            {
              "id": "cipher-bank",
              "type": 6,
              "revisionDate": "2024-01-01T00:00:00Z",
              "bankAccount": {
                "bankName": "Fixture Savings Bank",
                "accountNumber": "0001234567",
                "routingNumber": "110000000"
              }
            }
            """.trimIndent(),
        )
        val pascal = json.decodeFromString<CipherEntity>(
            """
            {
              "Id": "cipher-bank",
              "Type": 6,
              "RevisionDate": "2024-01-01T00:00:00Z",
              "BankAccount": {
                "BankName": "Fixture Savings Bank",
                "AccountNumber": "0001234567",
                "RoutingNumber": "110000000"
              }
            }
            """.trimIndent(),
        )

        val expected = BankAccountEntity(
            bankName = "Fixture Savings Bank",
            accountNumber = "0001234567",
            routingNumber = "110000000",
        )
        assertEquals(CipherTypeEntity.BankAccount, camel.type)
        assertEquals(expected, camel.bankAccount)
        assertEquals(CipherTypeEntity.BankAccount, pascal.type)
        assertEquals(expected, pascal.bankAccount)
    }

    @Test
    fun `cipher decodes a driver's license with camel and pascal keys`() {
        val camel = json.decodeFromString<CipherEntity>(
            """
            {
              "id": "cipher-license",
              "type": 7,
              "revisionDate": "2024-01-01T00:00:00Z",
              "driversLicense": {
                "firstName": "Fixture",
                "licenseNumber": "D0012345",
                "issuingState": "Noord-Holland",
                "expirationDate": "2031-04-05"
              }
            }
            """.trimIndent(),
        )
        val pascal = json.decodeFromString<CipherEntity>(
            """
            {
              "Id": "cipher-license",
              "Type": 7,
              "RevisionDate": "2024-01-01T00:00:00Z",
              "DriversLicense": {
                "FirstName": "Fixture",
                "LicenseNumber": "D0012345",
                "IssuingState": "Noord-Holland",
                "ExpirationDate": "2031-04-05"
              }
            }
            """.trimIndent(),
        )

        val expected = DriversLicenseEntity(
            firstName = "Fixture",
            licenseNumber = "D0012345",
            issuingState = "Noord-Holland",
            expirationDate = "2031-04-05",
        )
        assertEquals(CipherTypeEntity.DriversLicense, camel.type)
        assertEquals(expected, camel.driversLicense)
        assertEquals(CipherTypeEntity.DriversLicense, pascal.type)
        assertEquals(expected, pascal.driversLicense)
    }

    @Test
    fun `cipher decodes a passport with camel and pascal keys`() {
        val camel = json.decodeFromString<CipherEntity>(
            """
            {
              "id": "cipher-passport",
              "type": 8,
              "revisionDate": "2024-01-01T00:00:00Z",
              "passport": {
                "surname": "Holder",
                "passportNumber": "0F1234567",
                "nationalIdentificationNumber": "000123456",
                "expirationDate": "2032-06-07"
              }
            }
            """.trimIndent(),
        )
        val pascal = json.decodeFromString<CipherEntity>(
            """
            {
              "Id": "cipher-passport",
              "Type": 8,
              "RevisionDate": "2024-01-01T00:00:00Z",
              "Passport": {
                "Surname": "Holder",
                "PassportNumber": "0F1234567",
                "NationalIdentificationNumber": "000123456",
                "ExpirationDate": "2032-06-07"
              }
            }
            """.trimIndent(),
        )

        val expected = PassportEntity(
            surname = "Holder",
            passportNumber = "0F1234567",
            nationalIdentificationNumber = "000123456",
            expirationDate = "2032-06-07",
        )
        assertEquals(CipherTypeEntity.Passport, camel.type)
        assertEquals(expected, camel.passport)
        assertEquals(CipherTypeEntity.Passport, pascal.type)
        assertEquals(expected, pascal.passport)
    }

    @Test
    fun `cipher decodes the types after a passport as unknown`() {
        listOf(9, 999).forEach { type ->
            val entity = json.decodeFromString<CipherEntity>(
                """
                {
                  "id": "cipher-unknown",
                  "type": $type,
                  "revisionDate": "2024-01-01T00:00:00Z"
                }
                """.trimIndent(),
            )

            assertEquals(CipherTypeEntity.Unknown, entity.type, "type = $type")
        }
    }

    @Test
    fun `cipher does not serialize unknown type`() {
        val entity = CipherEntity(
            id = "cipher-unknown",
            revisionDate = Instant.parse("2024-01-01T00:00:00Z"),
            type = CipherTypeEntity.Unknown,
        )

        assertFailsWith<SerializationException> {
            json.encodeToString(entity)
        }
    }

    @Test
    fun `send decodes an item send with its item`() {
        val entity = json.decodeFromString<SendEntity>(
            """
            {
              "object": "send",
              "id": "send-item",
              "accessId": "access-send-item",
              "type": 2,
              "authType": 0,
              "name": "2.name",
              "notes": null,
              "file": null,
              "text": null,
              "data": {
                "encryptionVersion": 1,
                "data": "{\"format_version\":1}",
                "metadata": {
                  "itemId": "cipher-1"
                }
              },
              "key": "2.key",
              "maxAccessCount": null,
              "accessCount": 0,
              "password": null,
              "emails": "a@example.com",
              "disabled": false,
              "revisionDate": "2024-01-01T00:00:00Z",
              "expirationDate": null,
              "deletionDate": "2024-01-08T00:00:00Z",
              "hideEmail": false
            }
            """.trimIndent(),
        )

        assertEquals(SendTypeEntity.Item, entity.type)
        assertEquals(1, entity.data?.encryptionVersion)
        assertEquals("""{"format_version":1}""", entity.data?.data?.jsonPrimitive?.content)
        assertEquals("cipher-1", entity.data?.metadata?.itemId)
    }

    @Test
    fun `send decodes unknown type as unknown`() {
        val entity = json.decodeFromString<SendEntity>(
            """
            {
              "object": "send",
              "id": "send-future",
              "accessId": "access-send-future",
              "type": 999,
              "name": "2.name",
              "key": "2.key",
              "accessCount": 0,
              "disabled": false,
              "revisionDate": "2024-01-01T00:00:00Z",
              "deletionDate": "2024-01-08T00:00:00Z"
            }
            """.trimIndent(),
        )

        assertEquals(SendTypeEntity.Unknown, entity.type)
    }

    @Test
    fun `send does not serialize unknown type`() {
        val entity = SendEntity(
            id = "send-unknown",
            accessId = "access-send-unknown",
            type = SendTypeEntity.Unknown,
            accessCount = 0,
            revisionDate = Instant.parse("2024-01-01T00:00:00Z"),
            disabled = false,
        )

        assertFailsWith<SerializationException> {
            json.encodeToString(entity)
        }
    }

    @Test
    fun `cipher data serializes as json string`() {
        val entity = CipherEntity(
            id = "cipher-1",
            revisionDate = Instant.parse("2024-01-01T00:00:00Z"),
            type = CipherTypeEntity.Login,
            data = CipherDataEntity(
                name = "Data Cipher",
                username = "data-user",
            ),
        )

        val encoded = json.encodeToString(entity)
        val encodedJson = json.parseToJsonElement(encoded).jsonObject
        val dataJson = encodedJson.getValue("Data").jsonPrimitive
        val data = json.decodeFromString<CipherDataEntity>(dataJson.content)

        assertTrue(dataJson.isString)
        assertEquals("Data Cipher", data.name)
        assertEquals("data-user", data.username)
    }

    @Test
    fun `collection decodes camel and pascal external id keys`() {
        val camel = json.decodeFromString<CollectionEntity>(
            """
            {
              "id": "collection-1",
              "organizationId": "org-1",
              "name": "Collection",
              "externalId": "external-1",
              "readOnly": false,
              "hidePasswords": false
            }
            """.trimIndent(),
        )
        val pascal = json.decodeFromString<CollectionEntity>(
            """
            {
              "Id": "collection-2",
              "OrganizationId": "org-1",
              "Name": "Collection",
              "ExternalId": "external-2",
              "ReadOnly": false,
              "HidePasswords": false
            }
            """.trimIndent(),
        )

        assertEquals("external-1", camel.externalId)
        assertEquals("external-2", pascal.externalId)
    }

    @Test
    fun `policy decodes camel and pascal keys`() {
        val camel = json.decodeFromString<PolicyEntity>(
            """
            {
              "id": "policy-1",
              "organizationId": "org-1",
              "type": 0,
              "data": {},
              "enabled": true,
              "revisionDate": "2024-01-01T00:00:00Z"
            }
            """.trimIndent(),
        )
        val pascal = json.decodeFromString<PolicyEntity>(
            """
            {
              "Id": "policy-2",
              "OrganizationId": "org-1",
              "Type": 0,
              "Data": {},
              "Enabled": true,
              "RevisionDate": "2024-01-01T00:00:00Z"
            }
            """.trimIndent(),
        )

        assertEquals("policy-1", camel.id)
        assertEquals("policy-2", pascal.id)
    }

    private companion object {
        val json = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
            isLenient = true
        }
    }
}
