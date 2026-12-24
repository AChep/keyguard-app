package com.artemchep.keyguard.feature.home.settings.component

import org.koin.core.scope.Scope

/** The status of Keyguard's fill keyboard, an Android input method. */
expect fun settingAutofillKeyboardProvider(
    koinScope: Scope,
): SettingComponent
