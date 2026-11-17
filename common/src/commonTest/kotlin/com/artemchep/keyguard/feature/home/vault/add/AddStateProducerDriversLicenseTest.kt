package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.feature.add.AddStateItem
import com.artemchep.keyguard.provider.bitwarden.usecase.CipherMergeImpl
import com.artemchep.keyguard.test.MediumDateFormatter
import com.artemchep.keyguard.test.createSecret
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.fail

@OptIn(ExperimentalCoroutinesApi::class)
class AddStateProducerDriversLicenseTest {
    @Test
    fun `editing a driver's license shows its values in order and saves every value`() = runTest {
        val holder = produce(
            AddRoute.Args(
                initialValue = driversLicenseSecret("license-a", driversLicenseA),
            ),
        )

        assertEquals(
            expected = listOf(
                "identity_first_name" to "Jane",
                "identity_middle_name" to "Q",
                "identity_last_name" to "Doe",
                "license_number" to "L0246813",
                "drivers_license_date_of_birth" to "medium:1990-05-17",
                "drivers_license_issuing_country" to "US",
                "drivers_license_issuing_state" to "CA",
                "drivers_license_issuing_authority" to "DMV",
                "drivers_license_issue_date" to "medium:2022-03-31",
                "expiration_date" to "medium:2027-03-31",
                "drivers_license_class" to "C",
            ),
            actual = holder.items.map { it.labelAndValue() },
        )
        assertEquals(driversLicenseA.toRequest(), holder.save().driversLicense)

        assertNotNull(holder.textField("licenseNumber").onChange).invoke("D7654321")
        runCurrent()

        assertEquals(
            expected = driversLicenseA.toRequest().copy(licenseNumber = "D7654321"),
            actual = holder.save().driversLicense,
        )
    }

    @Test
    fun `picking a date writes an ISO date and clearing it writes null`() = runTest {
        val holder = produce(
            AddRoute.Args(
                initialValue = driversLicenseSecret("license-a", driversLicenseA),
            ),
        )

        val picker = holder.pickDate("issueDate")
        assertEquals(LocalDate(2022, 3, 31), picker.args.initialDate)
        picker.confirm(LocalDate(2030, 1, 2))
        runCurrent()

        assertEquals("medium:2030-01-02", holder.date("issueDate").text)
        assertEquals("2030-01-02", holder.save().driversLicense.issueDate)

        assertNotNull(holder.date("issueDate").onClear).invoke()
        runCurrent()

        assertEquals("", holder.date("issueDate").text)
        assertNull(holder.date("issueDate").onClear)
        assertNull(holder.save().driversLicense.issueDate)
        // An empty date opens the picker without a date.
        assertNull(holder.pickDate("issueDate").args.initialDate)
    }

    @Test
    fun `a missing date saves as null`() = runTest {
        val holder = produce(
            AddRoute.Args(
                initialValue = driversLicenseSecret(
                    id = "license-a",
                    driversLicense = driversLicenseA.copy(dateOfBirth = null),
                ),
            ),
        )

        assertEquals("", holder.date("dateOfBirth").text)
        assertNull(holder.date("dateOfBirth").onClear)
        assertNull(holder.save().driversLicense.dateOfBirth)
    }

    @Test
    fun `a stored date in another format is shown and kept as it is`() = runTest {
        val holder = produce(
            AddRoute.Args(
                initialValue = driversLicenseSecret(
                    id = "license-a",
                    driversLicense = driversLicenseA.copy(expirationDate = "31/03/2027"),
                ),
            ),
        )

        assertEquals("31/03/2027", holder.date("expirationDate").text)

        assertNotNull(holder.textField("firstName").onChange).invoke("Janet")
        runCurrent()

        assertEquals(
            expected = driversLicenseA.toRequest().copy(
                firstName = "Janet",
                expirationDate = "31/03/2027",
            ),
            actual = holder.save().driversLicense,
        )
        // The picker can not start from a date it can not read.
        assertNull(holder.pickDate("expirationDate").args.initialDate)
    }

    @Test
    fun `merging driver's licenses starts from the first one and offers the other values`() = runTest {
        val first = driversLicenseSecret("license-a", driversLicenseA)
        val second = driversLicenseSecret("license-b", driversLicenseB)
        val merged = CipherMergeImpl()(listOf(first, second))
        assertEquals(DSecret.Type.DriversLicense, merged.type)
        assertEquals(driversLicenseA, merged.driversLicense)

        val holder = produce(
            AddRoute.Args(
                initialValue = merged,
                merge = AddRoute.Args.Merge(
                    ciphers = listOf(first, second),
                ),
            ),
        )

        assertEquals(driversLicenseA.toRequest(), holder.save().driversLicense)
        // Each text field that differs is followed by the values to pick
        // from; the last name and the country are the same, so they offer
        // none, and the dates offer none.
        assertEquals(
            expected = listOf(
                "driversLicense.firstName",
                "driversLicense.firstName.suggestions",
                "driversLicense.middleName",
                "driversLicense.middleName.suggestions",
                "driversLicense.lastName",
                "driversLicense.licenseNumber",
                "driversLicense.licenseNumber.suggestions",
                "driversLicense.dateOfBirth",
                "driversLicense.issuingCountry",
                "driversLicense.issuingState",
                "driversLicense.issuingState.suggestions",
                "driversLicense.issuingAuthority",
                "driversLicense.issuingAuthority.suggestions",
                "driversLicense.issueDate",
                "driversLicense.expirationDate",
                "driversLicense.licenseClass",
                "driversLicense.licenseClass.suggestions",
            ),
            actual = holder.items.map { it.id },
        )
        val licenseNumberSuggestions = holder.suggestions("licenseNumber")
        assertEquals(
            expected = listOf(
                "L0246813" to true,
                "L0975318" to false,
            ),
            actual = licenseNumberSuggestions.map { it.value to it.selected },
        )

        assertNotNull(licenseNumberSuggestions[1].onClick).invoke()
        runCurrent()

        assertEquals(
            expected = driversLicenseA.toRequest().copy(licenseNumber = "L0975318"),
            actual = holder.save().driversLicense,
        )
    }
}

private val driversLicenseA = DSecret.DriversLicense(
    firstName = "Jane",
    middleName = "Q",
    lastName = "Doe",
    dateOfBirth = "1990-05-17",
    licenseNumber = "L0246813",
    issuingCountry = "US",
    issuingState = "CA",
    issueDate = "2022-03-31",
    expirationDate = "2027-03-31",
    issuingAuthority = "DMV",
    licenseClass = "C",
)

private val driversLicenseB = DSecret.DriversLicense(
    firstName = "Janet",
    middleName = "R",
    lastName = "Doe",
    dateOfBirth = "1991-06-18",
    licenseNumber = "L0975318",
    issuingCountry = "US",
    issuingState = "TX",
    issueDate = "2023-04-01",
    expirationDate = "2028-04-01",
    issuingAuthority = "Fixture Licensing Office",
    licenseClass = "B",
)

private fun driversLicenseSecret(
    id: String,
    driversLicense: DSecret.DriversLicense,
) = createSecret(
    id = id,
    type = DSecret.Type.DriversLicense,
).copy(
    driversLicense = driversLicense,
)

private fun DSecret.DriversLicense.toRequest() = CreateRequest.DriversLicense(
    firstName = firstName,
    middleName = middleName,
    lastName = lastName,
    dateOfBirth = dateOfBirth,
    licenseNumber = licenseNumber,
    issuingCountry = issuingCountry,
    issuingState = issuingState,
    issueDate = issueDate,
    expirationDate = expirationDate,
    issuingAuthority = issuingAuthority,
    licenseClass = licenseClass,
)

/**
 * Produces the driver's license section and subscribes to its items, as
 * the screen does.
 */
private suspend fun TestScope.produce(
    args: AddRoute.Args,
) = produceSection("driversLicense") {
    produceDriversLicenseState(
        args = args,
        dateFormatter = MediumDateFormatter,
    )
}

private fun AddStateItem.labelAndValue(): Pair<String?, String> = when (this) {
    is AddStateItem.Text<*> -> state.flow.value.let { it.label to it.value.text }
    is AddStateItem.Date<*> -> label to state.flow.value.text
    else -> fail("Unexpected item $id")
}

private fun AddStateTestSection.date(key: String): AddStateItem.Date.State = items
    .filterIsInstance<AddStateItem.Date<*>>()
    .first { it.id == "$prefix.$key" }
    .state.flow.value

/** Clicks the date field and returns the picker it opens. */
private fun AddStateTestSection.pickDate(key: String): DatePicker = scope.pickDate(date(key))
