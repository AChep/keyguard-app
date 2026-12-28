package com.artemchep.keyguard.feature.home.settings.accounts.model

import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.auth.bitwarden.BitwardenLoginRoute
import com.artemchep.keyguard.feature.auth.bitwarden.BitwardenLoginRouteFactoryDefault
import com.artemchep.keyguard.feature.auth.keepass.KeePassLoginRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountAddRoute
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.navigation.RouteResultReceiver
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.provider.bitwarden.mapper.labelRes
import kotlin.test.Test
import kotlin.test.assertEquals

class AddAccountOptionsTest {
    private val phone = Platform.Mobile.Android(
        isChromebook = false,
        isWatch = false,
        sdk = 34,
    )

    private val watch = phone.copy(isWatch = true)

    @Test
    fun `phones and desktops list private and shared vaults first`() {
        listOf(phone, Platform.Desktop.Windows).forEach { platform ->
            assertEquals(
                listOf(
                    AddAccountOption.PRIVATE_VAULT,
                    AddAccountOption.SHARED_VAULT,
                    AddAccountOption.BITWARDEN,
                    AddAccountOption.KEEPASS,
                ),
                addableAccountOptions(platform),
            )
        }
    }

    @Test
    fun `a watch lists only Bitwarden and KeePass`() {
        assertEquals(
            listOf(AddAccountOption.BITWARDEN, AddAccountOption.KEEPASS),
            addableAccountOptions(watch),
        )
    }

    @Test
    fun `the vaults are a group of their own before the other providers`() {
        assertEquals(
            listOf(
                listOf(AddAccountOption.PRIVATE_VAULT, AddAccountOption.SHARED_VAULT),
                listOf(AddAccountOption.BITWARDEN, AddAccountOption.KEEPASS),
            ),
            addableAccountOptions(phone).groups(),
        )
        // With no vault offered, there is one group.
        assertEquals(
            listOf(listOf(AddAccountOption.BITWARDEN, AddAccountOption.KEEPASS)),
            addableAccountOptions(watch).groups(),
        )
    }

    @Test
    fun `each option routes to the screen that adds its account`() {
        val factory = BitwardenLoginRouteFactoryDefault
        fun providerRoute(option: AddAccountOption) = (option.route(factory) {} as RouteResultReceiver<*>).innerRoute

        assertEquals(
            NativeAccountAddRoute(NativeAccountToken.Type.Private),
            AddAccountOption.PRIVATE_VAULT.route(factory) {},
        )
        assertEquals(
            NativeAccountAddRoute(NativeAccountToken.Type.Shareable),
            AddAccountOption.SHARED_VAULT.route(factory) {},
        )
        assertEquals(BitwardenLoginRoute(), providerRoute(AddAccountOption.BITWARDEN))
        assertEquals(KeePassLoginRoute, providerRoute(AddAccountOption.KEEPASS))
    }

    @Test
    fun `a vault is a native account titled as its account shows its type`() {
        listOf(
            AddAccountOption.PRIVATE_VAULT to NativeAccountToken.Type.Private,
            AddAccountOption.SHARED_VAULT to NativeAccountToken.Type.Shareable,
        ).forEach { (option, type) ->
            assertEquals(AccountType.NATIVE, option.accountType)
            assertEquals(type, option.nativeType)
            assertEquals(TextHolder.Res(type.labelRes), option.title)
            assertEquals(true, option.beta)
        }
        assertEquals(TextHolder.Value("Bitwarden"), AddAccountOption.BITWARDEN.title)
        assertEquals(TextHolder.Value("KeePass"), AddAccountOption.KEEPASS.title)
    }
}
