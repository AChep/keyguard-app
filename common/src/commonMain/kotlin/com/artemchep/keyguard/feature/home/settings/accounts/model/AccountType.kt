package com.artemchep.keyguard.feature.home.settings.accounts.model

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.FilePresent
import androidx.compose.ui.graphics.vector.ImageVector
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.platform.isPortable
import com.artemchep.keyguard.platform.util.hasWatch
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.ic_logo_bitwarden
import com.artemchep.keyguard.res.ic_keyguard
import com.artemchep.keyguard.res.ic_logo_keepass
import org.jetbrains.compose.resources.DrawableResource

enum class AccountType(
    val fullName: String,
    val beta: Boolean = false,
    val local: Boolean = false,
    val capabilities: ProviderCapabilities,
    val logoImageRes: DrawableResource,
    val iconImageVector: ImageVector,
) {
    BITWARDEN(
        fullName = "Bitwarden",
        capabilities = ProviderCapabilities(
            supportsSends = true,
        ),
        logoImageRes = Res.drawable.ic_logo_bitwarden,
        iconImageVector = Icons.Outlined.Cloud,
    ),
    KEEPASS(
        fullName = "KeePass",
        beta = true,
        local = true,
        capabilities = ProviderCapabilities(
            supportsSends = false,
        ),
        logoImageRes = Res.drawable.ic_logo_keepass,
        iconImageVector = Icons.Outlined.FilePresent,
    ),
    NATIVE(
        fullName = "Keyguard",
        beta = true,
        local = true,
        capabilities = ProviderCapabilities(
            supportsSends = false,
        ),
        logoImageRes = Res.drawable.ic_keyguard,
        iconImageVector = Icons.Outlined.Devices,
    ),
}

/** Account types available to [addableAccountOptions] and the account screen on this platform. */
fun addableAccountTypes(
    platform: Platform = CurrentPlatform,
    portable: Boolean = isPortable,
): List<AccountType> = AccountType.entries
    .filter { type ->
        when (type) {
            AccountType.BITWARDEN -> true

            // The account of a local database keeps its absolute path.
            AccountType.KEEPASS -> !portable

            AccountType.NATIVE -> !platform.hasWatch()
        }
    }

data class ProviderCapabilities(
    val supportsSends: Boolean,
)
