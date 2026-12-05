package com.artemchep.keyguard.feature.googledrive

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.service.googledrive.GoogleAuthorizationPrompt

/** Native Apple sign-in is hosted by SwiftUI and ASWebAuthenticationSession. */
@Composable
internal actual fun GoogleAuthorizationEffect(
    prompt: GoogleAuthorizationPrompt,
) = Unit
