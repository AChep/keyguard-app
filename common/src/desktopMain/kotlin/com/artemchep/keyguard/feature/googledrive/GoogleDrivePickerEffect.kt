package com.artemchep.keyguard.feature.googledrive

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.NavigationIntent

@Composable
internal actual fun GoogleDrivePickerEffect(
    picker: GoogleDriveSettingsState.Picker,
) {
    val controller = LocalNavigationController.current
    // The address is unique to each pick, so it opens once.
    LaunchedEffect(picker.url) {
        controller.queue(NavigationIntent.NavigateToBrowser(picker.url))
    }
}
