@file:JvmName("PlatformTheme")

package com.artemchep.keyguard.ui.theme

import android.os.Build
import android.view.Window
import androidx.activity.compose.LocalActivity
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowCompat

@Composable
actual fun appDynamicDarkColorScheme(): ColorScheme =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val context = LocalContext.current
        dynamicDarkColorScheme(context)
    } else {
        // Use whatever default Google has to offer.
        darkColorScheme()
    }

@Composable
actual fun appDynamicLightColorScheme(): ColorScheme =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val context = LocalContext.current
        dynamicLightColorScheme(context)
    } else {
        // Use whatever default Google has to offer.
        lightColorScheme()
    }

/**
 * The window whose system bar icons follow the theme. Set it where Compose
 * is hosted by something other than an activity, for example by a keyboard;
 * otherwise the activity's window is used.
 */
val LocalSystemUiWindow: ProvidableCompositionLocal<Window?> = staticCompositionLocalOf { null }

@Composable
actual fun SystemUiThemeEffect() {
    val window = LocalSystemUiWindow.current
        ?: LocalActivity.current?.window
        ?: return
    val isDarkTheme = MaterialTheme.colorScheme.isDark
    DisposableEffect(window, isDarkTheme) {
        val controller = WindowCompat.getInsetsController(
            window,
            window.decorView,
        )
        controller.isAppearanceLightStatusBars = !isDarkTheme
        controller.isAppearanceLightNavigationBars = !isDarkTheme

        onDispose {
            // Do nothing
        }
    }
}
