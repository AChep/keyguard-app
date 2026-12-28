package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.auth.common.SwitchFieldModel
import com.artemchep.keyguard.feature.home.vault.component.SwitchItem
import com.artemchep.keyguard.feature.p2psync.mailbox.MailboxLimits
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_link_connection_relay_storage_title
import com.artemchep.keyguard.res.days_plural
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
