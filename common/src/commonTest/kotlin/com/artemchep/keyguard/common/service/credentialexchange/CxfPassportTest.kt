package com.artemchep.keyguard.common.service.credentialexchange

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.service.credentialexchange.impl.CxfImportSecretMapper
import com.artemchep.keyguard.common.service.credentialexchange.impl.CxfSecretMapper
import com.artemchep.keyguard.common.service.credentialexchange.impl.mapPassport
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
 * A passport maps to the CXF `passport` credential both ways.
 */
class CxfPassportTest {
    private val now = Instant.parse("2024-01-30T14:09:33Z")

    private val exportMapper = CxfSecretMapper(
        sshKeyPkcs8Exporter = FakeSshKeyPkcs8Exporter(byteArrayOf(1, 2, 3, 4, 5, 6)),
    )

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

    private fun passportSecret(
        passport: DSecret.Passport,
        notes: String = "",
    ) = cxfSecret(
        type = DSecret.Type.Passport,
        notes = notes,
    ).copy(
        passport = passport,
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

    @Test
    fun `export emits the passport beside the note`() {
        val result = exportMapper.buildItem(passportSecret(fullPassport, notes = "a note"), CxfCredentialType.ALL)
        assertTrue(result.skips.isEmpty, result.skips.toString())
        assertEquals(
            listOf(CxfCredential.Passport::class, CxfCredential.Note::class),
            result.item?.credentials?.map { it::class },
        )
    }

    @Test
    fun `export withholds the passport when passport is not requested`() {
        val secret = passportSecret(fullPassport, notes = "a note")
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
    fun `an identity's passport number still exports as its custom field`() {
        val secret = cxfSecret(
            type = DSecret.Type.Identity,
            identity = DSecret.Identity(passportNumber = "0F1234567"),
        )
        val credential = assertIs<CxfCredential.CustomFields>(
            exportMapper.buildItem(secret, CxfCredentialType.ALL).item?.credentials?.single(),
        )
        assertEquals(listOf("Passport Number"), credential.fields.map { it.label })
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
                ),
            ),
            now = now,
        )
        assertEquals(0, result.skips.totalCount)
        val request = result.requests.single()
        assertEquals(DSecret.Type.Passport, request.type)
        assertEquals("Passport", request.title)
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

    @Test
    fun `import of an identity and a passport gives two items`() {
        val result = importMapper.mapItem(
            item = cxfImportItem(
                credentials = listOf(
                    CxfCredential.PersonName(given = plain("Alice"), surname = plain("Example")),
                    CxfCredential.Passport(
                        fullName = plain("Fixture Holder"),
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
        val (identity, passport) = result.requests
        assertEquals(DSecret.Type.Identity, identity.type)
        assertEquals("Alice", identity.identity.firstName)
        // The passport fills nothing of the identity.
        assertNull(identity.identity.passportNumber)
        assertNull(identity.identity.ssn)
        assertTrue(identity.fields.isEmpty())
        assertEquals(DSecret.Type.Passport, passport.type)
        assertEquals(
            CreateRequest.Passport(
                surname = "Holder",
                givenName = "Fixture",
                passportNumber = "0F1234567",
                nationalIdentificationNumber = "000123456",
            ),
            passport.passport,
        )
        // The note goes with every request of the item.
        assertEquals("a note", identity.note)
        assertEquals("a note", passport.note)
    }

    @Test
    fun `import keeps the first passport and counts the other`() {
        val result = importMapper.mapItem(
            item = cxfImportItem(
                credentials = listOf(
                    CxfCredential.Passport(passportNumber = plain("A")),
                    CxfCredential.Passport(passportNumber = plain("B")),
                ),
            ),
            now = now,
        )
        assertEquals("A", result.requests.single().passport.passportNumber)
        assertEquals(1, result.skips.totalCount)
    }

    @Test
    fun `import puts an identity's passport number field back into the identity`() {
        val request = importMapper.mapItem(
            item = cxfImportItem(
                credentials = listOf(
                    CxfCredential.PersonName(given = plain("Alice")),
                    CxfCredential.CustomFields(
                        fields = listOf(
                            CxfEditableField(
                                fieldType = CxfEditableField.FIELD_TYPE_CONCEALED_STRING,
                                value = "0F1234567",
                                label = "Passport Number",
                            ),
                        ),
                    ),
                ),
            ),
            now = now,
        ).requests.single()
        assertEquals(DSecret.Type.Identity, request.type)
        assertEquals("0F1234567", request.identity.passportNumber)
        assertTrue(request.fields.isEmpty())
    }

    //
    // Round trip
    //

    @Test
    fun `a passport round-trips through the exporter and the importer`() {
        val result = CxfRoundTripHarness(now = now).roundTrip(
            secrets = listOf(passportSecret(fullPassport, notes = "a note")),
        )
        assertTrue(result.exportSkips.isEmpty, result.exportSkips.toString())
        assertEquals(0, result.plan.skips.totalCount)
        val request = result.plan.items.single().request
        assertEquals(DSecret.Type.Passport, request.type)
        assertEquals("a note", request.note)
        assertEquals(
            CreateRequest.Passport(
                surname = fullPassport.surname,
                givenName = fullPassport.givenName,
                dateOfBirth = fullPassport.dateOfBirth,
                sex = fullPassport.sex,
                birthPlace = fullPassport.birthPlace,
                nationality = fullPassport.nationality,
                issuingCountry = fullPassport.issuingCountry,
                passportNumber = fullPassport.passportNumber,
                passportType = fullPassport.passportType,
                nationalIdentificationNumber = fullPassport.nationalIdentificationNumber,
                issuingAuthority = fullPassport.issuingAuthority,
                issueDate = fullPassport.issueDate,
                expirationDate = fullPassport.expirationDate,
            ),
            request.passport,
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
