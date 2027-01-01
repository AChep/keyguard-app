package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.copy.Base64ServiceJvm
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.ElementId
import com.artemchep.keyguard.crypto.CryptoGeneratorJvm
import com.artemchep.keyguard.feature.environments.EnvironmentDefinition
import com.artemchep.keyguard.feature.environments.EnvironmentFormat
import com.artemchep.keyguard.feature.home.vault.add.toBaselineRequest
import com.artemchep.keyguard.feature.nativeaccount.body.Bodies
import com.artemchep.keyguard.feature.nativeaccount.body.BodyLayout
import com.artemchep.keyguard.feature.nativeaccount.body.FormatNames
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestPasswordStrength
import com.artemchep.keyguard.provider.bitwarden.usecase.NATIVE_EDIT_PARTS
import com.artemchep.keyguard.provider.bitwarden.usecase.buildCipher
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeModelNames
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeStrictJson
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The edit's baseline against the builder: for an item
 * of each kind with every member, the row `of(baselineOf(item), item)` holds what the item holds
 * in every part the form edits, but where the round through the form alters it. Those parts are
 * listed here; an edit never signs them unless its user changes them.
 */
class NativeEditBaselineTest {
    private val account = newTestNativeAccount()
    private val ids = ItemIds(account.primitives)
    private val bodies = Bodies(BodyLayout.collectionItem(FormatNames.V1), ids)

    /** The parts where the row the baseline builds differs from [row]. */
    private fun differing(row: BitwardenCipher): Set<String> = runBlocking {
        val secret = row.toDomain(UploadTestPasswordStrength, revision = 1L)
        val built = buildCipher(
            cryptoGenerator = CryptoGeneratorJvm(),
            base64Service = Base64ServiceJvm(),
            getPasswordStrength = UploadTestPasswordStrength,
            gpgKeyMetadataResolver = null,
            request = secret.toBaselineRequest(TEST_NOW),
            now = TEST_NOW,
            old = row,
        )
        val body = { cipher: BitwardenCipher ->
            NativeStrictJson.encodeToJsonElement(BitwardenCipher.serializer(), cipher).jsonObject
        }
        val change = bodies.change(
            before = body(row),
            after = body(built),
            scope = NATIVE_EDIT_PARTS - NativeModelNames.cipherView,
            ordered = emptySet(),
            item = checkNotNull(ItemIds.item(row.cipherId)),
            collection = account.collection,
            time = CLOCK,
        )
        val orders = listOf(
            "/fields" to { c: BitwardenCipher -> c.fields.map { it.elementId.value } },
            "/login/uris" to { c: BitwardenCipher -> c.login?.uris.orEmpty().map { it.elementId.value } },
            "/login/fido2Credentials" to { c: BitwardenCipher ->
                c.login?.fido2Credentials.orEmpty().map { it.elementId.value }
            },
            "/tags" to { c: BitwardenCipher -> c.tags.map { it.name } },
            "/links" to { c: BitwardenCipher -> c.links.map { it.remoteCipherId } },
        ).filter { (_, of) -> of(row) != of(built) }.map { it.first }
        (change.set.map { it.path } + change.deleted + orders).toSet()
    }

    @Test
    fun `a login holds what the item holds but the addresses' checksums`() {
        val row = fullRow(ids, CLOCK)
        val uris = row.login!!.uris.map { "/login/uris/${it.elementId}" }
        // The builder works an address's checksum out anew, which the item does not hold.
        assertEquals(uris.toSet(), differing(row))
    }

    @Test
    fun `a card holds what the item holds`() {
        val row = noteRow("Card").copy(
            type = BitwardenCipher.Type.Card,
            secureNote = null,
            card = BitwardenCipher.Card(
                cardholderName = "Me",
                brand = "Visa",
                number = "4111111111111111",
                expMonth = "1",
                expYear = "2030",
                code = "123",
            ),
        )
        assertEquals(emptySet(), differing(row))
    }

    @Test
    fun `an identity holds what the item holds but a member it does not have, written empty`() {
        val row = noteRow("Identity").copy(
            type = BitwardenCipher.Type.Identity,
            secureNote = null,
            identity = BitwardenCipher.Identity(
                title = null,
                firstName = "A",
                middleName = "B",
                lastName = "C",
                address1 = "D",
                address2 = "E",
                address3 = "F",
                city = "G",
                state = "H",
                postalCode = "I",
                country = "J",
                company = "K",
                email = "L",
                phone = "M",
                ssn = "N",
                username = "O",
                passportNumber = "P",
                licenseNumber = "Q",
            ),
        )
        // The form shows a member that is not there as an empty text, and writes it so.
        assertEquals(setOf("/identity/title"), differing(row))
    }

    @Test
    fun `a bank account holds what the item holds but a text it does not have, written empty`() {
        val row = noteRow("Bank").copy(
            type = BitwardenCipher.Type.BankAccount,
            secureNote = null,
            bankAccount = BitwardenCipher.BankAccount(
                bankName = null,
                nameOnAccount = "A",
                accountType = null,
                accountNumber = "000123",
                routingNumber = "B",
                branchNumber = "C",
                pin = "D",
                swiftCode = "E",
                iban = "F",
                bankContactPhone = "G",
            ),
        )
        // The type of account is a choice, which stays unset.
        assertEquals(setOf("/bankAccount/bankName"), differing(row))
    }

    @Test
    fun `a driver's license holds what the item holds but a text it does not have, written empty`() {
        val row = noteRow("License").copy(
            type = BitwardenCipher.Type.DriversLicense,
            secureNote = null,
            driversLicense = BitwardenCipher.DriversLicense(
                firstName = "A",
                middleName = null,
                lastName = "B",
                dateOfBirth = null,
                licenseNumber = "C",
                issuingCountry = "D",
                issuingState = "E",
                issueDate = "2020-03-04",
                expirationDate = "2030-03-04",
                issuingAuthority = "F",
                licenseClass = "G",
            ),
        )
        // A date that is not there stays so.
        assertEquals(setOf("/driversLicense/middleName"), differing(row))
    }

    @Test
    fun `a passport holds what the item holds but a text it does not have, written empty`() {
        val row = noteRow("Passport").copy(
            type = BitwardenCipher.Type.Passport,
            secureNote = null,
            passport = BitwardenCipher.Passport(
                surname = "A",
                givenName = "B",
                dateOfBirth = "1990-01-02",
                sex = null,
                birthPlace = "C",
                nationality = "D",
                issuingCountry = "E",
                passportNumber = "F",
                passportType = "G",
                nationalIdentificationNumber = "H",
                issuingAuthority = "I",
                issueDate = null,
                expirationDate = "2030-03-04",
            ),
        )
        assertEquals(setOf("/passport/sex"), differing(row))
    }

    @Test
    fun `an SSH key holds what the item holds`() {
        val row = noteRow("Key").copy(
            type = BitwardenCipher.Type.SshKey,
            secureNote = null,
            sshKey = BitwardenCipher.SshKey(
                privateKey = "private",
                publicKey = "public",
                fingerprint = "SHA256:x",
                certificate = "ssh-ed25519-cert-v01@openssh.com AAAA",
                bookmarks = listOf(BitwardenCipher.SshKey.Bookmark(name = "Host", url = "ssh://me@host")),
            ),
        )
        assertEquals(emptySet(), differing(row))
    }

    @Test
    fun `an environment baseline leaves custom fields untouched`() {
        val row = noteRow("Environment").copy(
            type = BitwardenCipher.Type.Environment,
            environment = BitwardenCipher.Environment(document = EnvironmentFormat.encode(EnvironmentDefinition())),
            fields = listOf(
                BitwardenCipher.Field(
                    name = "Extra",
                    type = BitwardenCipher.Field.Type.Hidden,
                    elementId = ElementId(ids.drawn(CLOCK)),
                ),
            ),
        )
        assertEquals(emptySet(), differing(row))
    }

    @Test
    fun `a note holds what the item holds`() {
        assertEquals(emptySet(), differing(noteRow("Note", notes = "Text")))
    }

    private companion object {
        const val CLOCK = 1_794_960_000_000uL
    }
}
