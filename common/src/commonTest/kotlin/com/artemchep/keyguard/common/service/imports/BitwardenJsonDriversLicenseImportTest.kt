package com.artemchep.keyguard.common.service.imports

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.service.export.impl.JsonExportServiceImpl
import com.artemchep.keyguard.feature.imports.ImportState
import com.artemchep.keyguard.feature.imports.toUiCounts
import com.artemchep.keyguard.test.createSecret
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json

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

    @Test
    fun `a keyguard export of a driver's license imports back with all its values`() = runTest {
        val exported = JsonExportServiceImpl(Json).export(
            organizations = emptyList(),
            collections = emptyList(),
            folders = emptyList(),
            ciphers = listOf(
                createSecret(
                    id = "license",
                    name = "License",
                    type = DSecret.Type.DriversLicense,
                ).copy(
                    driversLicense = DRIVERS_LICENSE_ALL_SECRET_VALUES,
                ),
                createSecret(
                    id = "login",
                    name = "Login",
                    login = DSecret.Login(username = "u", password = "p"),
                ),
            ),
        )

        val plan = parseImportPlan(ImportFormatId.Bitwarden, exported)
        plan.assertVaultStorable()
        assertEquals(setOf("License", "Login"), plan.items.map { it.request.title }.toSet())
        val request = plan.items
            .single { it.request.title == "License" }
            .request
        assertEquals(DSecret.Type.DriversLicense, request.type)
        assertEquals(DRIVERS_LICENSE_ALL_VALUES, request.driversLicense)
        assertEquals(importSkips(), plan.skips)
    }
}

internal val DRIVERS_LICENSE_ALL_VALUES = CreateRequest.DriversLicense(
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

internal val DRIVERS_LICENSE_ALL_SECRET_VALUES = DSecret.DriversLicense(
    firstName = DRIVERS_LICENSE_ALL_VALUES.firstName,
    middleName = DRIVERS_LICENSE_ALL_VALUES.middleName,
    lastName = DRIVERS_LICENSE_ALL_VALUES.lastName,
    dateOfBirth = DRIVERS_LICENSE_ALL_VALUES.dateOfBirth,
    licenseNumber = DRIVERS_LICENSE_ALL_VALUES.licenseNumber,
    issuingCountry = DRIVERS_LICENSE_ALL_VALUES.issuingCountry,
    issuingState = DRIVERS_LICENSE_ALL_VALUES.issuingState,
    issueDate = DRIVERS_LICENSE_ALL_VALUES.issueDate,
    expirationDate = DRIVERS_LICENSE_ALL_VALUES.expirationDate,
    issuingAuthority = DRIVERS_LICENSE_ALL_VALUES.issuingAuthority,
    licenseClass = DRIVERS_LICENSE_ALL_VALUES.licenseClass,
)
