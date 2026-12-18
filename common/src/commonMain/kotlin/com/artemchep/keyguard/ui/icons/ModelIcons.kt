package com.artemchep.keyguard.ui.icons

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.CreditCard
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material.icons.outlined.PermIdentity
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Star
import androidx.compose.ui.graphics.vector.ImageVector
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.model.FilterIcon

fun DSecret.Type.iconImageVector() = when (this) {
    DSecret.Type.Login -> Icons.Outlined.Password
    DSecret.Type.Card -> Icons.Outlined.CreditCard
    DSecret.Type.Identity -> Icons.Outlined.PermIdentity
    DSecret.Type.SecureNote -> Icons.Outlined.KeyguardNote
    DSecret.Type.SshKey -> Icons.Outlined.KeyguardSshKey
    DSecret.Type.BankAccount -> Icons.Outlined.AccountBalance
    DSecret.Type.DriversLicense -> Icons.Outlined.DirectionsCar
    DSecret.Type.Passport -> Icons.Outlined.Public
    DSecret.Type.GpgKey -> Icons.Outlined.KeyguardGpgKey
    DSecret.Type.Environment -> Icons.Outlined.Code
    DSecret.Type.None -> Icons.Stub
}

fun DSend.Type.iconImageVector() = when (this) {
    DSend.Type.Text -> Icons.Outlined.KeyguardNote
    DSend.Type.File -> Icons.Outlined.KeyguardAttachment
    DSend.Type.Item -> Icons.Outlined.KeyguardCipher
    DSend.Type.None -> Icons.Stub
}

// A flat mapping of every icon, not branching logic.
@Suppress("CyclomaticComplexMethod")
fun FilterIcon.imageVector(): ImageVector = when (this) {
    is FilterIcon.CipherType -> type.iconImageVector()
    FilterIcon.Glyph.Favorite -> Icons.Outlined.Star
    FilterIcon.Glyph.Key -> Icons.Outlined.Key
    FilterIcon.Glyph.Password -> Icons.Outlined.Password
    FilterIcon.Glyph.Attachment -> Icons.Outlined.KeyguardAttachment
    FilterIcon.Glyph.AuthReprompt -> Icons.Outlined.KeyguardAuthReprompt
    FilterIcon.Glyph.BroadWebsites -> Icons.Outlined.KeyguardBroadWebsites
    FilterIcon.Glyph.DuplicateWebsites -> Icons.Outlined.KeyguardDuplicateWebsites
    FilterIcon.Glyph.ExpiringItems -> Icons.Outlined.KeyguardExpiringItems
    FilterIcon.Glyph.FailedItems -> Icons.Outlined.KeyguardFailedItems
    FilterIcon.Glyph.IgnoredAlerts -> Icons.Outlined.KeyguardIgnoredAlerts
    FilterIcon.Glyph.IncompleteItems -> Icons.Outlined.KeyguardIncompleteItems
    FilterIcon.Glyph.Passkey -> Icons.Outlined.KeyguardPasskey
    FilterIcon.Glyph.PendingSyncItems -> Icons.Outlined.KeyguardPendingSyncItems
    FilterIcon.Glyph.PwnedPassword -> Icons.Outlined.KeyguardPwnedPassword
    FilterIcon.Glyph.PwnedWebsites -> Icons.Outlined.KeyguardPwnedWebsites
    FilterIcon.Glyph.ReusedPassword -> Icons.Outlined.KeyguardReusedPassword
    FilterIcon.Glyph.SshKey -> Icons.Outlined.KeyguardSshKey
    FilterIcon.Glyph.TwoFa -> Icons.Outlined.KeyguardTwoFa
    FilterIcon.Glyph.UnsecureWebsites -> Icons.Outlined.KeyguardUnsecureWebsites
    FilterIcon.Glyph.UnusableGpgKey -> Icons.Outlined.KeyguardUnusableGpgKey
    FilterIcon.Glyph.WeakGpgKey -> Icons.Outlined.KeyguardWeakGpgKey
}
