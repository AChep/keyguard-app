package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.model.AutoUnlockMethod
import com.artemchep.keyguard.common.model.UnlockMethods
import com.artemchep.keyguard.common.model.VaultState.Unlock.AutoPrompt
import com.artemchep.keyguard.common.service.settings.SettingsReadRepository
import com.artemchep.keyguard.util.yubikey.YubiKeyClient
import com.artemchep.keyguard.util.yubikey.YubiKeyOperation
import com.artemchep.keyguard.util.yubikey.YubiKeyResult
import kotlinx.coroutines.flow.first

/** Only the foreground unlock screen invokes the selected device check. */
class DesktopAutoUnlock(
    private val settings: SettingsReadRepository,
    private val yubiKey: YubiKeyClient,
    private val hasFido2Key: suspend () -> Boolean,
) {
    suspend fun prompt(methods: UnlockMethods, yubiKeySlot: Int?): AutoPrompt {
        return runCatchingNonFatal {
            val availability = settings.getAutoUnlockSettings().first().resolve(methods)
            val fallback = availability.biometricFallback == true
            when (val method = availability.selected) {
                AutoUnlockMethod.None -> AutoPrompt.None
                AutoUnlockMethod.Biometric -> AutoPrompt.Biometric
                AutoUnlockMethod.YubiKey -> AutoPrompt.SecurityKey(method, fallback) {
                    val inspection = YubiKeyOperation.Inspect(requireNotNull(yubiKeySlot))
                    (yubiKey.execute(inspection) as YubiKeyResult.SlotStatus).configured
                }
                AutoUnlockMethod.Fido2 -> AutoPrompt.SecurityKey(method, fallback, hasFido2Key)
            }
        }.getOrDefault(AutoPrompt.None)
    }
}
