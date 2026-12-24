package com.artemchep.keyguard.platform.util

import com.artemchep.keyguard.common.service.flavor.FlavorConfig
import com.artemchep.keyguard.platform.Platform

fun Platform.hasAutofill(): Boolean = when (this) {
    is Platform.Mobile.Android -> !isChromebook && !isWatch
    is Platform.Mobile.Ios -> true
    is Platform.Desktop.MacOS.Native -> true
    // Browser extension, plus the passkey provider on Windows.
    is Platform.Desktop.Linux,
    is Platform.Desktop.MacOS.Jvm,
    Platform.Desktop.Windows,
    -> true
    else -> false
}

internal fun Platform.defaultAutofillLockedSuggestions(): Boolean =
    this is Platform.Mobile.Android && hasAutofill()

fun Platform.hasWatch(): Boolean =
    this is Platform.Mobile.Android &&
            this.isWatch

fun Platform.hasBrowser(): Boolean =
    !hasWatch()

fun Platform.hasSubscription(config: FlavorConfig): Boolean =
    !config.isFreeAsBeer && (this is Platform.Mobile.Android || this is Platform.Mobile.Ios)

/** Premium is sold on the website instead of a store. */
fun Platform.hasWebPurchase(config: FlavorConfig): Boolean = when (this) {
    is Platform.Mobile.Android -> config.isFreeAsBeer && !isWatch
    is Platform.Desktop -> this !is Platform.Apple && !config.isFreeAsBeer
    else -> false
}

fun Platform.hasDynamicShortcuts(): Boolean =
    this is Platform.Mobile.Android
