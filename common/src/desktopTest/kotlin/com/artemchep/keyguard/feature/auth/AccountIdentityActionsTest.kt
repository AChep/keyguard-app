package com.artemchep.keyguard.feature.auth

import com.artemchep.keyguard.feature.auth.keyguard.keyguardTestProxy
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeFakeScreen
import com.artemchep.keyguard.feature.auth.nativeaccount.click
import com.artemchep.keyguard.feature.colorpicker.ColorPickerRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactoryDefault
import com.artemchep.keyguard.feature.detail.DetailBinding
import com.artemchep.keyguard.feature.navigation.RouteResultReceiver
import com.artemchep.keyguard.test.createProfile
import com.artemchep.keyguard.ui.FlatItemAction
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class AccountIdentityActionsTest {
    @Test
    fun editorsRemainAvailableWhenTheAccountHasNoName() = runBlocking {
        val screen = NativeFakeScreen()
        try {
            val scope = screen.create()
            val profile = createProfile("id", name = "")
            val actions = accountEditActions(
                scope = DetailBinding(scope),
                profile = profile,
                confirmationRouteFactory = ConfirmationRouteFactoryDefault,
                putAccountNameById = keyguardTestProxy { _, _ -> error("Name change was cancelled") },
                putAccountColorById = keyguardTestProxy { _, _ -> error("No color was picked") },
            )
            assertEquals(listOf("account.name.edit", "account.name.editColor"), actions.map { it.id })
            var field: ConfirmationRoute.Args.Item.StringItem? = null
            screen.answers.add { args ->
                field = assertIs<ConfirmationRoute.Args.Item.StringItem>(args.items.single())
                ConfirmationResult.Deny
            }
            screen.click(actions.first().onClick!!)
            assertEquals("", field?.value)
            assertEquals(true, field?.canBeEmpty)
            screen.click(actions.last().onClick!!)
            val route = assertIs<RouteResultReceiver<*>>(screen.routes.single())
            val color = assertIs<ColorPickerRoute>(route.innerRoute)
            assertEquals(profile.accentColor.dark, color.args.color)
            assertTrue(screen.errors.isEmpty())
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun theNameMenuCopiesTheFullNameAndContainsNoEditors() = runBlocking {
        val screen = NativeFakeScreen()
        try {
            val scope = screen.create()
            val name = accountNameItem(scope, "Personal account", scope.copier())
            val actions = name.dropdown.filterIsInstance<FlatItemAction>()
            assertTrue(actions.none { it.id == "account.name.edit" || it.id == "account.name.editColor" })
            actions.single { it.id == "account.name.copy" }.onClick!!.invoke()
            assertEquals(listOf(name.value), screen.copied.toList())
        } finally {
            screen.scope.cancel()
        }
    }
}
