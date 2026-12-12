package com.artemchep.keyguard.common.service.export.impl

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.export.model.JsonExportTarget
import com.artemchep.keyguard.common.service.gpgagent.GpgAgentFields
import com.artemchep.keyguard.common.service.gpgagent.GpgAgentKeyMetadata
import com.artemchep.keyguard.test.createSecret
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class JsonExportServiceImplTest {
    private val json = Json
    private val service = JsonExportServiceImpl(json)

    @Test
    fun `Keyguard preserves login names and keeps native tags separate from custom fields`() {
        for (name in listOf("", "  ", "--", "---")) {
            val cipher = createSecret(
                id = "cipher",
                name = name,
                login = DSecret.Login(username = "user"),
                tags = listOf("work"),
                fields = listOf(DSecret.Field(name = "Tag", value = "personal", type = DSecret.Field.Type.Text)),
            )
            val item = exportedItem(cipher)
            assertEquals(name, item.getValue("name").jsonPrimitive.content)
            assertEquals("work", item.getValue("tags").jsonArray.single().jsonPrimitive.content)
            assertEquals(
                ExportedField(type = 0, name = "Tag", value = "personal"),
                item.getValue("fields").jsonArray.single().jsonObject.toExportedField(),
            )
        }
    }

    @Test
    fun `exports three hyphens for an unnamed passwordless login even with a website`() {
        val cipher = createSecret(
            id = "cipher",
            name = "  ",
            login = DSecret.Login(username = "user", password = " \t"),
            uris = listOf(DSecret.Uri("https://example.org")),
        )

        val item = exportedItem(cipher, JsonExportTarget.Bitwarden)
        assertEquals("---", item.getValue("name").jsonPrimitive.content)
        val login = item.getValue("login").jsonObject
        assertEquals("user", login.getValue("username").jsonPrimitive.content)
        assertEquals(" \t", login.getValue("password").jsonPrimitive.content)
    }

    @Test
    fun `exports three hyphens for passwordless logins with blank or placeholder names`() {
        val cipher = createSecret(id = "cipher", name = "", login = DSecret.Login(username = "user"))
        val placeholder = cipher.copy(name = "--", login = null)
        val whitespace = cipher.copy(name = "\uFEFF", login = DSecret.Login(password = " \uFEFF"))

        for (login in listOf(cipher, placeholder, whitespace)) {
            val item = exportedItem(login, JsonExportTarget.Bitwarden)
            assertEquals("---", item.getValue("name").jsonPrimitive.content)
        }
    }

    @Test
    fun `preserves names that pass Bitwarden import validation`() {
        val named = createSecret(id = "cipher", name = " Login ", login = DSecret.Login())
        val withPassword = named.copy(name = "", login = DSecret.Login(password = "password"))
        val note = createSecret(id = "note", name = "", type = DSecret.Type.SecureNote)

        for (cipher in listOf(named, withPassword, note)) {
            val item = exportedItem(cipher, JsonExportTarget.Bitwarden)
            assertEquals(cipher.name, item.getValue("name").jsonPrimitive.content)
        }
    }

    @Test
    fun `exports gpg key fields before user and link fields`() {
        val cipher = createSecret(
            id = "cipher",
            type = DSecret.Type.SecureNote,
            fields = listOf(
                DSecret.Field(
                    name = GpgAgentFields.PRIVATE_KEY_ARMORED,
                    value = "stale private key",
                    type = DSecret.Field.Type.Text,
                ),
                DSecret.Field(
                    name = "Note",
                    value = "hello",
                    type = DSecret.Field.Type.Text,
                ),
            ),
            gpgKey = DSecret.GpgKey(
                privateKeyArmored = PRIVATE_KEY_ARMORED,
                publicKeyArmored = PUBLIC_KEY_ARMORED,
                fingerprint = FINGERPRINT,
                metadata = GpgAgentKeyMetadata(),
            ),
            links = listOf(
                DSecret.Link(TARGET_REMOTE_ID),
            ),
        )

        val fields = exportedFields(cipher)
            .jsonArray
            .map { it.jsonObject.toExportedField() }

        assertEquals(
            listOf(
                ExportedField(
                    type = 1,
                    name = GpgAgentFields.PRIVATE_KEY_ARMORED,
                    value = PRIVATE_KEY_ARMORED,
                ),
                ExportedField(
                    type = 0,
                    name = GpgAgentFields.PUBLIC_KEY_ARMORED,
                    value = PUBLIC_KEY_ARMORED,
                ),
                ExportedField(
                    type = 0,
                    name = GpgAgentFields.FINGERPRINT,
                    value = FINGERPRINT,
                ),
                ExportedField(
                    type = 0,
                    name = "Note",
                    value = "hello",
                ),
                ExportedField(
                    type = 0,
                    name = "keyguard.link.1",
                    value = "keyguard://cipher/$TARGET_REMOTE_ID",
                ),
            ),
            fields,
        )
    }

    @Test
    fun `omits blank gpg key fields and metadata`() {
        val cipher = createSecret(
            id = "cipher",
            type = DSecret.Type.GpgKey,
            gpgKey = DSecret.GpgKey(
                privateKeyArmored = " ",
                publicKeyArmored = PUBLIC_KEY_ARMORED,
                fingerprint = null,
                metadata = GpgAgentKeyMetadata(),
            ),
        )

        assertEquals(
            listOf(
                ExportedField(
                    type = 0,
                    name = GpgAgentFields.PUBLIC_KEY_ARMORED,
                    value = PUBLIC_KEY_ARMORED,
                ),
            ),
            exportedFields(cipher)
                .jsonArray
                .map { it.jsonObject.toExportedField() },
        )
    }

    @Test
    fun `preserves reserved user fields when typed gpg key has no exportable values`() {
        val reservedField = DSecret.Field(
            name = GpgAgentFields.PRIVATE_KEY_ARMORED,
            value = "user value",
            type = DSecret.Field.Type.Text,
        )
        val cipher = createSecret(
            id = "cipher",
            type = DSecret.Type.GpgKey,
            fields = listOf(reservedField),
            gpgKey = DSecret.GpgKey(
                privateKeyArmored = " ",
                metadata = GpgAgentKeyMetadata(),
            ),
        )

        assertEquals(
            listOf(
                ExportedField(
                    type = 0,
                    name = GpgAgentFields.PRIVATE_KEY_ARMORED,
                    value = "user value",
                ),
            ),
            exportedFields(cipher)
                .jsonArray
                .map { it.jsonObject.toExportedField() },
        )
    }

    @Test
    fun `only missing tags are appended as text fields`() {
        val cipher = createSecret(
            id = "cipher",
            tags = listOf("work", "home", "dev", "home", " "),
            fields = listOf(
                DSecret.Field(name = "Tag", value = "work", type = DSecret.Field.Type.Text),
                DSecret.Field(name = "Tag", value = "home", type = DSecret.Field.Type.Hidden),
                DSecret.Field(
                    name = "Tag",
                    value = "dev",
                    type = DSecret.Field.Type.Text,
                    linkedId = DSecret.Field.LinkedId.Login_Username,
                ),
            ),
        )

        assertEquals(
            listOf(
                ExportedField(type = 0, name = "Tag", value = "work"),
                ExportedField(type = 1, name = "Tag", value = "home"),
                ExportedField(type = 0, name = "Tag", value = "dev"),
                ExportedField(type = 0, name = "Tag", value = "home"),
                ExportedField(type = 0, name = "Tag", value = "dev"),
            ),
            exportedItem(cipher, JsonExportTarget.Bitwarden).getValue("fields")
                .jsonArray.map { it.jsonObject.toExportedField() },
        )
    }

    @Test
    fun `appends canonical link fields after user fields`() {
        val cipher = createSecret(
            id = "cipher",
            fields = listOf(
                DSecret.Field(
                    name = "Note",
                    value = "hello",
                    type = DSecret.Field.Type.Text,
                ),
            ),
            links = listOf(
                DSecret.Link(TARGET_REMOTE_ID.uppercase()),
                DSecret.Link(TARGET_REMOTE_ID),
                DSecret.Link(OTHER_REMOTE_ID),
            ),
        )

        val fields = exportedFields(cipher).jsonArray

        assertEquals(
            listOf(
                "Note" to "hello",
                "keyguard.link.1" to "keyguard://cipher/$TARGET_REMOTE_ID",
                "keyguard.link.2" to "keyguard://cipher/$OTHER_REMOTE_ID",
            ),
            fields.map { field ->
                val obj = field.jsonObject
                obj.getValue("name").jsonPrimitive.content to
                        obj.getValue("value").jsonPrimitive.content
            },
        )
    }

    @Test
    fun `only Bitwarden exports incomplete SSH keys as secure notes`() {
        val key = DSecret.SshKey(privateKey = "private", publicKey = "public", fingerprint = "fingerprint")
        val cipher = createSecret(id = "ssh", type = DSecret.Type.SshKey, sshKey = key)
        assertEquals(exportedItem(cipher), exportedItem(cipher, JsonExportTarget.Bitwarden))

        val incompleteKeys = listOf(
            null,
            DSecret.SshKey(),
            key.copy(privateKey = null),
            key.copy(publicKey = " \t"),
            key.copy(fingerprint = "\uFEFF"),
        )
        for (partial in incompleteKeys) {
            val item = cipher.copy(sshKey = partial)
            val native = exportedItem(item)
            assertEquals("5", native.getValue("type").jsonPrimitive.content)
            assertEquals(partial != null, "sshKey" in native)
            assertEquals(null, native["secureNote"])
            assertEquals(JsonNull, native["fields"])

            val compatible = exportedItem(item, JsonExportTarget.Bitwarden)
            assertEquals("2", compatible.getValue("type").jsonPrimitive.content)
            assertEquals("0", compatible.getValue("secureNote").jsonObject.getValue("type").jsonPrimitive.content)
            assertEquals(null, compatible["sshKey"])
        }
    }

    @Test
    fun `Bitwarden keeps SSH key data and existing fields on the fallback note`() {
        val cipher = createSecret(
            id = "ssh",
            type = DSecret.Type.SshKey,
            notes = "Keep this note",
            tags = listOf("work"),
            fields = listOf(DSecret.Field(name = "Private key", value = "user field", type = DSecret.Field.Type.Text)),
            sshKey = DSecret.SshKey(
                privateKey = "private\n",
                publicKey = "public",
                fingerprint = " ",
                certificate = CERTIFICATE,
                bookmarks = listOf(DSecret.SshKey.Bookmark(name = "GitHub", url = "ssh://git@github.com")),
            ),
        )

        val item = exportedItem(cipher, JsonExportTarget.Bitwarden)
        assertEquals(cipher.notes, item.getValue("notes").jsonPrimitive.content)
        assertEquals(
            listOf(
                ExportedField(1, "Private key", "private\n"),
                ExportedField(0, "Public key", "public"),
                ExportedField(0, "Private key", "user field"),
                ExportedField(0, "Tag", "work"),
                ExportedField(0, "GitHub", "ssh://git@github.com"),
                ExportedField(0, "keyguard.ssh.certificate", CERTIFICATE),
            ),
            item.getValue("fields").jsonArray.map { it.jsonObject.toExportedField() },
        )
    }

    @Test
    fun `Bitwarden splits long private keys into hidden fields on the fallback note`() {
        val privateKey = "P".repeat(3_501)
        val cipher = createSecret(
            id = "ssh",
            type = DSecret.Type.SshKey,
            sshKey = DSecret.SshKey(privateKey = privateKey, fingerprint = "fingerprint"),
        )
        val item = exportedItem(cipher, JsonExportTarget.Bitwarden)
        val fields = item.getValue("fields").jsonArray.map { it.jsonObject.toExportedField() }
        assertEquals(
            listOf("Private key.v1.part.1", "Private key.v1.part.2", "Private key.v1.sha256"),
            fields.filter { it.type == 1 }.map { it.name },
        )
        assertEquals(privateKey, fields[0].value + fields[1].value)
        assertEquals(ExportedField(0, "Fingerprint", "fingerprint"), fields.last())
    }

    @Test
    fun `exports an ssh certificate as the custom field it syncs as`() {
        val cipher = createSecret(
            id = "cipher",
            type = DSecret.Type.SshKey,
            fields = listOf(
                DSecret.Field(
                    name = "keyguard.ssh.certificate",
                    value = "stale certificate",
                    type = DSecret.Field.Type.Text,
                ),
                DSecret.Field(
                    name = "Note",
                    value = "hello",
                    type = DSecret.Field.Type.Text,
                ),
            ),
            sshKey = DSecret.SshKey(
                publicKey = "ssh-ed25519 AAAA",
                certificate = CERTIFICATE,
                bookmarks = listOf(
                    DSecret.SshKey.Bookmark(name = "GitHub", url = "ssh://git@github.com"),
                ),
            ),
            links = listOf(
                DSecret.Link(TARGET_REMOTE_ID),
            ),
        )

        assertEquals(
            listOf(
                ExportedField(
                    type = 0,
                    name = "Note",
                    value = "hello",
                ),
                ExportedField(
                    type = 0,
                    name = "GitHub",
                    value = "ssh://git@github.com",
                ),
                ExportedField(
                    type = 0,
                    name = "keyguard.ssh.certificate",
                    value = CERTIFICATE,
                ),
                ExportedField(
                    type = 0,
                    name = "keyguard.link.1",
                    value = "keyguard://cipher/$TARGET_REMOTE_ID",
                ),
            ),
            exportedFields(cipher)
                .jsonArray
                .map { it.jsonObject.toExportedField() },
        )
    }

    @Test
    fun `exports the PRF secrets of a field that was never decoded with the new ones`() {
        val cipher = createSecret(
            id = "cipher",
            fields = listOf(
                DSecret.Field(
                    name = "keyguard.passkeys",
                    value = """{"version":1,"credentials":[{"credentialId":"cred-1","prfSecret":"b2xk"}]}""",
                    type = DSecret.Field.Type.Hidden,
                ),
                DSecret.Field(
                    name = "Note",
                    value = "hello",
                    type = DSecret.Field.Type.Text,
                ),
            ),
            login = DSecret.Login(
                fido2Credentials = listOf(
                    passkey("cred-1", prfSecret = null),
                    passkey("cred-2", prfSecret = "bmV3"),
                ),
            ),
        )

        assertEquals(
            listOf(
                ExportedField(
                    type = 0,
                    name = "Note",
                    value = "hello",
                ),
                ExportedField(
                    type = 1,
                    name = "keyguard.passkeys",
                    value = "{\"version\":1,\"credentials\":[{\"credentialId\":\"cred-1\",\"prfSecret\":\"b2xk\"}," +
                        "{\"credentialId\":\"cred-2\",\"prfSecret\":\"bmV3\"}]}",
                ),
            ),
            exportedFields(cipher)
                .jsonArray
                .map { it.jsonObject.toExportedField() },
        )
    }

    @Test
    fun `exports a one-time password that Keyguard can not parse`() {
        val cipher = createSecret(
            id = "cipher",
            login = DSecret.Login(
                totpUnsupported = UNSUPPORTED_TOTP,
            ),
        )

        val totp = exportedItem(cipher)
            .getValue("login")
            .jsonObject
            .getValue("totp")
            .jsonPrimitive
            .content
        assertEquals(UNSUPPORTED_TOTP, totp)
    }

    @Test
    fun `exports a bank account as type 6 with every member`() {
        val cipher = createSecret(
            id = "cipher",
            type = DSecret.Type.BankAccount,
        ).copy(
            bankAccount = DSecret.BankAccount(
                bankName = "Bank",
                nameOnAccount = "Alice",
                accountType = "Checking",
                accountNumber = "000123",
                routingNumber = "021000021",
                branchNumber = "007",
                pin = "0042",
                swiftCode = "BANKUS33",
                iban = "DE89370400440532013000",
                bankContactPhone = "+1 555 0100",
            ),
        )

        val item = exportedItem(cipher)
        assertEquals(6, item.getValue("type").jsonPrimitive.content.toInt())
        val bankAccount = item.getValue("bankAccount").jsonObject
        assertEquals(
            mapOf(
                "bankName" to "Bank",
                "nameOnAccount" to "Alice",
                "accountType" to "Checking",
                "accountNumber" to "000123",
                "routingNumber" to "021000021",
                "branchNumber" to "007",
                "pin" to "0042",
                "swiftCode" to "BANKUS33",
                "iban" to "DE89370400440532013000",
                "bankContactPhone" to "+1 555 0100",
            ),
            bankAccount.mapValues { (_, value) -> value.jsonPrimitive.content },
        )
        assertEquals(false, "secureNote" in item)
    }

    @Test
    fun `exports a driver's license as type 7 with every member`() {
        val cipher = createSecret(
            id = "cipher",
            type = DSecret.Type.DriversLicense,
        ).copy(
            driversLicense = DSecret.DriversLicense(
                firstName = "Dana",
                middleName = "Q",
                lastName = "Example",
                dateOfBirth = "1990-01-02",
                licenseNumber = "DL123456",
                issuingCountry = "US",
                issuingState = "OR",
                issueDate = "02.01.2020",
                expirationDate = "2030-01-02",
                issuingAuthority = "DMV",
                licenseClass = "C",
            ),
        )

        val item = exportedItem(cipher)
        assertEquals(7, item.getValue("type").jsonPrimitive.content.toInt())
        val driversLicense = item.getValue("driversLicense").jsonObject
        assertEquals(
            mapOf(
                "firstName" to "Dana",
                "middleName" to "Q",
                "lastName" to "Example",
                "dateOfBirth" to "1990-01-02",
                "licenseNumber" to "DL123456",
                "issuingCountry" to "US",
                "issuingState" to "OR",
                "issueDate" to "02.01.2020",
                "expirationDate" to "2030-01-02",
                "issuingAuthority" to "DMV",
                "licenseClass" to "C",
            ),
            driversLicense.mapValues { (_, value) -> value.jsonPrimitive.content },
        )
        assertEquals(false, "secureNote" in item)
        assertEquals(false, "identity" in item)
    }

    @Test
    fun `exports a passport as type 8 with every member`() {
        val cipher = createSecret(
            id = "cipher",
            type = DSecret.Type.Passport,
        ).copy(
            passport = DSecret.Passport(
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
                issueDate = "07.06.2022",
                expirationDate = "2032-06-07",
            ),
        )

        val item = exportedItem(cipher)
        assertEquals(8, item.getValue("type").jsonPrimitive.content.toInt())
        val passport = item.getValue("passport").jsonObject
        assertEquals(
            mapOf(
                "surname" to "Holder",
                "givenName" to "Fixture",
                "dateOfBirth" to "1988-07-09",
                "sex" to "X",
                "birthPlace" to "Fixture City",
                "nationality" to "Dutch",
                "issuingCountry" to "NL",
                "passportNumber" to "0F1234567",
                "passportType" to "P",
                "nationalIdentificationNumber" to "000123456",
                "issuingAuthority" to "Fixture Passport Office",
                "issueDate" to "07.06.2022",
                "expirationDate" to "2032-06-07",
            ),
            passport.mapValues { (_, value) -> value.jsonPrimitive.content },
        )
        assertEquals(false, "secureNote" in item)
        assertEquals(false, "identity" in item)
        assertEquals(false, "driversLicense" in item)
    }

    @Test
    fun `exports null fields when there are no user fields or links`() {
        assertEquals(
            JsonNull,
            exportedFields(createSecret(id = "cipher")),
        )
    }

    private fun exportedFields(cipher: DSecret) = exportedItem(cipher)
        .getValue("fields")

    private fun exportedItem(
        cipher: DSecret,
        target: JsonExportTarget = JsonExportTarget.Keyguard,
    ) = json
        .parseToJsonElement(
            service.export(
                organizations = emptyList(),
                collections = emptyList(),
                folders = emptyList(),
                ciphers = listOf(cipher),
                target = target,
            ),
        )
        .jsonObject
        .getValue("items")
        .jsonArray
        .single()
        .jsonObject

    private fun passkey(
        credentialId: String,
        prfSecret: String?,
    ) = DSecret.Login.Fido2Credentials(
        credentialId = credentialId,
        keyType = "public-key",
        keyAlgorithm = "ECDSA",
        keyCurve = "P-256",
        keyValue = "AQID",
        rpId = "example.com",
        rpName = null,
        counter = 0,
        userHandle = null,
        userName = null,
        userDisplayName = null,
        discoverable = true,
        creationDate = Instant.fromEpochSeconds(0),
        prfSecret = prfSecret,
    )

    private fun JsonObject.toExportedField() = ExportedField(
        type = getValue("type").jsonPrimitive.content.toInt(),
        name = getValue("name").jsonPrimitive.content,
        value = getValue("value").jsonPrimitive.content,
    )
}

private data class ExportedField(
    val type: Int,
    val name: String,
    val value: String,
)

private const val TARGET_REMOTE_ID = "b0eebc99-9c0b-4ef8-bb6d-6bb9bd380a12"
private const val OTHER_REMOTE_ID = "c0eebc99-9c0b-4ef8-bb6d-6bb9bd380a13"
private const val PRIVATE_KEY_ARMORED = "-----BEGIN PGP PRIVATE KEY BLOCK-----"
private const val PUBLIC_KEY_ARMORED = "-----BEGIN PGP PUBLIC KEY BLOCK-----"
private const val FINGERPRINT = "0123456789ABCDEF"
private const val CERTIFICATE = "ssh-ed25519-cert-v01@openssh.com AAAA user@example.com"

private const val UNSUPPORTED_TOTP = "otpauth://totp/Example?secret=JBSWY3DPEHPK3PXP&digits=10"
