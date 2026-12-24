package com.artemchep.keyguard.provider.bitwarden.codec.blob

import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.nativecrypto.NativeBitwardenDataEnvelopeNamespace
import com.artemchep.keyguard.nativecrypto.NativeCrypto
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenV2TestVectors
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

@Suppress("LargeClass")
class CipherBlobTest {
    private val base64Service = Base64ServiceImpl()

    /** The decrypted captured document of [type], see [BitwardenV2TestVectors.SEALED_DOCUMENTS]. */
    private fun capturedCbor(type: String): ByteArray {
        val sealed = BitwardenV2TestVectors.SEALED_DOCUMENTS.first { it.type == type }
        return NativeCrypto.bitwarden.openDataEnvelope(
            contentEncryptionKey = base64Service.decode(sealed.contentEncryptionKey),
            envelope = base64Service.decode(sealed.envelope),
            namespace = NativeBitwardenDataEnvelopeNamespace.VAULT_ITEM,
        )
    }

    private fun captured(type: String): CborValue = CborCodec.decode(capturedCbor(type))

    /** What an item keeps outside of its document. */
    private val metadata = BitwardenCipher(
        accountId = "account",
        cipherId = "cipher",
        revisionDate = Instant.parse("2024-01-01T00:00:00Z"),
        service = BitwardenService(),
        keyBase64 = "key",
        name = null,
        notes = null,
        favorite = true,
        reprompt = BitwardenCipher.RepromptType.None,
        // The type of the item is not authenticated, the one in the document is.
        type = BitwardenCipher.Type.Card,
        card = BitwardenCipher.Card(number = "stale"),
    )

    private fun read(type: String): BitwardenCipher = CipherBlob.read(captured(type), metadata)

    @Test
    fun `every captured document is written back byte for byte`() {
        assertEquals(8, BitwardenV2TestVectors.SEALED_DOCUMENTS.size)
        BitwardenV2TestVectors.SEALED_DOCUMENTS.forEach { sealed ->
            val cbor = capturedCbor(sealed.type)
            assertContentEquals(cbor, CborCodec.encode(CborCodec.decode(cbor)), sealed.type)
        }
    }

    @Test
    fun `reads the captured secure note`() {
        val cipher = read("secureNote")
        assertEquals(BitwardenCipher.Type.SecureNote, cipher.type)
        assertEquals("Fixture note", cipher.name)
        assertEquals("Fixture note body", cipher.notes)
        assertEquals(BitwardenCipher.SecureNote(), cipher.secureNote)
        assertEquals(emptyList(), cipher.fields)
        assertEquals(emptyList(), cipher.passwordHistory)
        // The stale type members are gone, what is outside of the document stays.
        assertNull(cipher.card)
        assertEquals("key", cipher.keyBase64)
        assertTrue(cipher.favorite)
        assertEquals("cipher", cipher.cipherId)
    }

    @Test
    fun `reads the captured login`() {
        val cipher = read("login")
        assertEquals(BitwardenCipher.Type.Login, cipher.type)
        assertEquals("Fixture login", cipher.name)
        assertEquals("Fixture notes", cipher.notes)
        assertEquals(
            BitwardenCipher.Login(
                username = "fixture-user",
                password = "fixture-password-2",
                passwordRevisionDate = Instant.parse("2026-11-13T12:57:05.153Z"),
                uris = listOf(
                    BitwardenCipher.Login.Uri(
                        uri = "https://keyguard.test/login",
                        match = null,
                    ),
                ),
                totp = "KEYGUARDFIXTURE2",
                fido2Credentials = emptyList(),
            ),
            cipher.login,
        )
        assertEquals(
            listOf(
                BitwardenCipher.Field(
                    name = "fixture-text",
                    value = "text value",
                    type = BitwardenCipher.Field.Type.Text,
                ),
                BitwardenCipher.Field(
                    name = "fixture-hidden",
                    value = "hidden value",
                    type = BitwardenCipher.Field.Type.Hidden,
                ),
                BitwardenCipher.Field(
                    name = "fixture-flag",
                    value = "true",
                    type = BitwardenCipher.Field.Type.Boolean,
                ),
            ),
            cipher.fields,
        )
        assertEquals(
            listOf(
                BitwardenCipher.Login.PasswordHistory(
                    password = "fixture-password-1",
                    lastUsedDate = Instant.parse("2026-11-13T12:57:05.153Z"),
                ),
            ),
            cipher.passwordHistory,
        )
    }

    @Test
    fun `reads a login with a passkey`() {
        val cipher = CipherBlob.read(passkeyLogin(), metadata)
        assertEquals(BitwardenCipher.Type.Login, cipher.type)
        assertEquals(
            listOf(
                BitwardenCipher.Login.Fido2Credentials(
                    credentialId = "fixture-credential",
                    keyType = "public-key",
                    keyAlgorithm = "ECDSA",
                    keyCurve = "P-256",
                    keyValue = "fixture-key-value",
                    rpId = "keyguard.test",
                    rpName = "Keyguard Test",
                    counter = "3",
                    userHandle = "fixture-handle",
                    userName = "fixture-user",
                    userDisplayName = "Fixture User",
                    discoverable = "true",
                    creationDate = Instant.parse("2026-01-02T03:04:05Z"),
                ),
            ),
            cipher.login?.fido2Credentials,
        )
        // What is read is written back as it was.
        val document = passkeyLogin()
        assertEquals(document, CipherBlob.build(CipherBlob.read(document, metadata)))
    }

    @Test
    fun `sealed ML-DSA passkeys can omit their curve`() {
        for (curve in listOf(null, CborValue.Null, CborValue.Text(""))) {
            val cipher = CipherBlob.read(passkeyLogin("ML-DSA-65", curve), metadata)
            val credential = requireNotNull(cipher.login).fido2Credentials.single()
            assertEquals("ML-DSA-65", credential.keyAlgorithm)
            assertEquals("", credential.keyCurve)
        }
    }

    @Test
    fun `reads the captured card identity and SSH key`() {
        val card = read("card")
        assertEquals(BitwardenCipher.Type.Card, card.type)
        assertEquals("Fixture card", card.name)
        assertEquals(
            BitwardenCipher.Card(
                cardholderName = "Fixture Holder",
                brand = "Visa",
                number = "4111111111111111",
                expMonth = "12",
                expYear = "2030",
                code = "123",
            ),
            card.card,
        )

        val identity = read("identity")
        assertEquals(BitwardenCipher.Type.Identity, identity.type)
        assertEquals("Fixture identity", identity.name)
        assertEquals(
            BitwardenCipher.Identity(
                firstName = "Fixture",
                lastName = "Person",
                email = "person@keyguard.test",
            ),
            identity.identity,
        )

        val sshKey = read("sshKey")
        assertEquals(BitwardenCipher.Type.SshKey, sshKey.type)
        assertEquals("Fixture SSH key", sshKey.name)
        val key = requireNotNull(sshKey.sshKey)
        assertTrue(requireNotNull(key.privateKey).startsWith("-----BEGIN OPENSSH PRIVATE KEY-----"))
        assertTrue(requireNotNull(key.publicKey).startsWith("ssh-ed25519 AAAA"))
        assertTrue(requireNotNull(key.fingerprint).startsWith("SHA256:"))
    }

    @Test
    fun `reads a captured bank account`() {
        val cipher = read("bankAccount")
        assertEquals(BitwardenCipher.Type.BankAccount, cipher.type)
        assertEquals("Fixture bank account", cipher.name)
        assertEquals("Fixture bank notes", cipher.notes)
        assertEquals(
            BitwardenCipher.BankAccount(
                bankName = "Fixture Savings Bank",
                nameOnAccount = "Fixture Holder",
                accountType = "savings",
                accountNumber = "0012345678",
                routingNumber = "110000000",
                branchNumber = "0007",
                pin = "4321",
                swiftCode = "FIXTGB2LXXX",
                iban = "GB82WEST12345698765432",
                bankContactPhone = "+1 555 0199",
            ),
            cipher.bankAccount,
        )
        assertEquals(emptyList(), cipher.fields)
        assertEquals(emptyList(), cipher.passwordHistory)
        // The stale type members are gone, what is outside of the document stays.
        assertNull(cipher.card)
        assertEquals("key", cipher.keyBase64)
    }

    @Test
    fun `reads a captured driver's license`() {
        val cipher = read("driversLicense")
        assertEquals(BitwardenCipher.Type.DriversLicense, cipher.type)
        assertEquals("Fixture driver's license", cipher.name)
        assertEquals("Fixture license notes", cipher.notes)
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
            cipher.driversLicense,
        )
        assertEquals(emptyList(), cipher.fields)
        assertEquals(emptyList(), cipher.passwordHistory)
        // The stale type members are gone, what is outside of the document stays.
        assertNull(cipher.card)
        assertEquals("key", cipher.keyBase64)
    }

    @Test
    fun `reads a captured passport`() {
        val cipher = read("passport")
        assertEquals(BitwardenCipher.Type.Passport, cipher.type)
        assertEquals("Fixture passport", cipher.name)
        assertEquals("Fixture passport notes", cipher.notes)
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
            cipher.passport,
        )
        assertEquals(emptyList(), cipher.fields)
        assertEquals(emptyList(), cipher.passwordHistory)
        // The stale type members are gone, what is outside of the document stays.
        assertNull(cipher.card)
        assertEquals("key", cipher.keyBase64)
    }

    @Test
    fun `builds the documents it reads`() {
        // Every member of these types has a model, so what is built from an
        // item that was read is the document itself: the same members with
        // the same values in the same order.
        listOf(
            "secureNote",
            "card",
            "identity",
            "sshKey",
            "bankAccount",
            "driversLicense",
            "passport",
        ).forEach { type ->
            val document = captured(type)
            assertEquals(document, CipherBlob.build(CipherBlob.read(document, metadata)), type)
        }

        // A login has members without a model, which are not built.
        val login = captured("login")
        val built = CipherBlob.build(CipherBlob.read(login, metadata))
        val unknown = login.typeData().names() - built.typeData().names()
        assertTrue("autofillOnPageLoad" in unknown, unknown.toString())
        assertEquals(
            login.typeData().entries.filterNot { (it.first as CborValue.Text).value in unknown },
            built.typeData().entries,
        )
    }

    @Test
    fun `an item that did not change is written back as it was`() {
        BitwardenV2TestVectors.SEALED_DOCUMENTS
            .filter { it.type in SUPPORTED_TYPES }
            .forEach { sealed ->
                val document = captured(sealed.type)
                val projected = CipherBlob.build(CipherBlob.read(document, metadata))
                assertEquals(document, CipherBlob.carryOver(document, projected, projected), sealed.type)
            }
    }

    @Test
    fun `a change keeps the members that have no model`() {
        val document = captured("login")
        val cipher = CipherBlob.read(document, metadata)
        val projected = CipherBlob.build(cipher)
        val login = requireNotNull(cipher.login)
        val fresh = CipherBlob.build(
            cipher.copy(
                name = "Renamed",
                notes = null,
                login = login.copy(
                    password = "new-password",
                    totp = null,
                    uris = login.uris + BitwardenCipher.Login.Uri(uri = "https://example.org"),
                ),
                fields = emptyList(),
            ),
        )
        val written = CipherBlob.carryOver(document, projected, fresh)

        // What the official client wrote and this app has no model for.
        assertEquals(document.typeData()["autofillOnPageLoad"], written.typeData()["autofillOnPageLoad"])
        // The members keep their place, and the changes are in.
        assertEquals(document.typeData().names(), written.typeData().names())
        val changed = CipherBlob.read(written, metadata)
        assertEquals("Renamed", changed.name)
        assertNull(changed.notes)
        assertEquals("new-password", changed.login?.password)
        assertNull(changed.login?.totp)
        assertEquals(
            listOf("https://keyguard.test/login", "https://example.org"),
            changed.login?.uris?.map { it.uri },
        )
        // The first URI did not change: it is the very value of the document.
        // The list of fields is empty and left out.
        assertEquals(
            (document.typeData()["uris"] as CborValue.Array).items.first(),
            (written.typeData()["uris"] as CborValue.Array).items.first(),
        )
        assertNull(written.content()["fields"])
        assertEquals(document.content()["passwordHistory"], written.content()["passwordHistory"])
    }

    @Test
    fun `a change keeps the bank account members that have no model`() {
        val document = captured("bankAccount").plusTypeData("future" to CborValue.Text("kept"))
        val cipher = CipherBlob.read(document, metadata)
        val projected = CipherBlob.build(cipher)
        val fresh = CipherBlob.build(cipher.copy(name = "Renamed"))
        val written = CipherBlob.carryOver(document, projected, fresh)

        // The type data did not change: it is the very value of the document.
        assertEquals(document.typeData(), written.typeData())
        assertEquals(CborValue.Text("kept"), written.typeData()["future"])
        assertEquals(CborValue.Text("Renamed"), written.content()["name"])
        val changed = CipherBlob.read(written, metadata)
        assertEquals("Renamed", changed.name)
        assertEquals(cipher.bankAccount, changed.bankAccount)
    }

    @Test
    fun `a change keeps the driver's license members that have no model`() {
        val document = captured("driversLicense").plusTypeData("future" to CborValue.Text("kept"))
        val cipher = CipherBlob.read(document, metadata)
        val projected = CipherBlob.build(cipher)
        val fresh = CipherBlob.build(cipher.copy(name = "Renamed"))
        val written = CipherBlob.carryOver(document, projected, fresh)

        // The type data did not change: it is the very value of the document.
        assertEquals(document.typeData(), written.typeData())
        assertEquals(CborValue.Text("kept"), written.typeData()["future"])
        assertEquals(CborValue.Text("Renamed"), written.content()["name"])
        val changed = CipherBlob.read(written, metadata)
        assertEquals("Renamed", changed.name)
        assertEquals(cipher.driversLicense, changed.driversLicense)
    }

    @Test
    fun `a change keeps the passport members that have no model`() {
        val document = captured("passport").plusTypeData("future" to CborValue.Text("kept"))
        val cipher = CipherBlob.read(document, metadata)
        val projected = CipherBlob.build(cipher)
        val fresh = CipherBlob.build(cipher.copy(name = "Renamed"))
        val written = CipherBlob.carryOver(document, projected, fresh)

        // The type data did not change: it is the very value of the document.
        assertEquals(document.typeData(), written.typeData())
        assertEquals(CborValue.Text("kept"), written.typeData()["future"])
        assertEquals(CborValue.Text("Renamed"), written.content()["name"])
        val changed = CipherBlob.read(written, metadata)
        assertEquals("Renamed", changed.name)
        assertEquals(cipher.passport, changed.passport)
    }

    @Test
    fun `a change of the type writes the type data anew`() {
        val document = captured("login")
        val cipher = CipherBlob.read(document, metadata)
        val projected = CipherBlob.build(cipher)
        val fresh = CipherBlob.build(
            cipher.copy(
                type = BitwardenCipher.Type.Card,
                login = null,
                card = BitwardenCipher.Card(number = "4111111111111111"),
            ),
        )
        val written = CipherBlob.carryOver(document, projected, fresh)

        // None of the login members stay, not even those that have no model.
        assertEquals(fresh.typeData(), written.typeData())
        assertEquals(document.content()["passwordHistory"], written.content()["passwordHistory"])
        assertEquals("4111111111111111", CipherBlob.read(written, metadata).card?.number)
    }

    @Test
    fun `carries over members of any depth and writes changed list elements anew`() {
        fun text(value: String) = CborValue.Text(value)
        fun element(vararg entries: Pair<String, CborValue>) = CborValue.map(*entries)

        val base = CborValue.map(
            "future" to text("top"),
            "name" to text("a"),
            "inner" to CborValue.map(
                "known" to text("x"),
                "future" to CborValue.Integer(7uL),
                "removed" to text("gone"),
            ),
            "list" to CborValue.Array(
                listOf(
                    element("id" to text("1"), "future" to text("one")),
                    element("id" to text("2"), "future" to text("two")),
                    element("id" to text("3"), "future" to text("three")),
                ),
            ),
        )
        val projected = CborValue.map(
            "name" to text("a"),
            "inner" to CborValue.map("known" to text("x"), "removed" to text("gone")),
            "list" to CborValue.Array(
                listOf(element("id" to text("1")), element("id" to text("2")), element("id" to text("3"))),
            ),
        )
        val fresh = CborValue.map(
            "name" to text("b"),
            "inner" to CborValue.map("known" to text("y")),
            "list" to CborValue.Array(
                // The third element moved to the front, the second changed,
                // the first is gone and a new one is at the end.
                listOf(element("id" to text("3")), element("id" to text("2b")), element("id" to text("4"))),
            ),
            "added" to text("new"),
        )
        assertEquals(
            CborValue.map(
                "future" to text("top"),
                "name" to text("b"),
                "inner" to CborValue.map("known" to text("y"), "future" to CborValue.Integer(7uL)),
                "list" to CborValue.Array(
                    listOf(
                        element("id" to text("3"), "future" to text("three")),
                        element("id" to text("2b")),
                        element("id" to text("4")),
                    ),
                ),
                "added" to text("new"),
            ),
            CipherBlob.carryOver(base, projected, fresh),
        )
        // A value of another kind is written anew.
        assertEquals(text("b"), CipherBlob.carryOver(CborValue.Integer(1uL), CborValue.Integer(1uL), text("b")))
    }

    @Test
    fun `builds an item of every type the app has`() {
        fun built(cipher: BitwardenCipher) = CipherBlob.read(CipherBlob.build(cipher), metadata)

        val login = metadata.copy(
            name = "Login",
            notes = "notes",
            type = BitwardenCipher.Type.Login,
            card = null,
            login = BitwardenCipher.Login(
                username = "user",
                uris = listOf(BitwardenCipher.Login.Uri(uri = "https://example.com")),
            ),
            fields = listOf(
                BitwardenCipher.Field(name = "f", value = "v", type = BitwardenCipher.Field.Type.Hidden),
            ),
            passwordHistory = listOf(BitwardenCipher.Login.PasswordHistory(password = "old")),
        )
        assertEquals(login.login, built(login).login)
        assertEquals(login.fields, built(login).fields)
        // The document always holds a date: the epoch stands for none.
        assertEquals(
            listOf(
                BitwardenCipher.Login.PasswordHistory(
                    password = "old",
                    lastUsedDate = Instant.fromEpochSeconds(0),
                ),
            ),
            built(login).passwordHistory,
        )

        // A login without a login, and an empty name: both are written.
        val empty = built(login.copy(name = null, login = null, fields = emptyList(), passwordHistory = emptyList()))
        assertEquals("", empty.name)
        assertEquals(BitwardenCipher.Login(uris = emptyList()), empty.login)

        // An environment and a GPG key travel as secure notes.
        listOf(
            BitwardenCipher.Type.SecureNote,
            BitwardenCipher.Type.GpgKey,
            BitwardenCipher.Type.Environment,
        ).forEach { type ->
            val note = built(metadata.copy(name = "Note", type = type, card = null))
            assertEquals(BitwardenCipher.Type.SecureNote, note.type)
            assertEquals(BitwardenCipher.SecureNote(), note.secureNote)
        }

        val card = metadata.copy(name = "Card", card = BitwardenCipher.Card(number = "4111"))
        assertEquals(card.card, built(card).card)
        val identity = metadata.copy(
            name = "Identity",
            type = BitwardenCipher.Type.Identity,
            card = null,
            identity = BitwardenCipher.Identity(firstName = "John"),
        )
        assertEquals(identity.identity, built(identity).identity)
        val sshKey = metadata.copy(
            name = "Key",
            type = BitwardenCipher.Type.SshKey,
            card = null,
            sshKey = BitwardenCipher.SshKey(privateKey = "private", publicKey = "public", fingerprint = "print"),
        )
        assertEquals(sshKey.sshKey, built(sshKey).sshKey)
    }

    @Test
    fun `builds a bank account as text`() {
        fun built(cipher: BitwardenCipher) = CipherBlob.read(CipherBlob.build(cipher), metadata)

        // Every value is text: the leading zeros stay, a missing value is null.
        val bankAccount = metadata.copy(
            name = "Bank",
            type = BitwardenCipher.Type.BankAccount,
            card = null,
            bankAccount = BitwardenCipher.BankAccount(
                bankName = "Bank",
                nameOnAccount = "Fixture Holder",
                accountType = "savings",
                accountNumber = "000123",
                routingNumber = "110000000",
                branchNumber = "0007",
                pin = "0042",
                swiftCode = "BANKUS33",
                iban = "DE89370400440532013000",
                bankContactPhone = "+1 555 0100",
            ),
        )
        assertEquals(BitwardenCipher.Type.BankAccount, built(bankAccount).type)
        assertEquals(bankAccount.bankAccount, built(bankAccount).bankAccount)
        assertEquals(bankAccount.bankAccount, built(built(bankAccount)).bankAccount)
        val partial = bankAccount.copy(bankAccount = BitwardenCipher.BankAccount(iban = "DE89370400440532013000"))
        assertEquals(partial.bankAccount, built(partial).bankAccount)
        assertEquals(BitwardenCipher.BankAccount(), built(bankAccount.copy(bankAccount = null)).bankAccount)
    }

    @Test
    fun `builds a driver's license as text`() {
        fun built(cipher: BitwardenCipher) = CipherBlob.read(CipherBlob.build(cipher), metadata)

        // Every value is text: a date is kept as it is written, a missing value is null.
        val driversLicense = metadata.copy(
            name = "License",
            type = BitwardenCipher.Type.DriversLicense,
            card = null,
            driversLicense = BitwardenCipher.DriversLicense(
                firstName = "Fixture",
                middleName = "Middle",
                lastName = "Holder",
                dateOfBirth = "1990-02-03",
                licenseNumber = "007-123",
                issuingCountry = "NL",
                issuingState = "Noord-Holland",
                issueDate = "05/04/2021",
                expirationDate = "2031-04-05",
                issuingAuthority = "Fixture Licensing Office",
                licenseClass = "B",
            ),
        )
        assertEquals(BitwardenCipher.Type.DriversLicense, built(driversLicense).type)
        assertEquals(driversLicense.driversLicense, built(driversLicense).driversLicense)
        assertEquals(driversLicense.driversLicense, built(built(driversLicense)).driversLicense)
        val partial = driversLicense.copy(driversLicense = BitwardenCipher.DriversLicense(licenseNumber = "007-123"))
        assertEquals(partial.driversLicense, built(partial).driversLicense)
        assertEquals(
            BitwardenCipher.DriversLicense(),
            built(driversLicense.copy(driversLicense = null)).driversLicense,
        )
    }

    @Test
    fun `builds a passport as text`() {
        fun built(cipher: BitwardenCipher) = CipherBlob.read(CipherBlob.build(cipher), metadata)

        // Every value is text: a date is kept as it is written, a missing value is null.
        val passport = metadata.copy(
            name = "Passport",
            type = BitwardenCipher.Type.Passport,
            card = null,
            passport = BitwardenCipher.Passport(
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
            ),
        )
        assertEquals(BitwardenCipher.Type.Passport, built(passport).type)
        assertEquals(passport.passport, built(passport).passport)
        assertEquals(passport.passport, built(built(passport)).passport)
        val partial = passport.copy(passport = BitwardenCipher.Passport(passportNumber = "0F1234567"))
        assertEquals(partial.passport, built(partial).passport)
        assertEquals(
            BitwardenCipher.Passport(),
            built(passport.copy(passport = null)).passport,
        )
    }

    @Test
    fun `an empty list is left out and a missing value is null`() {
        val built = CipherBlob.build(
            metadata.copy(name = "Login", type = BitwardenCipher.Type.Login, card = null),
        )
        assertEquals(listOf("name", "notes", "typeData"), built.content().names())
        assertEquals(CborValue.Null, built.content()["notes"])
        assertEquals(
            listOf("type", "username", "password", "passwordRevisionDate", "totp"),
            built.typeData().names(),
        )
        assertEquals(CborValue.Null, built.typeData()["username"])
    }

    @Test
    fun `does not read a document of another version or type`() {
        assertEquals("Name", CipherBlob.read(document("1", "secureNote"), metadata).name)
        assertFailsWith<IllegalArgumentException> { CipherBlob.read(document("2", "secureNote"), metadata) }
        assertFailsWith<IllegalArgumentException> { CipherBlob.read(document("1", "starship"), metadata) }
    }

    @Test
    fun `does not read a malformed document`() {
        val valid = captured("login") as CborValue.Map
        fun malformed(change: (CborValue.Map) -> CborValue.Map) {
            val content = change(valid.content())
            assertFailsWith<IllegalArgumentException> {
                CipherBlob.read(valid.with("content", content), metadata)
            }
        }
        fun malformedLogin(name: String, value: CborValue?) = malformed { content ->
            content.with("typeData", content.typeData2().with(name, value))
        }

        // A name is required and is text.
        malformed { it.with("name", null) }
        malformed { it.with("name", CborValue.Integer(1uL)) }
        malformed { it.with("notes", CborValue.Integer(1uL)) }
        malformed { it.with("typeData", CborValue.Text("login")) }
        malformed { it.with("fields", CborValue.Text("fields")) }
        malformed { it.with("fields", CborValue.Array(listOf(CborValue.Text("field")))) }
        // A date that is no date, a member of another kind and values this app does not know.
        malformedLogin("passwordRevisionDate", CborValue.Text("yesterday"))
        malformedLogin("username", CborValue.True)
        malformedLogin("type", null)
        malformedLogin(
            "uris",
            CborValue.Array(listOf(CborValue.map("uri" to CborValue.Null, "match" to CborValue.Integer(99uL)))),
        )
        assertFailsWith<IllegalArgumentException> { CipherBlob.read(CborValue.Text("document"), metadata) }
        assertFailsWith<IllegalArgumentException> { CipherBlob.read(valid.with("version", null), metadata) }
    }

    /** A login with a passkey, written by hand: the captured account has none. */
    private fun passkeyLogin(
        algorithm: String = "ECDSA",
        curve: CborValue? = CborValue.Text("P-256"),
    ) = CborValue.map(
        "version" to CborValue.Text("1"),
        "content" to CborValue.map(
            "name" to CborValue.Text("Fixture passkey login"),
            "notes" to CborValue.Null,
            "typeData" to CborValue.map(
                "type" to CborValue.Text("login"),
                "username" to CborValue.Text("fixture-user"),
                "password" to CborValue.Null,
                "passwordRevisionDate" to CborValue.Null,
                "uris" to CborValue.Array(
                    listOf(
                        CborValue.map(
                            "uri" to CborValue.Text("https://keyguard.test"),
                            "match" to CborValue.Null,
                        ),
                    ),
                ),
                "totp" to CborValue.Null,
                "fido2Credentials" to CborValue.Array(
                    listOf(
                        CborValue.map(
                            "credentialId" to CborValue.Text("fixture-credential"),
                            "keyType" to CborValue.Text("public-key"),
                            "keyAlgorithm" to CborValue.Text(algorithm),
                            "keyCurve" to CborValue.Text("P-256"),
                            "keyValue" to CborValue.Text("fixture-key-value"),
                            "rpId" to CborValue.Text("keyguard.test"),
                            "userHandle" to CborValue.Text("fixture-handle"),
                            "userName" to CborValue.Text("fixture-user"),
                            "counter" to CborValue.Integer(3uL),
                            "rpName" to CborValue.Text("Keyguard Test"),
                            "userDisplayName" to CborValue.Text("Fixture User"),
                            "discoverable" to CborValue.True,
                            "creationDate" to CborValue.Text("2026-01-02T03:04:05Z"),
                        ).with("keyCurve", curve),
                    ),
                ),
            ),
        ),
    )

    private fun document(version: String, type: String) = CborValue.map(
        "version" to CborValue.Text(version),
        "content" to CborValue.map(
            "name" to CborValue.Text("Name"),
            "typeData" to CborValue.map(
                "type" to CborValue.Text(type),
                "secureNoteType" to CborValue.Integer(0uL),
            ),
        ),
    )

    private fun CborValue.content(): CborValue.Map = (this as CborValue.Map)["content"] as CborValue.Map

    private fun CborValue.typeData(): CborValue.Map = content()["typeData"] as CborValue.Map

    private fun CborValue.Map.typeData2(): CborValue.Map = this["typeData"] as CborValue.Map

    private fun CborValue.Map.names(): List<String> = entries.map { (it.first as CborValue.Text).value }

    /** Replaces the member [name] of a map, or removes it if [value] is `null`. */
    private fun CborValue.Map.with(name: String, value: CborValue?) = CborValue.Map(
        entries.mapNotNull { (key, item) ->
            if (key != CborValue.Text(name)) return@mapNotNull key to item
            value?.let { key to it }
        },
    )

    /** Adds [member] to the end of the type data of a document. */
    private fun CborValue.plusTypeData(member: Pair<String, CborValue>): CborValue.Map {
        val content = content()
        val typeData = CborValue.Map(content.typeData2().entries + (CborValue.Text(member.first) to member.second))
        return (this as CborValue.Map).with("content", content.with("typeData", typeData))
    }

    private companion object {
        val SUPPORTED_TYPES = setOf(
            "secureNote",
            "login",
            "card",
            "identity",
            "sshKey",
            "bankAccount",
            "driversLicense",
            "passport",
        )
    }
}
