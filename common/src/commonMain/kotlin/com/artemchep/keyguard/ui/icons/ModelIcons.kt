package com.artemchep.keyguard.ui.icons

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Badge
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Book
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.CreditCard
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.List
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Monitor
import androidx.compose.material.icons.outlined.Paid
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material.icons.outlined.PermIdentity
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Scanner
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material.icons.outlined.WorkspacePremium
import androidx.compose.ui.graphics.vector.ImageVector
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.model.FilterIcon
import com.artemchep.keyguard.core.store.bitwarden.KeePassIcon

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

/**
 * Maps a KeePass predefined icon to a Material icon. Returns `null` for the default `Key`
 * icon and for icons without a sensible match, so the caller can fall through to its regular
 * icon-resolution behavior.
 */
@Suppress("CyclomaticComplexMethod") // A flat mapping of every icon.
fun KeePassIcon.iconImageVector(): ImageVector? = when (this) {
    KeePassIcon.World -> Icons.Outlined.Language
    KeePassIcon.Warning -> Icons.Outlined.Warning
    KeePassIcon.NetworkServer -> Icons.Outlined.Dns
    KeePassIcon.Notepad -> Icons.Outlined.Description
    KeePassIcon.Identity -> Icons.Outlined.Badge
    KeePassIcon.Digicam -> Icons.Outlined.PhotoCamera
    KeePassIcon.Energy -> Icons.Outlined.Bolt
    KeePassIcon.Scanner -> Icons.Outlined.Scanner
    KeePassIcon.Monitor -> Icons.Outlined.Monitor
    KeePassIcon.Email -> Icons.Outlined.Email
    KeePassIcon.Configuration -> Icons.Outlined.Settings
    KeePassIcon.EmailBox -> Icons.Outlined.Email
    KeePassIcon.Console -> Icons.Outlined.Terminal
    KeePassIcon.Printer -> Icons.Outlined.Print
    KeePassIcon.Settings -> Icons.Outlined.Settings
    KeePassIcon.Archive -> Icons.Outlined.Archive
    KeePassIcon.HomeBanking -> Icons.Outlined.AccountBalance
    KeePassIcon.Clock -> Icons.Outlined.Schedule
    KeePassIcon.EmailSearch -> Icons.Outlined.Email
    KeePassIcon.Memory -> Icons.Outlined.Memory
    KeePassIcon.TrashBin -> Icons.Outlined.Delete
    KeePassIcon.Note -> Icons.Outlined.Description
    KeePassIcon.Info -> Icons.Outlined.Info
    KeePassIcon.Package -> Icons.Outlined.Inventory2
    KeePassIcon.Folder -> Icons.Outlined.Folder
    KeePassIcon.FolderOpen -> Icons.Outlined.FolderOpen
    KeePassIcon.FolderPackage -> Icons.Outlined.Folder
    KeePassIcon.LockOpen -> Icons.Outlined.LockOpen
    KeePassIcon.Checked -> Icons.Outlined.CheckCircle
    KeePassIcon.Pen -> Icons.Outlined.Edit
    KeePassIcon.Thumbnail -> Icons.Outlined.Image
    KeePassIcon.Book -> Icons.Outlined.Book
    KeePassIcon.List -> Icons.Outlined.List
    KeePassIcon.Tool -> Icons.Outlined.Build
    KeePassIcon.Home -> Icons.Outlined.Home
    KeePassIcon.Star -> Icons.Outlined.Star
    KeePassIcon.Money -> Icons.Outlined.Paid
    KeePassIcon.Certificate -> Icons.Outlined.WorkspacePremium
    else -> null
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
