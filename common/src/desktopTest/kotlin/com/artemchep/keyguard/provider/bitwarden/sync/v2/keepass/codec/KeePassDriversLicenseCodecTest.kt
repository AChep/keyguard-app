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

class KeePassDriversLicenseCodecTest {
    private val codec = KeePassDriversLicenseCodec()

    @Test
    fun `encode-decode preserves every member`() {
        val (decoded, scope) = roundTrip(driversLicense())

        assertEquals(driversLicense(), decoded)
        assertTrue(scope.getAvailableFields().isEmpty())
    }

    @Test
    fun `encode conceals only the license number`() {
        val writes = codec.encode(driversLicense())
            .associate { it.key to it.value }

        assertEquals(
            setOf(KeePassFieldKey.DRIVERS_LICENSE_LICENSE_NUMBER),
            writes.filterValues { it is EntryValue.Encrypted }.keys,
        )
        assertEquals(
            listOf(
                "driversLicense_firstName",
                "driversLicense_middleName",
                "driversLicense_lastName",
                "driversLicense_dateOfBirth",
                "driversLicense_licenseNumber",
                "driversLicense_issuingCountry",
                "driversLicense_issuingState",
                "driversLicense_issueDate",
                "driversLicense_expirationDate",
                "driversLicense_issuingAuthority",
                "driversLicense_licenseClass",
            ),
            writes.keys.toList(),
        )
    }

    @Test
    fun `encode-decode keeps a missing member missing, an empty one empty and a date verbatim`() {
        val driversLicense = BitwardenCipher.DriversLicense(
            firstName = "",
            licenseNumber = "D-0001",
            expirationDate = "01/02/2030",
        )

        val writes = codec.encode(driversLicense)
        assertEquals(
            listOf(
                KeePassFieldKey.DRIVERS_LICENSE_FIRST_NAME,
                KeePassFieldKey.DRIVERS_LICENSE_LICENSE_NUMBER,
                KeePassFieldKey.DRIVERS_LICENSE_EXPIRATION_DATE,
            ),
            writes.map { it.key },
        )
        assertEquals(driversLicense, roundTrip(driversLicense).first)
    }

    @Test
    fun `decode leaves the fields it does not read`() {
        val entry = Entry(
            uuid = Uuid.parse("00000000-0000-0000-0000-000000000001"),
            fields = EntryFields.of(
                KeePassFieldKey.DRIVERS_LICENSE_LICENSE_CLASS to EntryValue.Plain("C"),
                "driversLicense_unknown" to EntryValue.Plain("kept"),
                "Other" to EntryValue.Encrypted(EncryptedValue.fromString("secret")),
            ),
        )
        val scope = DecodeToCipherScope(entry)

        assertEquals(
            BitwardenCipher.DriversLicense(licenseClass = "C"),
            codec.decode(scope),
        )
        assertEquals(setOf("driversLicense_unknown", "Other"), scope.getAvailableFields().keys)
    }

    private fun roundTrip(
        driversLicense: BitwardenCipher.DriversLicense,
    ): Pair<BitwardenCipher.DriversLicense, DecodeToCipherScope> {
        val writes = codec.encode(driversLicense)
        val entry = Entry(
            uuid = Uuid.parse("00000000-0000-0000-0000-000000000001"),
            fields = EntryFields.of(*writes.map { it.key to it.value }.toTypedArray()),
        )
        val scope = DecodeToCipherScope(entry)
        return codec.decode(scope) to scope
    }
}

class KeePassCipherCodecDriversLicenseTest {
    private val codec = createTestCipherCodec()

    @Test
    fun `decode reads a Drivers License entry and keeps the other fields`() = runTest {
        val remote = buildEntry(
            title = "License",
            extraFields = linkedMapOf(
                "Keyguard: Entry Type" to EntryValue.Plain("Drivers License"),
                KeePassFieldKey.DRIVERS_LICENSE_FIRST_NAME to EntryValue.Plain("Dana"),
                KeePassFieldKey.DRIVERS_LICENSE_LICENSE_NUMBER to
                    EntryValue.Encrypted(EncryptedValue.fromString("DL123456")),
                KeePassFieldKey.DRIVERS_LICENSE_EXPIRATION_DATE to EntryValue.Plain("2030-01-02"),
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

        assertEquals(BitwardenCipher.Type.DriversLicense, decoded.type)
        assertEquals(
            BitwardenCipher.DriversLicense(
                firstName = "Dana",
                licenseNumber = "DL123456",
                expirationDate = "2030-01-02",
            ),
            decoded.driversLicense,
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
    fun `a driver's license round-trips with its number protected`() = runTest {
        val local = driversLicenseCipher()

        val encoded = codec.encode(
            local = local,
            remote = null,
            existingBinaries = emptyMap(),
        )
        val fields = encoded.entry.fields
        assertEquals("Drivers License", fields["Keyguard: Entry Type"]?.content)
        assertIs<EntryValue.Encrypted>(fields[KeePassFieldKey.DRIVERS_LICENSE_LICENSE_NUMBER])
        assertIs<EntryValue.Plain>(fields[KeePassFieldKey.DRIVERS_LICENSE_FIRST_NAME])
        assertIs<EntryValue.Plain>(fields[KeePassFieldKey.DRIVERS_LICENSE_EXPIRATION_DATE])
        assertNull(fields[KeePassFieldKey.DRIVERS_LICENSE_MIDDLE_NAME])

        val decoded = codec.decode(
            accountId = local.accountId,
            folderId = null,
            cipherId = local.cipherId,
            remote = encoded.entry,
            local = null,
            revisionDate = REVISION_DATE,
            binaries = encoded.binaryAdditions,
        )
        assertEquals(BitwardenCipher.Type.DriversLicense, decoded.type)
        assertEquals(local.driversLicense, decoded.driversLicense)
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

private fun driversLicense() = BitwardenCipher.DriversLicense(
    firstName = "Dana",
    middleName = "Q",
    lastName = "Example",
    dateOfBirth = "1990-01-02",
    licenseNumber = "DL123456",
    issuingCountry = "US",
    issuingState = "OR",
    issueDate = "2020-01-02",
    expirationDate = "2030-01-02",
    issuingAuthority = "DMV",
    licenseClass = "C",
)

/** A driver's license with an empty member, a non-ISO date and a field of the user. */
private fun driversLicenseCipher() = testBitwardenCipher(cipherId = "b0eebc99-9c0b-4ef8-bb6d-6bb9bd380a12").copy(
    revisionDate = REVISION_DATE,
    type = BitwardenCipher.Type.DriversLicense,
    secureNote = null,
    driversLicense = BitwardenCipher.DriversLicense(
        firstName = "Dana",
        lastName = "",
        licenseNumber = "DL123456",
        issueDate = "02.01.2020",
        expirationDate = "2030-01-02",
    ),
    fields = listOf(
        BitwardenCipher.Field(
            name = "Office",
            value = "Main St",
            type = BitwardenCipher.Field.Type.Text,
        ),
    ),
)
