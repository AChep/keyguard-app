package com.artemchep.keyguard.common.model

/**
 * The longest password that still counts as a PIN code.
 */
const val PIN_CODE_MAX_LENGTH = 12

/**
 * Returns `true` if this password is a PIN code: 1 to [PIN_CODE_MAX_LENGTH]
 * ASCII digits, with no spaces or separators.
 */
fun String.isPinCode(): Boolean =
    length in 1..PIN_CODE_MAX_LENGTH &&
            all { it in '0'..'9' }

/** `true` if this password is a PIN code that the user does not want checked. */
fun String?.isSkippedPinCode(checkPinPasswords: Boolean): Boolean =
    !checkPinPasswords && this?.isPinCode() == true
