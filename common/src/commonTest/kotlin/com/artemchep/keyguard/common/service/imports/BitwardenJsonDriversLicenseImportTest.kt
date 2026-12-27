package com.artemchep.keyguard.common.service.imports

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.feature.imports.ImportState
import com.artemchep.keyguard.feature.imports.toUiCounts
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest

/**
 * A driver's license imports as a driver's license, with every value as
 * written: a date in another format than `YYYY-MM-DD` stays as it is.
 */
class BitwardenJsonDriversLicenseImportTest {
    @Test
    fun `a driver's license imports with all its values`() = runTest {
        val plan = parseImportPlan(
            format = ImportFormatId.Bitwarden,
            text = """
                {"encrypted": false, "items": [
                  {"id": "d1", "type": 7, "name": "License", "notes": "note",
                   "fields": [{"name": "Extra", "value": "1", "type": 0}],
                   "driversLicense": {
                     "firstName": "Dana",
                     "middleName": "Q",
                     "lastName": "Example",
                     "dateOfBirth": "1990-01-02",
                     "licenseNumber": "DL123456",
                     "issuingCountry": "US",
                     "issuingState": "OR",
                     "issueDate": "02.01.2020",
                     "expirationDate": "2030-01-02",
                     "issuingAuthority": "DMV",
                     "licenseClass": "C"
                   }},
                  {"id": "l1", "type": 1, "name": "Site", "login": {"username": "u", "password": "p"}}
                ]}
            """.trimIndent(),
        )
        plan.assertVaultStorable()
        val request = plan.items
            .single { it.request.title == "License" }
            .request
        assertEquals(DSecret.Type.DriversLicense, request.type)
        assertEquals("note", request.note)
        assertEquals(listOf("Extra"), request.fields.map { it.name })
        assertEquals(DRIVERS_LICENSE_ALL_VALUES, request.driversLicense)
        assertEquals(importSkips(), plan.skips)
        assertEquals(
            ImportState.Counts(
                loginCount = 1,
                driversLicenseCount = 1,
            ),
            plan.toUiCounts(),
        )
    }

    @Test
    fun `a driver's license without some values imports with the ones it has`() = runTest {
        val plan = parseImportPlan(
            format = ImportFormatId.Bitwarden,
            text = """
                {"encrypted": false, "items": [
                  {"id": "d1", "type": 7, "name": "Partial", "driversLicense": {"licenseNumber": "DL123456"}},
                  {"id": "d2", "type": 7, "name": "Empty"}
                ]}
            """.trimIndent(),
        )
        plan.assertVaultStorable()
        val byTitle = plan.items.associate { it.request.title to it.request }
        assertEquals(DSecret.Type.DriversLicense, byTitle.getValue("Partial").type)
        assertEquals(
            CreateRequest.DriversLicense(licenseNumber = "DL123456"),
            byTitle.getValue("Partial").driversLicense,
        )
        assertEquals(DSecret.Type.DriversLicense, byTitle.getValue("Empty").type)
        assertEquals(CreateRequest.DriversLicense(), byTitle.getValue("Empty").driversLicense)
        assertEquals(importSkips(), plan.skips)
    }
}

private val DRIVERS_LICENSE_ALL_VALUES = CreateRequest.DriversLicense(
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
)
