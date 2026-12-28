package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.usecase.GetAppLinkThisDevice
import com.artemchep.keyguard.feature.p2psync.model.DeviceRecordRules
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.provider.keyguard.keyguardPlatformName
import kotlinx.coroutines.flow.first

/**
 * What this device's `deviceAdd` says of it, for every device of the account to show: its
 * [label], null where it has none, and its [platform].
 */
class NativeDeviceLabel(
    val label: String?,
    val platform: String,
)

/**
 * This device's [NativeDeviceLabel], the one a new account and a pairing put in its `deviceAdd`:
 * the name linked devices know it by ([getAppLinkThisDevice]), trimmed, where it is a valid name
 * of a device ([DeviceRecordRules.isValidLabel]), and the platform a device record names. A name
 * that cannot be read is none: the device is added without it.
 */
suspend fun thisNativeDeviceLabel(getAppLinkThisDevice: GetAppLinkThisDevice?): NativeDeviceLabel {
    val label = runCatchingNonFatal { getAppLinkThisDevice?.invoke()?.first()?.label }
        .getOrNull()
        ?.trim()
        ?.takeIf(DeviceRecordRules::isValidLabel)
    return NativeDeviceLabel(label, CurrentPlatform.keyguardPlatformName())
}
