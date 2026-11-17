package com.artemchep.keyguard.common.service.credentialexchange

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.service.credentialexchange.impl.CxfImportSecretMapper
import com.artemchep.keyguard.common.service.credentialexchange.impl.CxfSecretMapper
import com.artemchep.keyguard.common.service.credentialexchange.impl.mapDriversLicense
import com.artemchep.keyguard.common.service.credentialexchange.model.CxfCredential
import com.artemchep.keyguard.common.service.credentialexchange.model.CxfCredentialType
import com.artemchep.keyguard.common.service.credentialexchange.model.CxfEditableField
import com.artemchep.keyguard.test.FakeSshKeyImportService
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * A driver's license maps to the CXF `drivers-license` credential both ways.
 */
class CxfDriversLicenseTest {
    private val now = Instant.parse("2024-01-30T14:09:33Z")

    private val exportMapper = CxfSecretMapper(
        sshKeyPkcs8Exporter = FakeSshKeyPkcs8Exporter(byteArrayOf(1, 2, 3, 4, 5, 6)),
    )

    private val importMapper = CxfImportSecretMapper(FakeSshKeyImportService())

    private val fullLicense = DSecret.DriversLicense(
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

    private fun licenseSecret(
        license: DSecret.DriversLicense,
        notes: String = "",
    ) = cxfSecret(
        type = DSecret.Type.DriversLicense,
        notes = notes,
    ).copy(
        driversLicense = license,
    )

    //
    // Export
    //

    @Test
    fun `export maps every member`() {
        assertEquals(
            CxfCredential.DriversLicense(
                fullName = field(CxfEditableField.FIELD_TYPE_STRING, "Dana Q Example"),
                birthDate = field(CxfEditableField.FIELD_TYPE_DATE, "1990-01-02"),
                issueDate = field(CxfEditableField.FIELD_TYPE_DATE, "2020-01-02"),
                expiryDate = field(CxfEditableField.FIELD_TYPE_DATE, "2030-01-02"),
                issuingAuthority = field(CxfEditableField.FIELD_TYPE_STRING, "DMV"),
                territory = field(CxfEditableField.FIELD_TYPE_SUBDIVISION_CODE, "OR"),
                country = field(CxfEditableField.FIELD_TYPE_COUNTRY_CODE, "US"),
                licenseNumber = field(CxfEditableField.FIELD_TYPE_CONCEALED_STRING, "DL123456"),
                licenseClass = field(CxfEditableField.FIELD_TYPE_STRING, "C"),
            ),
            mapDriversLicense(fullLicense),
        )
    }

    @Test
    fun `export leaves out a date that is not an ISO date`() {
        val credential = mapDriversLicense(
            DSecret.DriversLicense(
                dateOfBirth = "02/01/1990",
                issueDate = "2020-13-40",
                expirationDate = " 2030-01-02 ",
            ),
        )
        assertNull(credential?.birthDate)
        assertNull(credential?.issueDate)
        // Surrounding whitespace is not part of the date.
        assertEquals(field(CxfEditableField.FIELD_TYPE_DATE, "2030-01-02"), credential?.expiryDate)
    }

    @Test
    fun `export joins the name parts that are set`() {
        val credential = mapDriversLicense(
            DSecret.DriversLicense(
                firstName = "Dana",
                middleName = "  ",
                lastName = "Example",
            ),
        )
        assertEquals(field(CxfEditableField.FIELD_TYPE_STRING, "Dana Example"), credential?.fullName)
        assertEquals(
            field(CxfEditableField.FIELD_TYPE_STRING, "Example"),
            mapDriversLicense(DSecret.DriversLicense(lastName = "Example"))?.fullName,
        )
    }

    @Test
    fun `export of a license with nothing set is null`() {
        assertNull(mapDriversLicense(DSecret.DriversLicense()))
        // A date that is not exported is not content either.
        assertNull(mapDriversLicense(DSecret.DriversLicense(expirationDate = "soon", firstName = " ")))
    }

    @Test
    fun `export emits the license beside the note`() {
        val result = exportMapper.buildItem(licenseSecret(fullLicense, notes = "a note"), CxfCredentialType.ALL)
        assertTrue(result.skips.isEmpty, result.skips.toString())
        assertEquals(
            listOf(CxfCredential.DriversLicense::class, CxfCredential.Note::class),
            result.item?.credentials?.map { it::class },
        )
    }

    @Test
    fun `export withholds the license when drivers-license is not requested`() {
        val secret = licenseSecret(fullLicense, notes = "a note")
        val result = exportMapper.buildItem(secret, setOf(CxfCredentialType.Note))
        assertEquals(
            listOf(CxfCredential.Note::class),
            result.item?.credentials?.map { it::class },
        )
        assertTrue(result.skips.isEmpty, result.skips.toString())

        // Filtered away entirely, the item is not counted as lost either.
        val filtered = exportMapper.buildItem(secret, setOf(CxfCredentialType.Passkey))
        assertNull(filtered.item)
        assertTrue(filtered.skips.isEmpty, filtered.skips.toString())
    }

    @Test
    fun `an identity's license number still exports as its custom field`() {
        val secret = cxfSecret(
            type = DSecret.Type.Identity,
            identity = DSecret.Identity(licenseNumber = "DL123456"),
        )
        val credential = assertIs<CxfCredential.CustomFields>(
            exportMapper.buildItem(secret, CxfCredentialType.ALL).item?.credentials?.single(),
        )
        assertEquals(listOf("License Number"), credential.fields.map { it.label })
    }

    //
    // Import
    //

    @Test
    fun `import creates a driver's license`() {
        val result = importMapper.mapItem(
            item = cxfImportItem(
                title = "License",
                credentials = listOf(
                    CxfCredential.DriversLicense(
                        fullName = plain("Dana Q Example"),
                        birthDate = field(CxfEditableField.FIELD_TYPE_DATE, "1990-01-02"),
                        issueDate = field(CxfEditableField.FIELD_TYPE_DATE, "02.01.2020"),
                        expiryDate = field(CxfEditableField.FIELD_TYPE_DATE, " 2030-01-02"),
                        issuingAuthority = plain("DMV"),
                        territory = field(CxfEditableField.FIELD_TYPE_SUBDIVISION_CODE, "OR"),
                        country = field(CxfEditableField.FIELD_TYPE_COUNTRY_CODE, "US"),
                        licenseNumber = field(CxfEditableField.FIELD_TYPE_CONCEALED_STRING, "DL123456"),
                        licenseClass = plain("C"),
                    ),
                ),
            ),
            now = now,
        )
        assertEquals(0, result.skips.totalCount)
        val request = result.requests.single()
        assertEquals(DSecret.Type.DriversLicense, request.type)
        assertEquals("License", request.title)
        assertEquals(
            CreateRequest.DriversLicense(
                // The first word is the first name, the rest the last name.
                firstName = "Dana",
                lastName = "Q Example",
                // The dates are kept as they are written.
                dateOfBirth = "1990-01-02",
                licenseNumber = "DL123456",
                issuingCountry = "US",
                issuingState = "OR",
                issueDate = "02.01.2020",
                expirationDate = " 2030-01-02",
                issuingAuthority = "DMV",
                licenseClass = "C",
            ),
            request.driversLicense,
        )
        assertEquals(CreateRequest.Identity(), request.identity)
        assertTrue(request.fields.isEmpty())
    }

    @Test
    fun `import titles an untitled license after the full name`() {
        val request = importMapper.mapItem(
            item = cxfImportItem(
                title = " ",
                credentials = listOf(CxfCredential.DriversLicense(fullName = plain("Dana"))),
            ),
            now = now,
        ).requests.single()
        assertEquals("Dana", request.title)
        assertEquals(CreateRequest.DriversLicense(firstName = "Dana"), request.driversLicense)
    }

    @Test
    fun `import of an identity and a license gives two items`() {
        val result = importMapper.mapItem(
            item = cxfImportItem(
                credentials = listOf(
                    CxfCredential.PersonName(given = plain("Alice"), surname = plain("Example")),
                    CxfCredential.DriversLicense(
                        fullName = plain("Dana Example"),
                        licenseNumber = field(CxfEditableField.FIELD_TYPE_CONCEALED_STRING, "DL123456"),
                    ),
                    CxfCredential.Note(content = plain("a note")),
                ),
            ),
            now = now,
        )
        assertEquals(0, result.skips.totalCount)
        val (identity, license) = result.requests
        assertEquals(DSecret.Type.Identity, identity.type)
        assertEquals("Alice", identity.identity.firstName)
        // The license fills nothing of the identity.
        assertNull(identity.identity.licenseNumber)
        assertTrue(identity.fields.isEmpty())
        assertEquals(DSecret.Type.DriversLicense, license.type)
        assertEquals(
            CreateRequest.DriversLicense(
                firstName = "Dana",
                lastName = "Example",
                licenseNumber = "DL123456",
            ),
            license.driversLicense,
        )
        // The note goes with every request of the item.
        assertEquals("a note", identity.note)
        assertEquals("a note", license.note)
    }

    @Test
    fun `import keeps the first license and counts the other`() {
        val result = importMapper.mapItem(
            item = cxfImportItem(
                credentials = listOf(
                    CxfCredential.DriversLicense(licenseNumber = plain("A")),
                    CxfCredential.DriversLicense(licenseNumber = plain("B")),
                ),
            ),
            now = now,
        )
        assertEquals("A", result.requests.single().driversLicense.licenseNumber)
        assertEquals(1, result.skips.totalCount)
    }

    //
    // Round trip
    //

    @Test
    fun `a license round-trips through the exporter and the importer`() {
        val result = CxfRoundTripHarness(now = now).roundTrip(
            secrets = listOf(licenseSecret(fullLicense, notes = "a note")),
        )
        assertTrue(result.exportSkips.isEmpty, result.exportSkips.toString())
        assertEquals(0, result.plan.skips.totalCount)
        val request = result.plan.items.single().request
        assertEquals(DSecret.Type.DriversLicense, request.type)
        assertEquals("a note", request.note)
        assertEquals(
            CreateRequest.DriversLicense(
                // The middle name joins the last name: CXF has a single full name.
                firstName = "Dana",
                lastName = "Q Example",
                dateOfBirth = "1990-01-02",
                licenseNumber = "DL123456",
                issuingCountry = "US",
                issuingState = "OR",
                issueDate = "2020-01-02",
                expirationDate = "2030-01-02",
                issuingAuthority = "DMV",
                licenseClass = "C",
            ),
            request.driversLicense,
        )
    }
}

private fun field(
    fieldType: String,
    value: String,
) = CxfEditableField(
    fieldType = fieldType,
    value = value,
)
