package com.artemchep.keyguard.common.service.imports

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.feature.imports.ImportState
import com.artemchep.keyguard.feature.imports.toUiCounts
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest

/**
 * A passport imports as a passport, with every value as written: a date in
 * another format than `YYYY-MM-DD` stays as it is.
 */
class BitwardenJsonPassportImportTest {
    @Test
    fun `a passport imports with all its values`() = runTest {
        val plan = parseImportPlan(
            format = ImportFormatId.Bitwarden,
            text = """
                {"encrypted": false, "items": [
                  {"id": "p1", "type": 8, "name": "Passport", "notes": "note",
                   "fields": [{"name": "Extra", "value": "1", "type": 0}],
                   "passport": {
                     "surname": "Holder",
                     "givenName": "Fixture",
                     "dateOfBirth": "1988-07-09",
                     "sex": "X",
                     "birthPlace": "Fixture City",
                     "nationality": "Dutch",
                     "issuingCountry": "NL",
                     "passportNumber": "0F1234567",
                     "passportType": "P",
                     "nationalIdentificationNumber": "000123456",
                     "issuingAuthority": "Fixture Passport Office",
                     "issueDate": "07.06.2022",
                     "expirationDate": "2032-06-07"
                   }},
                  {"id": "l1", "type": 1, "name": "Site", "login": {"username": "u", "password": "p"}}
                ]}
            """.trimIndent(),
        )
        plan.assertVaultStorable()
        val request = plan.items
            .single { it.request.title == "Passport" }
            .request
        assertEquals(DSecret.Type.Passport, request.type)
        assertEquals("note", request.note)
        assertEquals(listOf("Extra"), request.fields.map { it.name })
        assertEquals(PASSPORT_ALL_VALUES, request.passport)
        assertEquals(importSkips(), plan.skips)
        assertEquals(
            ImportState.Counts(
                loginCount = 1,
                passportCount = 1,
            ),
            plan.toUiCounts(),
        )
    }

    @Test
    fun `a passport without some values imports with the ones it has`() = runTest {
        val plan = parseImportPlan(
            format = ImportFormatId.Bitwarden,
            text = """
                {"encrypted": false, "items": [
                  {"id": "p1", "type": 8, "name": "Partial", "passport": {"passportNumber": "0F1234567"}},
                  {"id": "p2", "type": 8, "name": "Empty"}
                ]}
            """.trimIndent(),
        )
        plan.assertVaultStorable()
        val byTitle = plan.items.associate { it.request.title to it.request }
        assertEquals(DSecret.Type.Passport, byTitle.getValue("Partial").type)
        assertEquals(
            CreateRequest.Passport(passportNumber = "0F1234567"),
            byTitle.getValue("Partial").passport,
        )
        assertEquals(DSecret.Type.Passport, byTitle.getValue("Empty").type)
        assertEquals(CreateRequest.Passport(), byTitle.getValue("Empty").passport)
        assertEquals(importSkips(), plan.skips)
    }
}

private val PASSPORT_ALL_VALUES = CreateRequest.Passport(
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
)
