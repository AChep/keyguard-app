package com.artemchep.keyguard.common.exception

import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.yubikey_unlock_error_failed_text
import com.artemchep.keyguard.res.yubikey_unlock_error_failed_title

class YubiKeyAuthCanceledException : RuntimeException()

class YubiKeyUnlockDecryptException(
    cause: Throwable,
) : RuntimeException("Failed to restore the vault key from the YubiKey protector.", cause), Readable {
    override val title = TextHolder.Res(Res.string.yubikey_unlock_error_failed_title)
    override val text = TextHolder.Res(Res.string.yubikey_unlock_error_failed_text)
}
