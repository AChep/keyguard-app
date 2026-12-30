package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.browser.BrowserFixture
import com.artemchep.keyguard.common.service.browser.WebCatalog
import com.artemchep.keyguard.common.service.browser.browserTest
import com.artemchep.keyguard.feature.sharing.WebManifest
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestPasswordStrength
import com.artemchep.keyguard.provider.bitwarden.usecase.AddCipherFixture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReceivedVaultItemTest {
    @Test
    fun previousNativeFieldKindsStillResolveEvenIfEditorIdsChange() {
        val kinds = mapOf(
            DSecret.Type.Card to "card.cardholderName card.brand card.number card.code card.exp.month card.exp.year",
            DSecret.Type.Identity to "identity.title identity.firstName identity.middleName identity.lastName " +
                "identity.address1 identity.address2 identity.address3 identity.city identity.state " +
                "identity.postalCode identity.country identity.company identity.email identity.phone " +
                "identity.ssn identity.username " +
                "identity.passportNumber identity.licenseNumber",
            DSecret.Type.BankAccount to "bankAccount.bankName bankAccount.nameOnAccount bankAccount.accountType " +
                "bankAccount.accountNumber bankAccount.routingNumber bankAccount.branchNumber bankAccount.pin " +
                "bankAccount.swiftCode bankAccount.iban bankAccount.bankContactPhone",
            DSecret.Type.DriversLicense to "driversLicense.firstName driversLicense.middleName " +
                "driversLicense.lastName driversLicense.dateOfBirth driversLicense.licenseNumber " +
                "driversLicense.issuingCountry " +
                "driversLicense.issuingState driversLicense.issueDate driversLicense.expirationDate " +
                "driversLicense.issuingAuthority driversLicense.licenseClass",
            DSecret.Type.Passport to "passport.surname passport.givenName passport.dateOfBirth passport.sex " +
                "passport.birthPlace passport.nationality passport.issuingCountry passport.passportNumber " +
                "passport.passportType passport.nationalIdentificationNumber passport.issuingAuthority " +
                "passport.issueDate passport.expirationDate",
        )
        kinds.forEach { (type, keys) ->
            val fields = keys.split(' ').map { WebManifest.Field("Label", "01", it) }
            val item = WebManifest(fields, emptyList()).toVaultItem("Name", "Field")
            assertEquals(type, item.type)
            assertEquals(keys.split(' ').toSet(), item.values.keys)
            assertTrue(item.fields.isEmpty())
        }
    }

    @Test
    fun invalidExpiryMonthsRemainConcealedOutsideThePickerAndBlankTextKeepsItsType() {
        for (month in listOf("00", "13", "invalid", "")) {
            val fields = listOf(
                WebManifest.Field("Month", month, "card.exp.month"),
                WebManifest.Field("Year", "2029", "card.exp.year"),
                WebManifest.Field("Empty", "", "custom.text"),
                WebManifest.Field("Space", "  ", "custom.text"),
            )
            val item = WebManifest(fields, emptyList()).toVaultItem("New", "Field")
            assertEquals(DSecret.Type.Card, item.type)
            assertEquals(mapOf("card.exp.year" to "2029"), item.values)
            assertEquals(listOf(month, "", "  "), item.fields.map { it.value })
            assertEquals(DSecret.Field.Type.Hidden, item.fields.first().type)
            assertTrue(item.fields.drop(1).all { it.type == DSecret.Field.Type.Text })
        }
    }

    @Test
    fun localizesOnlyMissingTitlesAndLabelsAndNeverGuessesFromTheLabel() {
        val fields = listOf(
            WebManifest.Field("Username", "first"),
            WebManifest.Field("Username", "second"),
            WebManifest.Field("Password", ""),
            WebManifest.Field(" ", "literal"),
        )
        val item = WebManifest(fields, emptyList()).toVaultItem("New", "Field")
        assertEquals(DSecret.Type.SecureNote, item.type)
        assertEquals("New", item.title)
        assertEquals(listOf("Username", "Username", "Password", "Field"), item.fields.map { it.name })
        assertEquals(fields.map { it.value }, item.fields.map { it.value })
        assertTrue(item.fields.all { it.type == DSecret.Field.Type.Hidden })
        assertTrue(item.values.isEmpty() && item.uris.isEmpty())
        assertFalse(item.toString().contains("literal"))
    }

    @Test
    fun ambiguousHintsPreserveAllValuesAsHiddenFieldsInOrder() {
        for (other in listOf("login.password", "card.number")) {
            val fields = listOf(
                WebManifest.Field("A", "one", "title"),
                WebManifest.Field("B", "two", "login.password"),
                WebManifest.Field("C", "three", other),
                WebManifest.Field("B", "four", "custom.text"),
            )
            val item = WebManifest(fields, emptyList()).toVaultItem("New", "Field")
            assertEquals(DSecret.Type.SecureNote, item.type)
            assertTrue(item.fields.all { it.type == DSecret.Field.Type.Hidden })
            assertEquals(fields.map { it.value }, item.fields.map { it.value })
        }
    }

    @Test
    fun typedLoginPreservesRepeatedUrisAndCustomFieldsWithoutGrantingAutofillOrLinks() {
        val fields = listOf(
            WebManifest.Field("A", "Name", "title"),
            WebManifest.Field("B", "secret", "login.password"),
            WebManifest.Field("C", "https://example.com", "login.uri"),
            WebManifest.Field("D", "androidapp://example.app", "login.uri"),
            WebManifest.Field("E", "note", "notes"),
            WebManifest.Field("F", "public", "custom.text"),
            WebManifest.Field("F", "false", "custom.boolean"),
            WebManifest.Field("F", "private", "custom.hidden"),
            WebManifest.Field("F", "unknown", "custom.boolean"),
            WebManifest.Field("F", "keep literal", "custom.linked"),
            WebManifest.Field("F", "future", "anything.unknown"),
        )
        val item = WebManifest(fields, emptyList()).toVaultItem("New", "Field")
        assertEquals("Name", item.title)
        assertEquals(DSecret.Type.Login, item.type)
        assertEquals("secret", item.values["login.password"])
        assertEquals("note", item.values["notes"])
        assertEquals(listOf("https://example.com", "androidapp://example.app"), item.uris.map { it.uri })
        assertTrue(item.uris.all { it.match == DSecret.Uri.MatchType.Never && it.signatures.isEmpty() })
        val types = listOf(DSecret.Field.Type.Text, DSecret.Field.Type.Boolean) + List(4) { DSecret.Field.Type.Hidden }
        assertEquals(types, item.fields.map { it.type })
        assertEquals(fields.takeLast(types.size).map { it.value }, item.fields.map { it.value })
    }

    @Test
    fun unsupportedCardStartDatesRemainSeparateFromExpiry() = browserTest { scope ->
        val source = BrowserFixture(scope).login("source").copy(
            type = DSecret.Type.Card,
            card = DSecret.Card(fromMonth = "02", fromYear = "2024", expMonth = "03", expYear = "2029"),
            uris = emptyList(),
        )
        val fields = WebCatalog().build(source).map { WebManifest.Field(it.label, it.value, it.kind) }
        val item = WebManifest(fields, emptyList()).toVaultItem("New", "Field")
        assertEquals(DSecret.Type.Card, item.type)
        assertEquals("03", item.values["card.exp.month"])
        assertEquals("2029", item.values["card.exp.year"])
        assertEquals(listOf("02", "2024"), item.fields.map { it.value })
        assertTrue(item.fields.all { it.type == DSecret.Field.Type.Hidden })
    }

    @Test
    fun approvedScalarsRoundTripThroughTheRealEditorAndWriterRegardlessOfLabels() = browserTest { scope ->
        val source = BrowserFixture(scope).login("source").copy(
            notes = "details",
            uris = emptyList(),
            card = DSecret.Card("holder", "Visa", "4111111111111111", expMonth = "12", expYear = "2030", code = "012"),
            identity = DSecret.Identity(firstName = "Alice", username = "identity", ssn = "identity-number"),
            bankAccount = DSecret.BankAccount(bankName = "Bank", accountNumber = "027", pin = "1234"),
            driversLicense = DSecret.DriversLicense(firstName = "Alex", licenseNumber = "A7", issueDate = "2021-01-01"),
            passport = DSecret.Passport(surname = "Lee", passportNumber = "P1", nationality = "Test"),
        )
        for (type in listOf(
            DSecret.Type.Login,
            DSecret.Type.SecureNote,
            DSecret.Type.Card,
            DSecret.Type.Identity,
            DSecret.Type.BankAccount,
            DSecret.Type.DriversLicense,
            DSecret.Type.Passport,
        )) {
            val selected = WebCatalog().build(source.copy(type = type))
            val fields = selected.map { WebManifest.Field("Other language", it.value, it.kind) }
            val item = WebManifest(fields, emptyList()).toVaultItem("New", "Field")
            assertEquals(type, item.type)
            assertTrue(item.fields.isEmpty())
            val args = AddRoute.Args(type = item.type)
            val form = VaultForm(AddStateTestScope(scope), args, received = item)
            val output = form.capture().request(AddCipherFixture.request().copy(type = type), null)
            AddCipherFixture().use { store ->
                store.save(mapOf(null to output))
                val saved = store.rows().single().data_.toDomain(UploadTestPasswordStrength)
                assertEquals(type, saved.type)
                val actual = WebCatalog().build(saved)
                assertEquals(selected.map { it.kind to it.value }, actual.map { it.kind to it.value })
            }
        }
    }
}
