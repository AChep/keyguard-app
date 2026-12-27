package com.artemchep.keyguard.feature.home.vault.screen.content

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.GlobalShortcutKey
import com.artemchep.keyguard.feature.home.vault.apple.RecordingClipboardService
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.keyboard.KeyShortcut
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.copy
import com.artemchep.keyguard.res.copy_passport_number
import com.artemchep.keyguard.test.MediumDateFormatter
import com.artemchep.keyguard.test.createSecret
import com.artemchep.keyguard.ui.FlatItemAction
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CipherPassportItemsTest {
    private val passport = DSecret.Passport(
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

    private val secretIds = listOf(
        "passport.passportNumber",
        "passport.nationalIdentificationNumber",
    )

    @Test
    fun `all fields of a passport show in order`() = runTest {
        val items = items(passport, concealFields = false)

        assertEquals(
            listOf(
                "passport.givenName",
                "passport.surname",
                "passport.dateOfBirth",
                "passport.sex",
                "passport.birthPlace",
                "passport.nationality",
                "passport.passportNumber",
                "passport.passportType",
                "passport.nationalIdentificationNumber",
                "passport.issuingCountry",
                "passport.issuingAuthority",
                "passport.issueDate",
                "passport.expirationDate",
            ),
            items.map { it.id },
        )
        val values = items.filterIsInstance<VaultViewItem.Value>().associateBy { it.id }
        assertEquals("Fixture", values.getValue("passport.givenName").value)
        assertEquals("Holder", values.getValue("passport.surname").value)
        assertEquals("0F1234567", values.getValue("passport.passportNumber").value)
        assertEquals("000123456", values.getValue("passport.nationalIdentificationNumber").value)
        assertEquals("Fixture Passport Office", values.getValue("passport.issuingAuthority").value)
    }

    @Test
    fun `only the passport and national ID numbers follow the conceal fields option`() = runTest {
        val revealed = values(passport, concealFields = false)
        val concealed = values(passport, concealFields = true)

        secretIds.forEach { id ->
            assertFalse(revealed.getValue(id).visibility.concealed, id)
            assertTrue(concealed.getValue(id).visibility.concealed, id)
        }
        concealed.values
            .filter { it.id !in secretIds }
            .forEach { item ->
                assertFalse(item.visibility.concealed, item.id)
            }
    }

    @Test
    fun `only the passport and national ID numbers are monospace`() = runTest {
        val values = values(passport, concealFields = false)

        assertEquals(
            secretIds,
            values.values.filter { it.monospace }.map { it.id },
        )
    }

    @Test
    fun `the passport number copies with its own title and shortcut`() = runTest {
        val values = values(passport, concealFields = false)

        val copyAction = values.getValue("passport.passportNumber").dropdown
            .filterIsInstance<FlatItemAction>()
            .single { it.title == Res.string.copy_passport_number.wrap() }
        assertEquals(KeyShortcut(GlobalShortcutKey.C, isCtrlPressed = true), copyAction.shortcut)

        // The national ID number copies as a plain value.
        val nationalIdCopyAction = values.getValue("passport.nationalIdentificationNumber").dropdown
            .filterIsInstance<FlatItemAction>()
            .single { it.title == Res.string.copy.wrap() }
        assertNull(nationalIdCopyAction.shortcut)
    }

    @Test
    fun `the dates show formatted`() = runTest {
        val values = values(passport, concealFields = false)

        assertEquals("medium:1988-07-09", values.getValue("passport.dateOfBirth").value)
        assertEquals("medium:2022-06-07", values.getValue("passport.issueDate").value)
        assertEquals("medium:2032-06-07", values.getValue("passport.expirationDate").value)
    }

    @Test
    fun `a date in another format shows as it is written`() = runTest {
        val values = values(
            passport.copy(
                dateOfBirth = "09/07/1988",
                expirationDate = " 2032-06-07 ",
            ),
            concealFields = false,
        )

        assertEquals("09/07/1988", values.getValue("passport.dateOfBirth").value)
        assertEquals("medium:2032-06-07", values.getValue("passport.expirationDate").value)
    }

    @Test
    fun `an empty passport shows nothing`() = runTest {
        val blank = DSecret.Passport(
            surname = "",
            givenName = "",
            dateOfBirth = "",
            sex = "",
            birthPlace = "",
            nationality = "",
            issuingCountry = "",
            passportNumber = "",
            passportType = "",
            nationalIdentificationNumber = "",
            issuingAuthority = "",
            issueDate = "",
            expirationDate = "",
        )
        assertEquals(emptyList(), items(blank, concealFields = false))
        assertEquals(emptyList(), items(DSecret.Passport(), concealFields = false))
        assertEquals(emptyList(), items(null, concealFields = false))
    }

    @Test
    fun `a concealed passport number asks to confirm the access before it is copied`() = runTest {
        val clipboard = RecordingClipboardService()
        var verifications = 0
        val values = values(
            passport = passport,
            concealFields = true,
            clipboard = clipboard,
            verify = { verifications += 1 },
        )

        val copyAction = values.getValue("passport.passportNumber").dropdown
            .filterIsInstance<FlatItemAction>()
            .single { it.title == Res.string.copy_passport_number.wrap() }
        copyAction.onClick!!.invoke()

        assertEquals(1, verifications)
        assertTrue(clipboard.clips.isEmpty())
    }

    private suspend fun TestScope.values(
        passport: DSecret.Passport?,
        concealFields: Boolean,
        clipboard: RecordingClipboardService = RecordingClipboardService(),
        verify: ((() -> Unit) -> Unit)? = null,
    ) = items(
        passport = passport,
        concealFields = concealFields,
        clipboard = clipboard,
        verify = verify,
    )
        .filterIsInstance<VaultViewItem.Value>()
        .associateBy { it.id }

    private suspend fun TestScope.items(
        passport: DSecret.Passport?,
        concealFields: Boolean,
        clipboard: RecordingClipboardService = RecordingClipboardService(),
        verify: ((() -> Unit) -> Unit)? = null,
    ): List<VaultViewItem> = testCipherContentItems(
        cipher = createSecret(
            id = "cipher-passport",
            type = DSecret.Type.Passport,
        ).copy(passport = passport),
        secrecy = CipherContentSecrecy(
            concealFields = concealFields,
            verify = verify,
        ),
        clipboard = clipboard,
        dateFormatter = MediumDateFormatter,
        items = RememberStateFlowScope::cipherPassportItems,
    )
}
