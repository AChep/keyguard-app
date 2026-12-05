package com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.codec

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.buildEntry
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.createTestCipherCodec
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.testBitwardenCipher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid

class KeePassPassportCodecTest {
    private val codec = KeePassPassportCodec()

    @Test
    fun `encode-decode preserves every member`() {
        val (decoded, scope) = roundTrip(passport())

        assertEquals(passport(), decoded)
        assertTrue(scope.getAvailableFields().isEmpty())
    }

    @Test
    fun `encode conceals only the passport and national identification numbers`() {
        val writes = codec.encode(passport())
            .associate { it.key to it.value }

        assertEquals(
            setOf(
                KeePassFieldKey.PASSPORT_PASSPORT_NUMBER,
                KeePassFieldKey.PASSPORT_NATIONAL_IDENTIFICATION_NUMBER,
            ),
            writes.filterValues { it is EntryValue.Encrypted }.keys,
        )
        assertEquals(
            listOf(
                "passport_surname",
                "passport_givenName",
                "passport_dateOfBirth",
                "passport_sex",
                "passport_birthPlace",
                "passport_nationality",
                "passport_issuingCountry",
                "passport_passportNumber",
                "passport_passportType",
                "passport_nationalIdentificationNumber",
                "passport_issuingAuthority",
                "passport_issueDate",
                "passport_expirationDate",
            ),
            writes.keys.toList(),
        )
    }

    @Test
    fun `encode-decode keeps a missing member missing, an empty one empty and a date verbatim`() {
        val passport = BitwardenCipher.Passport(
            givenName = "",
            passportNumber = "0F1234567",
            expirationDate = "07/06/2032",
        )

        val writes = codec.encode(passport)
        assertEquals(
            listOf(
                KeePassFieldKey.PASSPORT_GIVEN_NAME,
                KeePassFieldKey.PASSPORT_PASSPORT_NUMBER,
                KeePassFieldKey.PASSPORT_EXPIRATION_DATE,
            ),
            writes.map { it.key },
        )
        assertEquals(passport, roundTrip(passport).first)
    }

    @Test
    fun `decode leaves the fields it does not read`() {
        val entry = Entry(
            uuid = Uuid.parse("00000000-0000-0000-0000-000000000001"),
            fields = EntryFields.of(
                KeePassFieldKey.PASSPORT_PASSPORT_TYPE to EntryValue.Plain("P"),
                "passport_unknown" to EntryValue.Plain("kept"),
                "Other" to EntryValue.Encrypted(EncryptedValue.fromString("secret")),
            ),
        )
        val scope = DecodeToCipherScope(entry)

        assertEquals(
            BitwardenCipher.Passport(passportType = "P"),
            codec.decode(scope),
        )
        assertEquals(setOf("passport_unknown", "Other"), scope.getAvailableFields().keys)
    }

    private fun roundTrip(
        passport: BitwardenCipher.Passport,
    ): Pair<BitwardenCipher.Passport, DecodeToCipherScope> {
        val writes = codec.encode(passport)
        val entry = Entry(
            uuid = Uuid.parse("00000000-0000-0000-0000-000000000001"),
            fields = EntryFields.of(*writes.map { it.key to it.value }.toTypedArray()),
        )
        val scope = DecodeToCipherScope(entry)
        return codec.decode(scope) to scope
    }
}

class KeePassCipherCodecPassportTest {
    private val codec = createTestCipherCodec()

    @Test
    fun `decode reads a Passport entry and keeps the other fields`() = runTest {
        val remote = buildEntry(
            title = "Passport",
            extraFields = linkedMapOf(
                "Keyguard: Entry Type" to EntryValue.Plain("Passport"),
                KeePassFieldKey.PASSPORT_GIVEN_NAME to EntryValue.Plain("Fixture"),
                KeePassFieldKey.PASSPORT_PASSPORT_NUMBER to
                    EntryValue.Encrypted(EncryptedValue.fromString("0F1234567")),
                KeePassFieldKey.PASSPORT_EXPIRATION_DATE to EntryValue.Plain("2032-06-07"),
                "Office" to EntryValue.Plain("Main St"),
            ),
        )

        val decoded = codec.decode(
            accountId = "account",
            folderId = null,
            cipherId = "cipher",
            remote = remote,
            local = null,
            revisionDate = REVISION_DATE,
            binaries = emptyMap(),
        )

        assertEquals(BitwardenCipher.Type.Passport, decoded.type)
        assertEquals(
            BitwardenCipher.Passport(
                givenName = "Fixture",
                passportNumber = "0F1234567",
                expirationDate = "2032-06-07",
            ),
            decoded.passport,
        )
        assertNull(decoded.secureNote)
        assertNull(decoded.login)
        assertNull(decoded.identity)
        assertEquals(
            listOf(
                BitwardenCipher.Field(
                    name = "Office",
                    value = "Main St",
                    type = BitwardenCipher.Field.Type.Text,
                ),
            ),
            decoded.fields,
        )
    }

    @Test
    fun `a passport round-trips with its numbers protected`() = runTest {
        val local = passportCipher()

        val encoded = codec.encode(
            local = local,
            remote = null,
            existingBinaries = emptyMap(),
        )
        val fields = encoded.entry.fields
        assertEquals("Passport", fields["Keyguard: Entry Type"]?.content)
        assertIs<EntryValue.Encrypted>(fields[KeePassFieldKey.PASSPORT_PASSPORT_NUMBER])
        assertIs<EntryValue.Encrypted>(fields[KeePassFieldKey.PASSPORT_NATIONAL_IDENTIFICATION_NUMBER])
        assertIs<EntryValue.Plain>(fields[KeePassFieldKey.PASSPORT_GIVEN_NAME])
        assertIs<EntryValue.Plain>(fields[KeePassFieldKey.PASSPORT_EXPIRATION_DATE])
        assertNull(fields[KeePassFieldKey.PASSPORT_BIRTH_PLACE])

        val decoded = codec.decode(
            accountId = local.accountId,
            folderId = null,
            cipherId = local.cipherId,
            remote = encoded.entry,
            local = null,
            revisionDate = REVISION_DATE,
            binaries = encoded.binaryAdditions,
        )
        assertEquals(BitwardenCipher.Type.Passport, decoded.type)
        assertEquals(local.passport, decoded.passport)
        assertEquals(local.fields, decoded.fields)

        // Organizing the item writes it again through the same codec.
        val reencoded = codec.encode(
            local = decoded,
            remote = encoded.entry,
            existingBinaries = emptyMap(),
        )
        assertEquals(
            fields.entries.associate { (key, value) -> key to value.content },
            reencoded.entry.fields.entries.associate { (key, value) -> key to value.content },
        )
    }
}

private val REVISION_DATE = Instant.parse("2024-01-01T00:00:00Z")

private fun passport() = BitwardenCipher.Passport(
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
)

/** A passport with an empty member, a non-ISO date and a field of the user. */
private fun passportCipher() = testBitwardenCipher(cipherId = "b0eebc99-9c0b-4ef8-bb6d-6bb9bd380a13").copy(
    revisionDate = REVISION_DATE,
    type = BitwardenCipher.Type.Passport,
    secureNote = null,
    passport = BitwardenCipher.Passport(
        givenName = "Fixture",
        surname = "",
        passportNumber = "0F1234567",
        nationalIdentificationNumber = "000123456",
        issueDate = "07.06.2022",
        expirationDate = "2032-06-07",
    ),
    fields = listOf(
        BitwardenCipher.Field(
            name = "Office",
            value = "Main St",
            type = BitwardenCipher.Field.Type.Text,
        ),
    ),
)
