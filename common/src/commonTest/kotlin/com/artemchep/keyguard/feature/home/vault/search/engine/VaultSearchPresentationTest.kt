package com.artemchep.keyguard.feature.home.vault.search.engine

import androidx.compose.ui.graphics.Color
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.feature.home.vault.search.query.compiler.VaultTextField
import com.artemchep.keyguard.test.createSecret
import kotlin.test.Test
import kotlin.test.assertEquals

class VaultSearchPresentationTest {
    @Test
    fun `highlight title maps lowercase expansion back to original grapheme`() {
        val highlighted =
            highlightTitle(
                text = "İpek",
                terms = setOf("ipek"),
                highlightBackgroundColor = Color.Unspecified,
                highlightContentColor = Color.Unspecified,
            )

        assertEquals("İpek", highlighted.text)
        assertEquals(1, highlighted.spanStyles.size)
        assertEquals(0, highlighted.spanStyles.single().start)
        assertEquals("İpek".length, highlighted.spanStyles.single().end)
    }

    @Test
    fun `snippet truncation preserves emoji grapheme clusters`() {
        val familyEmoji = "👨‍👩‍👧‍👦"
        val value = familyEmoji.repeat(70)

        val snippet =
            snippetForField(
                field = VaultTextField.Note,
                source = createSecret(id = "emoji-id"),
                value = value,
            )

        assertEquals(familyEmoji.repeat(64), snippet)
    }

    @Test
    fun `snippet truncation preserves combining character grapheme clusters`() {
        val grapheme = "a\u0301"
        val value = grapheme.repeat(70)

        val snippet =
            snippetForField(
                field = VaultTextField.Note,
                source = createSecret(id = "accent-id"),
                value = value,
            )

        assertEquals(grapheme.repeat(64), snippet)
    }

    @Test
    fun `password snippet masking remains unchanged`() {
        val snippet =
            snippetForField(
                field = VaultTextField.Password,
                source = createSecret(id = "password-id"),
                value = "super-secret",
            )

        assertEquals(HIDDEN_FIELD_MASK, snippet)
    }

    @Test
    fun `bank snippet masks the account number SWIFT code and IBAN`() {
        val source =
            createSecret(
                id = "bank-id",
                type = DSecret.Type.BankAccount,
            ).copy(
                bankAccount =
                    DSecret.BankAccount(
                        bankName = "Example Bank",
                        accountNumber = "000123456789",
                        swiftCode = "EXAMPLEXXX",
                        iban = "DE89370400440532013000",
                    ),
            )

        fun snippet(value: String) =
            snippetForField(
                field = VaultTextField.BankAccount,
                source = source,
                value = value,
            )

        assertEquals(HIDDEN_FIELD_MASK, snippet("000123456789"))
        assertEquals(HIDDEN_FIELD_MASK, snippet("EXAMPLEXXX"))
        assertEquals(HIDDEN_FIELD_MASK, snippet("DE89370400440532013000"))
        assertEquals("Example Bank", snippet("Example Bank"))
    }

    @Test
    fun `license snippet masks the license number`() {
        val source =
            createSecret(
                id = "license-id",
                type = DSecret.Type.DriversLicense,
            ).copy(
                driversLicense =
                    DSecret.DriversLicense(
                        firstName = "Jane",
                        licenseNumber = "L0246813",
                        issuingState = "CA",
                    ),
            )

        fun snippet(value: String) =
            snippetForField(
                field = VaultTextField.DriversLicense,
                source = source,
                value = value,
            )

        assertEquals(HIDDEN_FIELD_MASK, snippet("L0246813"))
        assertEquals("Jane", snippet("Jane"))
        assertEquals("CA", snippet("CA"))
    }

    @Test
    fun `passport snippet masks the passport and national ID numbers`() {
        val source =
            createSecret(
                id = "passport-id",
                type = DSecret.Type.Passport,
            ).copy(
                passport =
                    DSecret.Passport(
                        givenName = "Fixture",
                        passportNumber = "0F1234567",
                        nationalIdentificationNumber = "000123456",
                        issuingCountry = "NL",
                    ),
            )

        fun snippet(value: String) =
            snippetForField(
                field = VaultTextField.Passport,
                source = source,
                value = value,
            )

        assertEquals(HIDDEN_FIELD_MASK, snippet("0F1234567"))
        assertEquals(HIDDEN_FIELD_MASK, snippet("000123456"))
        assertEquals("Fixture", snippet("Fixture"))
        assertEquals("NL", snippet("NL"))
    }
}
