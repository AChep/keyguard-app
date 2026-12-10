package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.service.googleauthenticator.OtpMigrationService
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.createConfirmationDialogIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import kotlinx.coroutines.launch

/**
 * Fills the one-time password field from a scanned QR code. A Google
 * Authenticator export that holds several accounts asks which one to use.
 */
internal fun RememberStateFlowScope.onTotpScanned(
    uri: String,
    otpMigrationService: OtpMigrationService,
    confirmationRouteFactory: ConfirmationRouteFactory,
    onPicked: (String) -> Unit,
) {
    val entries = otpMigrationService.handler(uri)
        ?.parse(uri)
        ?.getOrNull()
        ?.entries
    when {
        // Not an export, or one we can't read: keep the value as is,
        // so the field shows it with an error.
        entries.isNullOrEmpty() -> onPicked(uri)
        entries.size == 1 -> onPicked(entries.single().uri)
        else -> screenScope.launch {
            val untitled = translate(Res.string.untitled)
            val items = entries.mapIndexed { index, entry ->
                ConfirmationRoute.Args.Item.EnumItem.Item(
                    key = index.toString(),
                    title = entry.title ?: untitled,
                    text = entry.text,
                )
            }
            val intent = createConfirmationDialogIntent(
                confirmationRouteFactory = confirmationRouteFactory,
                item = ConfirmationRoute.Args.Item.EnumItem(
                    key = "account",
                    value = items.first().key,
                    items = items,
                ),
                title = translate(Res.string.otp_migration_pick_account_title),
            ) { key ->
                val entry = key.toIntOrNull()
                    ?.let(entries::getOrNull)
                    ?: return@createConfirmationDialogIntent
                onPicked(entry.uri)
            }
            navigate(intent)
        }
    }
}
