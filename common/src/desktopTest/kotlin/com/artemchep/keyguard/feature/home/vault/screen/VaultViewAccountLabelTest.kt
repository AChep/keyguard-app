package com.artemchep.keyguard.feature.home.vault.screen

import com.artemchep.keyguard.feature.auth.AccountViewRoute
import com.artemchep.keyguard.feature.auth.AccountViewRouteFactoryDefault
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.apple.InMemoryScreenStateStore
import com.artemchep.keyguard.feature.home.vault.apple.RecordingClipboardService
import com.artemchep.keyguard.feature.home.vault.apple.RecordingNavigationController
import com.artemchep.keyguard.feature.home.vault.apple.RecordingShowMessage
import com.artemchep.keyguard.feature.home.vault.apple.newVaultListTestScope
import com.artemchep.keyguard.feature.home.vault.screen.content.savedToAccountLabel
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.toRoute
import com.artemchep.keyguard.test.createAccount
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class VaultViewAccountLabelTest {
    @Test
    fun `vaults with identical names open their own account`() = runTest {
        val navigation = RecordingNavigationController(backgroundScope)
        val scope = newVaultListTestScope(
            screenName = "vault_view",
            screenScope = backgroundScope,
            appScope = backgroundScope,
            screenStateStore = InMemoryScreenStateStore(),
            navigationController = navigation,
            showMessage = RecordingShowMessage(),
            clipboardService = RecordingClipboardService(),
        )
        val name = "🔑 Personal vault"
        val accounts = listOf(
            createAccount("first", AccountType.NATIVE),
            createAccount("second", AccountType.KEEPASS),
        )
        for (account in accounts) {
            val label = scope.savedToAccountLabel(
                account = account.copy(username = null, host = name),
                accountViewRouteFactory = AccountViewRouteFactoryDefault,
            )
            val span = label.text.spanStyles.single()
            assertEquals(name, label.text.text.substring(span.start, span.end))
            assertNotNull(label.onClick).invoke()
        }
        val routes = accounts.map { AccountViewRoute(it.id) }
        assertEquals(routes.map { NavigationIntent.NavigateToRoute(it) }, navigation.intents.toList())
        // The route survives a restart.
        assertEquals(routes, routes.map { it.descriptor.toRoute() })
    }
}
