package com.artemchep.keyguard.feature.imports.otp

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.feature.navigation.DialogRouteForResult
import com.artemchep.keyguard.feature.navigation.RouteResultTransmitter

/**
 * Picks the existing login that a Google Authenticator
 * account is added to.
 */
data class OtpMigrationTargetPickerRoute(
    val args: Args,
) : DialogRouteForResult<OtpMigrationTargetPickerResult> {
    data class Args(
        /** The issuer of the account, ranks the likely items first. */
        val issuer: String?,
        /** The name of the account, ranks the likely items first. */
        val name: String?,
        /** Items that are already picked for other accounts. */
        val excludedCipherIds: Set<String> = emptySet(),
    )

    @Composable
    override fun Content(
        transmitter: RouteResultTransmitter<OtpMigrationTargetPickerResult>,
    ) {
        OtpMigrationTargetPickerScreen(
            args = args,
            transmitter = transmitter,
        )
    }
}

sealed interface OtpMigrationTargetPickerResult {
    data class Confirm(
        val cipherId: String,
    ) : OtpMigrationTargetPickerResult

    data object Deny : OtpMigrationTargetPickerResult
}
