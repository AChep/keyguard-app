package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.feature.p2psync.model.DeviceRecordRules
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.provider.keyguard.keyguardPlatformName

/** The name and platform recorded for this device when creating or joining a vault. */
internal class NativeDeviceLabel(name: String?) {
    val label = name?.trim()?.takeIf(DeviceRecordRules::isValidLabel)
    val platform = CurrentPlatform.keyguardPlatformName()
}
