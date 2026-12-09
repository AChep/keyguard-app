package com.artemchep.keyguard.feature.home.settings.component

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Pin
import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.PIN_CODE_MAX_LENGTH
import com.artemchep.keyguard.common.usecase.GetCheckPinPasswords
import com.artemchep.keyguard.common.usecase.PutCheckPinPasswords
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.feature.home.settings.KgSwitch
import com.artemchep.keyguard.feature.home.settings.LocalSettingPaneComponents
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.core.scope.Scope

fun settingCheckPinPasswordsProvider(
    koinScope: Scope,
) = settingCheckPinPasswordsProvider(
    getCheckPinPasswords = koinScope.get(),
    putCheckPinPasswords = koinScope.get(),
    windowCoroutineScope = koinScope.get(),
)

fun settingCheckPinPasswordsProvider(
    getCheckPinPasswords: GetCheckPinPasswords,
    putCheckPinPasswords: PutCheckPinPasswords,
    windowCoroutineScope: WindowCoroutineScope,
): SettingComponent = getCheckPinPasswords().map { checkPinPasswords ->
    val onCheckedChange = { shouldCheckPinPasswords: Boolean ->
        putCheckPinPasswords(shouldCheckPinPasswords)
            .launchIn(windowCoroutineScope)
        Unit
    }

    SettingIi {
        SettingCheckPinPasswords(
            checked = checkPinPasswords,
            onCheckedChange = onCheckedChange,
        )
    }
}

@Composable
private fun SettingCheckPinPasswords(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
) {
    LocalSettingPaneComponents.current.KgSwitch(
        icon = Icons.Outlined.Pin,
        title = stringResource(Res.string.pref_item_check_pin_passwords_title),
        text = pluralStringResource(
            Res.plurals.pref_item_check_pin_passwords_text,
            PIN_CODE_MAX_LENGTH,
            PIN_CODE_MAX_LENGTH,
        ),
        checked = checked,
        onCheckedChange = onCheckedChange,
    )
}
