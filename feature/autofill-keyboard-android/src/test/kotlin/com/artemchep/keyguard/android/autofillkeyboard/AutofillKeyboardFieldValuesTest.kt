package com.artemchep.keyguard.android.autofillkeyboard

import arrow.core.Either
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.TotpCode
import com.artemchep.keyguard.common.model.TotpToken
import com.artemchep.keyguard.common.usecase.GetTotpCode
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardField
import com.artemchep.keyguard.feature.autofillkeyboard.FieldDescriptorKind
import com.artemchep.keyguard.feature.autofillkeyboard.FieldRef
import com.artemchep.keyguard.ui.concealedText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest

private const val TOTP_URI = "otpauth://totp/GitHub:artem?secret=JBSWY3DPEHPK3PXP&issuer=GitHub"

class AutofillKeyboardFieldValuesTest {
    private val getTotpCode = object : GetTotpCode {
        override fun invoke(token: TotpToken): Flow<Either<Throwable, TotpCode>> = flowOf(
            Either.Right(
                TotpCode(
                    code = "123456",
                    counter = TotpCode.IncrementBasedCounter(counter = 1L),
                ),
            ),
        )
    }

    private val totp = DSecret.Login.Totp(
        raw = TOTP_URI,
        token = TotpToken.parse(TOTP_URI).getOrNull()!!,
    )

    private fun secret(
        type: DSecret.Type = DSecret.Type.Login,
        login: DSecret.Login? = null,
        card: DSecret.Card? = null,
        identity: DSecret.Identity? = null,
        fields: List<DSecret.Field> = emptyList(),
        notes: String = "",
    ) = DSecret(
        id = "cipher",
        accountId = "account",
        folderId = null,
        organizationId = null,
        collectionIds = emptySet(),
        revisionDate = Instant.fromEpochMilliseconds(0L),
        createdDate = null,
        archivedDate = null,
        deletedDate = null,
        service = BitwardenService(),
        name = "GitHub",
        notes = notes,
        favorite = false,
        reprompt = false,
        synced = true,
        type = type,
        login = login,
        card = card,
        identity = identity,
        fields = fields,
    )

    private fun builtIn(
        kind: FieldDescriptorKind,
    ) = AutofillKeyboardField(
        ref = FieldRef.BuiltIn(kind),
        kind = kind,
        label = null,
    )

    private fun custom(
        index: Int,
        kind: FieldDescriptorKind,
        label: String?,
    ) = AutofillKeyboardField(
        ref = FieldRef.Custom(index),
        kind = kind,
        label = label,
    )

    private val loginWithEverything = secret(
        login = DSecret.Login(
            username = "artem",
            password = "hunter2",
            totp = totp,
        ),
        fields = listOf(
            DSecret.Field(name = "Recovery email", value = "a@example.test", type = DSecret.Field.Type.Text),
            DSecret.Field(name = "PIN", value = "4321", type = DSecret.Field.Type.Hidden),
            DSecret.Field(name = "Remember me", value = "true", type = DSecret.Field.Type.Boolean),
            DSecret.Field(
                name = "Login",
                linkedId = DSecret.Field.LinkedId.Login_Username,
                type = DSecret.Field.Type.Linked,
            ),
            DSecret.Field(name = "Empty", value = " ", type = DSecret.Field.Type.Text),
            DSecret.Field(name = null, value = "unnamed", type = DSecret.Field.Type.Text),
        ),
        notes = "Some notes",
    )

    @Test
    fun loginListsItsFieldsTheCodeAndTheCustomTextAndHiddenFields() {
        assertEquals(
            listOf(
                builtIn(FieldDescriptorKind.Username),
                builtIn(FieldDescriptorKind.Password),
                builtIn(FieldDescriptorKind.OneTimeCode),
                builtIn(FieldDescriptorKind.OneTimeCodeDigits),
                custom(0, FieldDescriptorKind.Text, label = "Recovery email"),
                custom(1, FieldDescriptorKind.Hidden, label = "PIN"),
                // Boolean, linked and blank fields are left out; notes too.
                custom(5, FieldDescriptorKind.Text, label = null),
            ),
            loginWithEverything.toAutofillKeyboardFields(),
        )
    }

    @Test
    fun loginLeavesOutBlankValuesAndTheCodeWithoutTotp() {
        val login = secret(
            login = DSecret.Login(
                username = "  ",
                password = "hunter2",
            ),
        )
        assertEquals(
            listOf(builtIn(FieldDescriptorKind.Password)),
            login.toAutofillKeyboardFields(),
        )
    }

    @Test
    fun cardListsItsFieldsAndTheExpiryDate() {
        val card = secret(
            type = DSecret.Type.Card,
            card = DSecret.Card(
                cardholderName = "Artem C",
                brand = "Visa",
                number = "4242 4242 4242 4242",
                expMonth = "4",
                expYear = "2031",
                code = "123",
            ),
        )
        assertEquals(
            listOf(
                builtIn(FieldDescriptorKind.CardholderName),
                builtIn(FieldDescriptorKind.CardNumber),
                builtIn(FieldDescriptorKind.CardExpiryMonth),
                builtIn(FieldDescriptorKind.CardExpiryYear),
                builtIn(FieldDescriptorKind.CardExpiry),
                builtIn(FieldDescriptorKind.CardSecurityCode),
            ),
            card.toAutofillKeyboardFields(),
        )
        assertEquals("04/31", card.builtInFieldValue(FieldDescriptorKind.CardExpiry))
    }

    @Test
    fun cardExpiryDateNeedsTheMonthAndTheYear() {
        val card = secret(
            type = DSecret.Type.Card,
            card = DSecret.Card(expMonth = "12"),
        )
        assertEquals(
            listOf(builtIn(FieldDescriptorKind.CardExpiryMonth)),
            card.toAutofillKeyboardFields(),
        )
    }

    @Test
    fun identityListsTheFieldsItHas() {
        val identity = secret(
            type = DSecret.Type.Identity,
            identity = DSecret.Identity(
                title = "Mr",
                firstName = "Artem",
                middleName = "",
                lastName = "C",
                username = "artem",
                company = "Keyguard",
                email = "a@example.test",
                phone = "+1 555 0100",
                address1 = "1 Main St",
                address2 = "Apt 2",
                address3 = "Floor 3",
                city = "Kyiv",
                state = "Kyiv",
                postalCode = "01001",
                country = "UA",
                // Not typed by the keyboard.
                ssn = "000-00-0000",
                passportNumber = "P123",
                licenseNumber = "L123",
            ),
        )
        assertEquals(
            listOf(
                FieldDescriptorKind.IdentityTitle,
                FieldDescriptorKind.IdentityFirstName,
                FieldDescriptorKind.IdentityLastName,
                FieldDescriptorKind.IdentityUsername,
                FieldDescriptorKind.IdentityCompany,
                FieldDescriptorKind.IdentityEmail,
                FieldDescriptorKind.IdentityPhone,
                FieldDescriptorKind.IdentityAddress1,
                FieldDescriptorKind.IdentityAddress2,
                FieldDescriptorKind.IdentityAddress3,
                FieldDescriptorKind.IdentityCity,
                FieldDescriptorKind.IdentityState,
                FieldDescriptorKind.IdentityPostalCode,
                FieldDescriptorKind.IdentityCountry,
            ).map(::builtIn),
            identity.toAutofillKeyboardFields(),
        )
    }

    @Test
    fun noteListsNothing() {
        val note = secret(type = DSecret.Type.SecureNote, notes = "Some notes")
        assertEquals(emptyList(), note.toAutofillKeyboardFields())
    }

    @Test
    fun resolvesTheValueOfEachField() = runTest {
        val secret = loginWithEverything
        suspend fun value(field: FieldRef) = secret.autofillKeyboardFieldValue(field, getTotpCode)
        assertEquals("artem", value(FieldRef.BuiltIn(FieldDescriptorKind.Username)))
        assertEquals("hunter2", value(FieldRef.BuiltIn(FieldDescriptorKind.Password)))
        assertEquals("123456", value(FieldRef.BuiltIn(FieldDescriptorKind.OneTimeCode)))
        assertEquals("123456", value(FieldRef.BuiltIn(FieldDescriptorKind.OneTimeCodeDigits)))
        assertEquals("a@example.test", value(FieldRef.Custom(0)))
        assertEquals("4321", value(FieldRef.Custom(1)))
        // Not a text: never typed.
        assertNull(value(FieldRef.Custom(2)))
        assertNull(value(FieldRef.Custom(3)))
        assertNull(value(FieldRef.Custom(99)))
        assertNull(value(FieldRef.BuiltIn(FieldDescriptorKind.CardNumber)))
    }

    @Test
    fun aCodeThatFailsToGenerateResolvesToNothing() = runTest {
        val failing = object : GetTotpCode {
            override fun invoke(token: TotpToken): Flow<Either<Throwable, TotpCode>> =
                flowOf(Either.Left(IllegalStateException("No code")))
        }
        // The Code key and the code digit by digit type nothing.
        listOf(FieldDescriptorKind.OneTimeCode, FieldDescriptorKind.OneTimeCodeDigits).forEach { kind ->
            assertNull(loginWithEverything.autofillKeyboardFieldValue(FieldRef.BuiltIn(kind), failing))
        }
    }

    @Test
    fun previewsShowPlainValuesAndMaskSecrets() {
        val secret = loginWithEverything
        val fields = secret.toAutofillKeyboardFields()
        val previews = secret.autofillKeyboardFieldPreviews(fields)
        assertEquals(
            mapOf(
                FieldRef.BuiltIn(FieldDescriptorKind.Username) to "artem",
                FieldRef.BuiltIn(FieldDescriptorKind.Password) to concealedText(),
                FieldRef.Custom(0) to "a@example.test",
                FieldRef.Custom(1) to concealedText(),
                FieldRef.Custom(5) to "unnamed",
            ),
            previews,
        )
        // The code has no preview.
        assertTrue(FieldRef.BuiltIn(FieldDescriptorKind.OneTimeCode) !in previews)
    }

    @Test
    fun previewOfACardShowsAtMostTheLastFourDigits() {
        val card = secret(
            type = DSecret.Type.Card,
            card = DSecret.Card(
                cardholderName = "Artem C",
                number = "4242 4242 4242 1234",
                code = "987",
            ),
        )
        val previews = card.autofillKeyboardFieldPreviews(card.toAutofillKeyboardFields())
        assertEquals("•••• 1234", previews[FieldRef.BuiltIn(FieldDescriptorKind.CardNumber)])
        assertEquals(concealedText(), previews[FieldRef.BuiltIn(FieldDescriptorKind.CardSecurityCode)])
        assertEquals("Artem C", previews[FieldRef.BuiltIn(FieldDescriptorKind.CardholderName)])
        // A number too short to hide most of it shows none of it.
        assertEquals(concealedText(), cardNumberPreviewOf("12345678"))
    }

    @Test
    fun previewOfAMultilineValueShowsItsFirstLine() {
        val secret = secret(
            fields = listOf(
                DSecret.Field(name = "Address", value = "Line 1\nLine 2", type = DSecret.Field.Type.Text),
            ),
        )
        val previews = secret.autofillKeyboardFieldPreviews(secret.toAutofillKeyboardFields())
        assertEquals("Line 1", previews[FieldRef.Custom(0)])
    }
}
