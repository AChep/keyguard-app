package com.artemchep.keyguard.platform

fun Platform.hasShareFeature(): Boolean = when (this) {
    is Platform.Mobile -> true
    is Platform.Desktop -> false
}

/** Keyguard's fill keyboard, an Android input method; a watch has no room for it. */
fun Platform.hasAutofillKeyboard(): Boolean = when (this) {
    is Platform.Mobile.Android -> !isWatch
    is Platform.Mobile -> false
    is Platform.Desktop -> false
}

fun Platform.hasAutofillInlineSuggestions(): Boolean = when (this) {
    is Platform.Mobile.Android -> sdk >= 30 // Android R
    is Platform.Mobile -> false
    is Platform.Desktop -> false
}
