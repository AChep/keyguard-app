package com.artemchep.keyguard.feature.authrequest

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.ui.graphics.vector.ImageVector
import com.artemchep.keyguard.feature.auth.keyguard.pairing.keyguardPlatformIcon

internal fun AuthRequestDeviceKind.icon(): ImageVector = when (this) {
    AuthRequestDeviceKind.CLI -> Icons.Outlined.Terminal
    AuthRequestDeviceKind.EXTENSION -> Icons.Outlined.Extension
    AuthRequestDeviceKind.ANDROID -> keyguardPlatformIcon("android")
    AuthRequestDeviceKind.IOS -> keyguardPlatformIcon("ios")
    AuthRequestDeviceKind.MACOS -> keyguardPlatformIcon("macos")
    AuthRequestDeviceKind.WINDOWS -> keyguardPlatformIcon("windows")
    AuthRequestDeviceKind.LINUX -> keyguardPlatformIcon("linux")
    AuthRequestDeviceKind.BROWSER -> Icons.Outlined.Language
    AuthRequestDeviceKind.OTHER -> Icons.Outlined.Devices
}
