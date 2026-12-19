package com.artemchep.keyguard.feature.home.settings.component

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.usecase.GetAutofillKeyboardSwitchBack
import com.artemchep.keyguard.common.usecase.PutAutofillKeyboardSwitchBack
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.feature.home.settings.KgSwitch
import com.artemchep.keyguard.feature.home.settings.LocalSettingPaneComponents
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.hasAutofillKeyboard
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.stringResource
import org.koin.core.scope.Scope

fun settingAutofillKeyboardSwitchBackProvider(
    koinScope: Scope,
) = settingAutofillKeyboardSwitchBackProvider(
    getAutofillKeyboardSwitchBack = koinScope.get(),
    putAutofillKeyboardSwitchBack = koinScope.get(),
    windowCoroutineScope = koinScope.get(),
)

fun settingAutofillKeyboardSwitchBackProvider(
    getAutofillKeyboardSwitchBack: GetAutofillKeyboardSwitchBack,
    putAutofillKeyboardSwitchBack: PutAutofillKeyboardSwitchBack,
    windowCoroutineScope: WindowCoroutineScope,
): SettingComponent = getAutofillKeyboardSwitchBack().map { checked ->
    // The keyboard is an Android
    // input method.
    if (!CurrentPlatform.hasAutofillKeyboard()) {
        return@map null
    }

    val onCheckedChange = { shouldBeChecked: Boolean ->
        putAutofillKeyboardSwitchBack(shouldBeChecked)
            .launchIn(windowCoroutineScope)
        Unit
    }

    SettingIi(
        search = SettingIi.Search(
            group = "autofill",
            tokens = listOf(
                "autofill",
                "keyboard",
                "switch",
                "password",
            ),
        ),
    ) {
        SettingAutofillKeyboardSwitchBack(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}

@Composable
private fun SettingAutofillKeyboardSwitchBack(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
) {
    LocalSettingPaneComponents.current.KgSwitch(
        icon = null,
        title = stringResource(Res.string.pref_item_autofill_keyboard_switch_back_title),
        text = stringResource(Res.string.pref_item_autofill_keyboard_switch_back_text),
        checked = checked,
        onCheckedChange = onCheckedChange,
    )
}
