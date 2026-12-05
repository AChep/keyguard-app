package com.artemchep.keyguard.feature.googledrive

import androidx.compose.runtime.Composable

/**
 * Opens the page of Google's file picker. The page reports the pick to the
 * app's loopback server; leaving it without a pick calls
 * [GoogleDriveSettingsState.Picker.onCancel] where the platform can tell.
 * On Apple platforms, SwiftUI opens the page instead.
 */
@Composable
internal expect fun GoogleDrivePickerEffect(
    picker: GoogleDriveSettingsState.Picker,
)
