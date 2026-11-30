package com.artemchep.keyguard.feature.googledrive

import androidx.compose.runtime.Composable

/** Native Apple apps open the picker with SwiftUI and ASWebAuthenticationSession. */
@Composable
internal actual fun GoogleDrivePickerEffect(
    picker: GoogleDriveSettingsState.Picker,
) = Unit
