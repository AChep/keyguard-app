package com.artemchep.keyguard.feature.imports.otp

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.feature.qr.VaultQrScan

/**
 * Imports the accounts of Google Authenticator export QR codes: each
 * becomes a new login of the account, or is added to an existing login.
 *
 * The scanned accounts live only as long as the screen; they are never
 * written anywhere but the vault.
 */
class OtpMigrationImportRoute(
    val args: Args,
) : Route {
    data class Args(
        /**
         * The account the new items are created in.
         */
        val accountId: AccountId,
        val initialScan: VaultQrScan? = null,
    )

    @Composable
    override fun Content() {
        OtpMigrationImportScreen(
            args = args,
        )
    }
}
