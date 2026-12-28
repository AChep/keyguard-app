package com.artemchep.keyguard.common.service.credentialexchange

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.service.credentialexchange.impl.CxfImportSecretMapper
import com.artemchep.keyguard.common.service.credentialexchange.impl.mapPassport
import com.artemchep.keyguard.common.service.credentialexchange.model.CxfCredential
import com.artemchep.keyguard.common.service.credentialexchange.model.CxfEditableField
import com.artemchep.keyguard.test.FakeSshKeyImportService
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * A passport maps to the CXF `passport` credential both ways.
 */
class CxfPassportTest {
    private val now = Instant.parse("2024-01-30T14:09:33Z")

    private val importMapper = CxfImportSecretMapper(FakeSshKeyImportService())

    private val fullPassport = DSecret.Passport(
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

    //
    // Export
    //

    @Test
    fun `export maps every member`() {
        assertEquals(
            CxfCredential.Passport(
                issuingCountry = field(CxfEditableField.FIELD_TYPE_COUNTRY_CODE, "NL"),
                nationality = field(CxfEditableField.FIELD_TYPE_STRING, "Dutch"),
                fullName = field(CxfEditableField.FIELD_TYPE_STRING, "Fixture Holder"),
                birthDate = field(CxfEditableField.FIELD_TYPE_DATE, "1988-07-09"),
                birthPlace = field(CxfEditableField.FIELD_TYPE_STRING, "Fixture City"),
                sex = field(CxfEditableField.FIELD_TYPE_STRING, "X"),
                issueDate = field(CxfEditableField.FIELD_TYPE_DATE, "2022-06-07"),
                expiryDate = field(CxfEditableField.FIELD_TYPE_DATE, "2032-06-07"),
                issuingAuthority = field(CxfEditableField.FIELD_TYPE_STRING, "Fixture Passport Office"),
                passportType = field(CxfEditableField.FIELD_TYPE_STRING, "P"),
                passportNumber = field(CxfEditableField.FIELD_TYPE_CONCEALED_STRING, "0F1234567"),
                nationalIdentificationNumber = field(CxfEditableField.FIELD_TYPE_CONCEALED_STRING, "000123456"),
            ),
            mapPassport(fullPassport),
        )
    }

    @Test
    fun `export leaves out a date that is not an ISO date`() {
        val credential = mapPassport(
            DSecret.Passport(
                dateOfBirth = "09/07/1988",
                issueDate = "2022-13-40",
                expirationDate = " 2032-06-07 ",
            ),
        )
        assertNull(credential?.birthDate)
        assertNull(credential?.issueDate)
        // Surrounding whitespace is not part of the date.
        assertEquals(field(CxfEditableField.FIELD_TYPE_DATE, "2032-06-07"), credential?.expiryDate)
    }

    @Test
    fun `export joins the name parts that are set`() {
        val credential = mapPassport(
            DSecret.Passport(
                givenName = " Fixture ",
                surname = "Holder",
            ),
        )
        assertEquals(field(CxfEditableField.FIELD_TYPE_STRING, "Fixture Holder"), credential?.fullName)
        assertEquals(
            field(CxfEditableField.FIELD_TYPE_STRING, "Holder"),
            mapPassport(DSecret.Passport(givenName = "  ", surname = "Holder"))?.fullName,
        )
    }

    @Test
    fun `export of a passport with nothing set is null`() {
        assertNull(mapPassport(DSecret.Passport()))
        // A date that is not exported is not content either.
        assertNull(mapPassport(DSecret.Passport(expirationDate = "soon", givenName = " ")))
    }

    //
    // Import
    //

    @Test
    fun `import creates a passport`() {
        val result = importMapper.mapItem(
            item = cxfImportItem(
                title = "Passport",
                credentials = listOf(
                    CxfCredential.Passport(
                        issuingCountry = field(CxfEditableField.FIELD_TYPE_COUNTRY_CODE, "NL"),
                        nationality = plain("Dutch"),
                        fullName = plain("Fixture Holder"),
                        birthDate = field(CxfEditableField.FIELD_TYPE_DATE, "1988-07-09"),
                        birthPlace = plain("Fixture City"),
                        sex = plain("X"),
                        issueDate = field(CxfEditableField.FIELD_TYPE_DATE, "07.06.2022"),
                        expiryDate = field(CxfEditableField.FIELD_TYPE_DATE, " 2032-06-07"),
                        issuingAuthority = plain("Fixture Passport Office"),
                        passportType = plain("P"),
                        passportNumber = field(CxfEditableField.FIELD_TYPE_CONCEALED_STRING, "0F1234567"),
                        nationalIdentificationNumber = field(
                            CxfEditableField.FIELD_TYPE_CONCEALED_STRING,
                            "000123456",
                        ),
                    ),
                    CxfCredential.Note(content = plain("a note")),
                ),
            ),
            now = now,
        )
        assertEquals(0, result.skips.totalCount)
        val request = result.requests.single()
        assertEquals(DSecret.Type.Passport, request.type)
        assertEquals("Passport", request.title)
        assertEquals("a note", request.note)
        assertEquals(
            CreateRequest.Passport(
                surname = "Holder",
                givenName = "Fixture",
                // The dates are kept as they are written.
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
                expirationDate = " 2032-06-07",
            ),
            request.passport,
        )
        assertEquals(CreateRequest.Identity(), request.identity)
        assertTrue(request.fields.isEmpty())
    }

    @Test
    fun `import splits the full name into the given name and the surname`() {
        fun importedName(fullName: String) = importMapper.mapItem(
            item = cxfImportItem(
                credentials = listOf(CxfCredential.Passport(fullName = plain(fullName))),
            ),
            now = now,
        ).requests.single().passport

        // The first word is the given name, the rest the surname.
        assertEquals(
            CreateRequest.Passport(givenName = "Fixture", surname = "van der Holder"),
            importedName("  Fixture van der Holder "),
        )
        assertEquals(CreateRequest.Passport(givenName = "Fixture"), importedName("Fixture"))
    }

    @Test
    fun `import titles an untitled passport after the full name`() {
        val request = importMapper.mapItem(
            item = cxfImportItem(
                title = " ",
                credentials = listOf(CxfCredential.Passport(fullName = plain("Fixture Holder"))),
            ),
            now = now,
        ).requests.single()
        assertEquals("Fixture Holder", request.title)
        assertEquals(
            CreateRequest.Passport(givenName = "Fixture", surname = "Holder"),
            request.passport,
        )
    }

    @Test
    fun `import of a passport with nothing set produces no passport`() {
        val result = importMapper.mapItem(
            item = cxfImportItem(
                credentials = listOf(
                    CxfCredential.Passport(sex = plain(" ")),
                    CxfCredential.Note(content = plain("a note")),
                ),
            ),
            now = now,
        )
        val request = result.requests.single()
        assertEquals(DSecret.Type.SecureNote, request.type)
        assertEquals("a note", request.note)
    }
}

private fun field(
    fieldType: String,
    value: String,
) = CxfEditableField(
    fieldType = fieldType,
    value = value,
)
