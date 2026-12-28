package com.artemchep.keyguard.feature.home.settings.accounts.model

import com.artemchep.keyguard.platform.Platform
import kotlin.test.Test
import kotlin.test.assertEquals

class AddableAccountTypesTest {
    private val phone = Platform.Mobile.Android(
        isChromebook = false,
        isWatch = false,
        sdk = 34,
    )

    private val watch = phone.copy(isWatch = true)

    @Test
    fun `phones and desktops offer native accounts`() {
        listOf(
            phone,
            Platform.Desktop.Linux.native,
            Platform.Desktop.Linux(isFlatpak = true),
            Platform.Desktop.MacOS.Jvm(majorVersion = 15),
            Platform.Desktop.Windows,
        ).forEach { platform ->
            assertEquals(
                listOf(AccountType.BITWARDEN, AccountType.KEEPASS, AccountType.NATIVE),
                addableAccountTypes(platform),
                platform.toString(),
            )
        }
    }

    @Test
    fun `a watch does not offer a native account`() {
        assertEquals(
            listOf(AccountType.BITWARDEN, AccountType.KEEPASS),
            addableAccountTypes(watch),
        )
    }

    @Test
    fun `the portable app does not offer a KeePass account`() {
        assertEquals(
            listOf(AccountType.BITWARDEN, AccountType.NATIVE),
            addableAccountTypes(Platform.Desktop.Windows, portable = true),
        )
    }
}
