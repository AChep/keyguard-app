package com.artemchep.keyguard.feature.home.vault.quicksearch

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.VaultState
import com.artemchep.keyguard.feature.keyguard.ManualAppScreen
import com.artemchep.keyguard.feature.keyguard.ManualAppScreenOnCreate
import com.artemchep.keyguard.feature.keyguard.ManualAppScreenOnLoading
import com.artemchep.keyguard.feature.keyguard.ManualAppScreenOnUnlock
import com.artemchep.keyguard.feature.keyguard.VaultNavigationContent
import com.artemchep.keyguard.feature.navigation.NavigationNode
import com.artemchep.keyguard.feature.navigation.NavigationRouter

@Composable
fun QuickSearchAppScreen() {
    ManualAppScreen { vaultState ->
        when (vaultState) {
            is VaultState.Create -> ManualAppScreenOnCreate(vaultState)
            is VaultState.Unlock -> ManualAppScreenOnUnlock(vaultState)
            is VaultState.Loading -> ManualAppScreenOnLoading(vaultState)
            is VaultState.Main -> {
                VaultNavigationContent(vaultState.session) {
                    NavigationRouter(
                        id = "quick_search",
                        initial = QuickSearchRoute,
                    ) { entries ->
                        NavigationNode(
                            entries = entries,
                        )
                    }
                }
            }
        }
    }
}
