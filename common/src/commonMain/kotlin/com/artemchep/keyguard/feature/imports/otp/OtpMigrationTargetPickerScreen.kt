package com.artemchep.keyguard.feature.imports.otp

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import com.artemchep.keyguard.feature.dialog.Dialog
import com.artemchep.keyguard.feature.home.vault.link.CipherLinkPickerItems
import com.artemchep.keyguard.feature.navigation.RouteResultTransmitter
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.icons.icon
import org.jetbrains.compose.resources.stringResource

@Composable
fun OtpMigrationTargetPickerScreen(
    args: OtpMigrationTargetPickerRoute.Args,
    transmitter: RouteResultTransmitter<OtpMigrationTargetPickerResult>,
) {
    val state = produceOtpMigrationTargetPickerState(
        args = args,
        transmitter = transmitter,
    )
    Dialog(
        icon = icon(Icons.Outlined.Key),
        title = {
            Text(stringResource(Res.string.otp_migration_picker_title))
        },
        contentScrollable = false,
        content = {
            CipherLinkPickerItems(
                query = state.query,
                items = state.items,
                emptyText = stringResource(Res.string.items_empty_label),
            )
        },
        actions = {
            val updatedOnDeny by rememberUpdatedState(state.onDeny)
            TextButton(
                enabled = updatedOnDeny != null,
                onClick = {
                    updatedOnDeny?.invoke()
                },
            ) {
                Text(stringResource(Res.string.close))
            }
        },
    )
}
