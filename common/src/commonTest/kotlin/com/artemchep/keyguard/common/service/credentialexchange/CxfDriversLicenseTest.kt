package com.artemchep.keyguard.common.service.credentialexchange

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.service.credentialexchange.impl.CxfImportSecretMapper
import com.artemchep.keyguard.common.service.credentialexchange.impl.mapDriversLicense
import com.artemchep.keyguard.common.service.credentialexchange.model.CxfCredential
import com.artemchep.keyguard.common.service.credentialexchange.model.CxfEditableField
import com.artemchep.keyguard.test.FakeSshKeyImportService
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * A driver's license maps to the CXF `drivers-license` credential both ways.
 */
class CxfDriversLicenseTest {
    private val now = Instant.parse("2024-01-30T14:09:33Z")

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
    fun `import of an identity and a license puts the note on both`() {
        val (identity, license) = importMapper.mapItem(
            item = cxfImportItem(
                credentials = listOf(
                    CxfCredential.PersonName(given = plain("Alice")),
                    CxfCredential.DriversLicense(licenseNumber = plain("DL123456")),
                    CxfCredential.Note(content = plain("a note")),
                ),
            ),
            now = now,
        ).requests
        assertEquals(DSecret.Type.Identity, identity.type)
        assertEquals("a note", identity.note)
        assertEquals(DSecret.Type.DriversLicense, license.type)
        assertEquals("a note", license.note)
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
}

private fun field(
    fieldType: String,
    value: String,
) = CxfEditableField(
    fieldType = fieldType,
    value = value,
)
