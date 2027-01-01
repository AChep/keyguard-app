package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.URL_DOCS_SELF_HOST_RELAY
import com.artemchep.keyguard.feature.auth.common.SwitchFieldModel
import com.artemchep.keyguard.feature.home.settings.subscriptions.SubscriptionsSettingsRoute
import com.artemchep.keyguard.feature.home.vault.component.SwitchItem
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.p2psync.mailbox.MailboxLimits
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_link_connection_relay_storage_title
import com.artemchep.keyguard.res.days_plural
import com.artemchep.keyguard.res.feat_keyguard_premium_label
import com.artemchep.keyguard.res.native_relay_guide_action
import com.artemchep.keyguard.ui.theme.Dimens
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Duration.Companion.seconds

@Composable
internal fun NativeAccountRelayStorage(
    relayStorage: SwitchFieldModel,
    description: StringResource,
    elevation: Dp = 0.dp,
) {
    SwitchItem(
        elevation = elevation,
        title = { Text(stringResource(Res.string.app_link_connection_relay_storage_title)) },
        text = {
            val days = MailboxLimits.TTL_SECONDS.seconds.inWholeDays.toInt()
            val retention = pluralStringResource(Res.plurals.days_plural, days, days.toString())
            Text(stringResource(description, retention))
        },
        checked = relayStorage.checked,
        onCheckedChange = relayStorage.onChange,
    )
}

@Composable
internal fun NativeRelayPremiumActions() {
    val controller = LocalNavigationController.current
    FlowRow(modifier = Modifier.padding(horizontal = Dimens.buttonHorizontalPadding)) {
        TextButton(
            onClick = { controller.queue(NavigationIntent.NavigateToRoute(SubscriptionsSettingsRoute)) },
        ) {
            Text(stringResource(Res.string.feat_keyguard_premium_label))
        }
        TextButton(
            onClick = { controller.queue(NavigationIntent.NavigateToBrowser(url = URL_DOCS_SELF_HOST_RELAY)) },
        ) {
            Text(stringResource(Res.string.native_relay_guide_action))
        }
    }
}
