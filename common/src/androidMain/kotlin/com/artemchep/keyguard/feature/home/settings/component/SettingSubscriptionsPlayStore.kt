package com.artemchep.keyguard.feature.home.settings.component

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import com.artemchep.keyguard.feature.home.settings.KgAction
import com.artemchep.keyguard.feature.home.settings.LocalSettingPaneComponents
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.util.hasSubscription
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.icons.ChevronIcon
import kotlinx.coroutines.flow.flowOf
import org.jetbrains.compose.resources.stringResource
import org.koin.core.scope.Scope

actual fun settingSubscriptionsPlayStoreProvider(
    koinScope: Scope,
): SettingComponent = if (CurrentPlatform.hasSubscription(koinScope.get())) {
    settingSubscriptionsPlayStoreProvider()
} else {
    flowOf(null)
}

fun settingSubscriptionsPlayStoreProvider(): SettingComponent = kotlin.run {
    val item = SettingIi {
        SettingSubscriptionsPlayStore()
    }
    flowOf(item)
}

@Composable
private fun SettingSubscriptionsPlayStore() {
    val context by rememberUpdatedState(LocalContext.current)
    val controller by rememberUpdatedState(LocalNavigationController.current)
    LocalSettingPaneComponents.current.KgAction(
        icon = Icons.Outlined.Settings,
        title = stringResource(
            Res.string.pref_item_premium_manage_subscription_on_play_store_title,
        ),
        trailing = {
            ChevronIcon()
        },
        onClick = {
            val intent = run {
                val packageName = context.packageName
                val url =
                    "https://play.google.com/store/account/subscriptions?package=$packageName"
                NavigationIntent.NavigateToBrowser(url)
            }
            controller.queue(intent)
        },
    )
}
