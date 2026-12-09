package com.artemchep.keyguard.feature.home.settings.component

import android.content.Context
import android.view.inputmethod.InputMethodManager
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.getSystemService
import com.artemchep.keyguard.android.util.appResumeEvents
import com.artemchep.keyguard.android.util.launchInputMethodSettingsOrThrow
import com.artemchep.keyguard.feature.home.settings.KgAction
import com.artemchep.keyguard.feature.home.settings.LocalSettingPaneComponents
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.platform.hasAutofillKeyboard
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.icons.ChevronIcon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import org.jetbrains.compose.resources.stringResource
import org.koin.core.scope.Scope

actual fun settingAutofillKeyboardProvider(
    koinScope: Scope,
): SettingComponent = settingAutofillKeyboardProvider(
    appContext = koinScope.get(),
)

fun settingAutofillKeyboardProvider(
    appContext: LeContext,
): SettingComponent = run {
    if (!CurrentPlatform.hasAutofillKeyboard()) {
        return@run flowOf(null)
    }

    flowOfAutofillKeyboardEnabled(appContext.context)
        .map { enabled ->
            // The app has no keyboard to
            // turn on, for example on Wear OS.
            enabled ?: return@map null

            SettingIi(
                search = SettingIi.Search(
                    group = "autofill",
                    tokens = listOf(
                        "autofill",
                        "keyboard",
                        "input",
                        "ime",
                    ),
                ),
            ) {
                SettingAutofillKeyboard(
                    enabled = enabled,
                )
            }
        }
}

/**
 * Whether Keyguard's keyboard is turned on in the system keyboard list, or
 * `null` if the app has no keyboard. Refreshed whenever the app resumes, for
 * example after the user returns from the system settings.
 */
private fun flowOfAutofillKeyboardEnabled(
    context: Context,
): Flow<Boolean?> = appResumeEvents()
    .onStart { emit(Unit) }
    .map { isAutofillKeyboardEnabled(context) }
    .distinctUntilChanged()
    .flowOn(Dispatchers.IO)

private fun isAutofillKeyboardEnabled(
    context: Context,
): Boolean? {
    val imm = context.getSystemService<InputMethodManager>()
        ?: return null
    // The keyboard is the only input method of the app.
    val packageName = context.packageName
    val installed = imm.inputMethodList
        .any { it.packageName == packageName }
    return if (installed) {
        imm.enabledInputMethodList
            .any { it.packageName == packageName }
    } else {
        null
    }
}

@Composable
private fun SettingAutofillKeyboard(
    enabled: Boolean,
) {
    val context by rememberUpdatedState(LocalContext.current)
    LocalSettingPaneComponents.current.KgAction(
        icon = Icons.Outlined.Keyboard,
        title = stringResource(Res.string.pref_item_autofill_keyboard_title),
        text = stringResource(
            if (enabled) {
                Res.string.pref_item_autofill_keyboard_on_text
            } else {
                Res.string.pref_item_autofill_keyboard_off_text
            },
        ),
        trailing = {
            ChevronIcon()
        },
        onClick = {
            runCatching {
                context.launchInputMethodSettingsOrThrow()
            }
        },
    )
}
