package com.artemchep.keyguard.feature.home.vault.screen.content

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.GlobalShortcutKey
import com.artemchep.keyguard.feature.home.vault.apple.RecordingClipboardService
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.keyboard.KeyShortcut
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.copy_license_number
import com.artemchep.keyguard.test.MediumDateFormatter
import com.artemchep.keyguard.test.createSecret
import com.artemchep.keyguard.ui.FlatItemAction
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CipherDriversLicenseItemsTest {
    private val driversLicense = DSecret.DriversLicense(
        firstName = "Jane",
        middleName = "Q",
        lastName = "Doe",
        dateOfBirth = "1987-04-12",
        licenseNumber = "L0246813",
        issuingCountry = "US",
        issuingState = "CA",
        issueDate = "2021-06-30",
        expirationDate = "2031-06-30",
        issuingAuthority = "DMV",
        licenseClass = "C",
    )

    @Test
    fun `all fields of a driver's license show in order`() = runTest {
        val items = items(driversLicense, concealFields = false)

        assertEquals(
            listOf(
                "driversLicense.firstName",
                "driversLicense.middleName",
                "driversLicense.lastName",
                "driversLicense.licenseNumber",
                "driversLicense.dateOfBirth",
                "driversLicense.issuingCountry",
                "driversLicense.issuingState",
                "driversLicense.issuingAuthority",
                "driversLicense.issueDate",
                "driversLicense.expirationDate",
                "driversLicense.licenseClass",
            ),
            items.map { it.id },
        )
        val values = items.filterIsInstance<VaultViewItem.Value>().associateBy { it.id }
        assertEquals("Jane", values.getValue("driversLicense.firstName").value)
        assertEquals("L0246813", values.getValue("driversLicense.licenseNumber").value)
        assertEquals("C", values.getValue("driversLicense.licenseClass").value)
    }

    @Test
    fun `only the license number follows the conceal fields option`() = runTest {
        val revealed = values(driversLicense, concealFields = false)
        val concealed = values(driversLicense, concealFields = true)

        assertFalse(revealed.getValue("driversLicense.licenseNumber").visibility.concealed)
        assertTrue(concealed.getValue("driversLicense.licenseNumber").visibility.concealed)
        concealed.values
            .filter { it.id != "driversLicense.licenseNumber" }
            .forEach { item ->
                assertFalse(item.visibility.concealed, item.id)
            }
    }

    @Test
    fun `only the license number is monospace`() = runTest {
        val values = values(driversLicense, concealFields = false)

        assertEquals(
            listOf("driversLicense.licenseNumber"),
            values.values.filter { it.monospace }.map { it.id },
        )
    }

    @Test
    fun `the license number copies with its own title and shortcut`() = runTest {
        val values = values(driversLicense, concealFields = false)

        val copyAction = values.getValue("driversLicense.licenseNumber").dropdown
            .filterIsInstance<FlatItemAction>()
            .single { it.title == Res.string.copy_license_number.wrap() }
        assertEquals(KeyShortcut(GlobalShortcutKey.C, isCtrlPressed = true), copyAction.shortcut)
    }

    @Test
    fun `the dates show formatted`() = runTest {
        val values = values(driversLicense, concealFields = false)

        assertEquals("medium:1987-04-12", values.getValue("driversLicense.dateOfBirth").value)
        assertEquals("medium:2021-06-30", values.getValue("driversLicense.issueDate").value)
        assertEquals("medium:2031-06-30", values.getValue("driversLicense.expirationDate").value)
    }

    @Test
    fun `a date in another format shows as it is written`() = runTest {
        val values = values(
            driversLicense.copy(
                dateOfBirth = "12/04/1987",
                expirationDate = " 2031-06-30 ",
            ),
            concealFields = false,
        )

        assertEquals("12/04/1987", values.getValue("driversLicense.dateOfBirth").value)
        assertEquals("medium:2031-06-30", values.getValue("driversLicense.expirationDate").value)
    }

    @Test
    fun `an empty driver's license shows nothing`() = runTest {
        val blank = DSecret.DriversLicense(
            firstName = "",
            middleName = "",
            lastName = "",
            dateOfBirth = "",
            licenseNumber = "",
            issuingCountry = "",
            issuingState = "",
            issueDate = "",
            expirationDate = "",
            issuingAuthority = "",
            licenseClass = "",
        )
        assertEquals(emptyList(), items(blank, concealFields = false))
        assertEquals(emptyList(), items(DSecret.DriversLicense(), concealFields = false))
        assertEquals(emptyList(), items(null, concealFields = false))
    }

    @Test
    fun `a concealed license number asks to confirm the access before it is copied`() = runTest {
        val clipboard = RecordingClipboardService()
        var verifications = 0
        val values = values(
            driversLicense = driversLicense,
            concealFields = true,
            clipboard = clipboard,
            verify = { verifications += 1 },
        )

        val copyAction = values.getValue("driversLicense.licenseNumber").dropdown
            .filterIsInstance<FlatItemAction>()
            .single { it.title == Res.string.copy_license_number.wrap() }
        copyAction.onClick!!.invoke()

        assertEquals(1, verifications)
        assertTrue(clipboard.clips.isEmpty())
    }

    private suspend fun TestScope.values(
        driversLicense: DSecret.DriversLicense?,
        concealFields: Boolean,
        clipboard: RecordingClipboardService = RecordingClipboardService(),
        verify: ((() -> Unit) -> Unit)? = null,
    ) = items(
        driversLicense = driversLicense,
        concealFields = concealFields,
        clipboard = clipboard,
        verify = verify,
    )
        .filterIsInstance<VaultViewItem.Value>()
        .associateBy { it.id }

    private suspend fun TestScope.items(
        driversLicense: DSecret.DriversLicense?,
        concealFields: Boolean,
        clipboard: RecordingClipboardService = RecordingClipboardService(),
        verify: ((() -> Unit) -> Unit)? = null,
    ): List<VaultViewItem> = testCipherContentItems(
        cipher = createSecret(
            id = "cipher-drivers-license",
            type = DSecret.Type.DriversLicense,
        ).copy(driversLicense = driversLicense),
        secrecy = CipherContentSecrecy(
            concealFields = concealFields,
            verify = verify,
        ),
        clipboard = clipboard,
        dateFormatter = MediumDateFormatter,
        items = RememberStateFlowScope::cipherDriversLicenseItems,
    )
}
