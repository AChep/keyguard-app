package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.feature.editor.model.EditorItem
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
class AddStateProducerPassportTest {
    @Test
    fun `editing a passport shows its values in order and saves every value`() = runTest {
        val holder = produce(
            AddRoute.Args(
                initialValue = passportSecret("passport-a", passportA),
            ),
        )

        assertEquals(
            expected = listOf(
                "identity_first_name" to "Fixture",
                "identity_last_name" to "Holder",
                "date_of_birth" to "medium:1988-07-09",
                "passport_sex" to "X",
                "passport_birth_place" to "Fixture City",
                "passport_nationality" to "Dutch",
                "passport_number" to "0F1234567",
                "passport_type" to "P",
                "passport_national_identification_number" to "000123456",
                "issuing_country" to "NL",
                "issuing_authority" to "Fixture Passport Office",
                "issue_date" to "medium:2022-06-07",
                "expiration_date" to "medium:2032-06-07",
            ),
            actual = holder.items.map { it.labelAndValue() },
        )
        assertEquals(passportA.toRequest(), holder.save().passport)

        assertNotNull(holder.textField("passportNumber").onChange).invoke("P0246813")
        runCurrent()

        assertEquals(
            expected = passportA.toRequest().copy(passportNumber = "P0246813"),
            actual = holder.save().passport,
        )
    }

    @Test
    fun `picking a date writes an ISO date and clearing it writes null`() = runTest {
        val holder = produce(
            AddRoute.Args(
                initialValue = passportSecret("passport-a", passportA),
            ),
        )

        val picker = holder.pickDate("expirationDate")
        assertEquals(LocalDate(2032, 6, 7), picker.args.initialDate)
        picker.confirm(LocalDate(2034, 1, 2))
        runCurrent()

        assertEquals("medium:2034-01-02", holder.date("expirationDate").text)
        assertEquals("2034-01-02", holder.save().passport.expirationDate)

        assertNotNull(holder.date("expirationDate").onClear).invoke()
        runCurrent()

        assertEquals("", holder.date("expirationDate").text)
        assertNull(holder.date("expirationDate").onClear)
        assertNull(holder.save().passport.expirationDate)
        // An empty date opens the picker without a date.
        assertNull(holder.pickDate("expirationDate").args.initialDate)
    }

    @Test
    fun `a missing date saves as null`() = runTest {
        val holder = produce(
            AddRoute.Args(
                initialValue = passportSecret(
                    id = "passport-a",
                    passport = passportA.copy(issueDate = null),
                ),
            ),
        )

        assertEquals("", holder.date("issueDate").text)
        assertNull(holder.date("issueDate").onClear)
        assertNull(holder.save().passport.issueDate)
    }

    @Test
    fun `a stored date in another format is shown and kept as it is`() = runTest {
        val holder = produce(
            AddRoute.Args(
                initialValue = passportSecret(
                    id = "passport-a",
                    passport = passportA.copy(dateOfBirth = "09/07/1988"),
                ),
            ),
        )

        assertEquals("09/07/1988", holder.date("dateOfBirth").text)

        assertNotNull(holder.textField("givenName").onChange).invoke("Fixtures")
        runCurrent()

        assertEquals(
            expected = passportA.toRequest().copy(
                givenName = "Fixtures",
                dateOfBirth = "09/07/1988",
            ),
            actual = holder.save().passport,
        )
        // The picker can not start from a date it can not read.
        assertNull(holder.pickDate("dateOfBirth").args.initialDate)
    }

    @Test
    fun `merging passports starts from the first one and offers the other values`() = runTest {
        val first = passportSecret("passport-a", passportA)
        val second = passportSecret("passport-b", passportB)
        val merged = CipherMergeImpl()(listOf(first, second))
        assertEquals(DSecret.Type.Passport, merged.type)
        assertEquals(passportA, merged.passport)

        val holder = produce(
            AddRoute.Args(
                initialValue = merged,
                merge = AddRoute.Args.Merge(
                    ciphers = listOf(first, second),
                ),
            ),
        )

        assertEquals(passportA.toRequest(), holder.save().passport)
        // Each text field that differs is followed by the values to pick
        // from; the surname, the nationality, the type and the country are
        // the same, so they offer none, and the dates offer none.
        assertEquals(
            expected = listOf(
                "passport.givenName",
                "passport.givenName.suggestions",
                "passport.surname",
                "passport.dateOfBirth",
                "passport.sex",
                "passport.sex.suggestions",
                "passport.birthPlace",
                "passport.birthPlace.suggestions",
                "passport.nationality",
                "passport.passportNumber",
                "passport.passportNumber.suggestions",
                "passport.passportType",
                "passport.nationalIdentificationNumber",
                "passport.nationalIdentificationNumber.suggestions",
                "passport.issuingCountry",
                "passport.issuingAuthority",
                "passport.issuingAuthority.suggestions",
                "passport.issueDate",
                "passport.expirationDate",
            ),
            actual = holder.items.map { it.id },
        )
        val passportNumberSuggestions = holder.suggestions("passportNumber")
        assertEquals(
            expected = listOf(
                "0F1234567" to true,
                "P0975318" to false,
            ),
            actual = passportNumberSuggestions.map { it.value to it.selected },
        )

        assertNotNull(passportNumberSuggestions[1].onClick).invoke()
        runCurrent()

        assertEquals(
            expected = passportA.toRequest().copy(passportNumber = "P0975318"),
            actual = holder.save().passport,
        )
    }
}

private val passportA = DSecret.Passport(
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

private val passportB = DSecret.Passport(
    surname = "Holder",
    givenName = "Sample",
    dateOfBirth = "1990-01-02",
    sex = "F",
    birthPlace = "Sample Town",
    nationality = "Dutch",
    issuingCountry = "NL",
    passportNumber = "P0975318",
    passportType = "P",
    nationalIdentificationNumber = "000654321",
    issuingAuthority = "Sample Passport Office",
    issueDate = "2023-04-01",
    expirationDate = "2033-04-01",
)

private fun passportSecret(
    id: String,
    passport: DSecret.Passport,
) = createSecret(
    id = id,
    type = DSecret.Type.Passport,
).copy(
    passport = passport,
)

private fun DSecret.Passport.toRequest() = CreateRequest.Passport(
    surname = surname,
    givenName = givenName,
    dateOfBirth = dateOfBirth,
    sex = sex,
    birthPlace = birthPlace,
    nationality = nationality,
    issuingCountry = issuingCountry,
    passportNumber = passportNumber,
    passportType = passportType,
    nationalIdentificationNumber = nationalIdentificationNumber,
    issuingAuthority = issuingAuthority,
    issueDate = issueDate,
    expirationDate = expirationDate,
)

/**
 * Produces the passport section and subscribes to its items, as the
 * screen does.
 */
private suspend fun TestScope.produce(
    args: AddRoute.Args,
) = produceSection("passport", args) { form ->
    producePassportSection(
        form = form,
        args = args,
        dateFormatter = MediumDateFormatter,
    )
}

private fun EditorItem.labelAndValue(): Pair<String?, String> = when (this) {
    is EditorItem.Text -> state.value.let { it.label to it.value.text }
    is EditorItem.Date -> label to state.value.text
    else -> fail("Unexpected item $id")
}

private fun AddStateTestSection.date(key: String): EditorItem.Date.State = items
    .filterIsInstance<EditorItem.Date>()
    .first { it.id == "$prefix.$key" }
    .state.value

/** Clicks the date field and returns the picker it opens. */
private fun AddStateTestSection.pickDate(key: String): DatePicker = scope.pickDate(date(key))
