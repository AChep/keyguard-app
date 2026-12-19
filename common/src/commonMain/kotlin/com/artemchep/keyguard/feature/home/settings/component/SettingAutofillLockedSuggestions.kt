package com.artemchep.keyguard.feature.home.settings.component

import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.service.autofill.AutofillIndexRepository
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.feature.home.settings.KgSwitch
import com.artemchep.keyguard.feature.home.settings.LocalSettingPaneComponents
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.pref_item_autofill_locked_suggestions_text
import com.artemchep.keyguard.res.pref_item_autofill_locked_suggestions_title
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.stringResource
import org.koin.core.scope.Scope

fun settingAutofillLockedSuggestionsProvider(koinScope: Scope): SettingComponent {
    val platform = CurrentPlatform
    if (platform !is Platform.Mobile.Android || platform.isWatch) return flowOf(null)

    val index = koinScope.get<AutofillIndexRepository>()
    val scope = koinScope.get<WindowCoroutineScope>()
    return index.enabled.map { enabled ->
        SettingIi(
            search = SettingIi.Search(
                group = "autofill",
                tokens = listOf("autofill", "suggestions", "locked", "logins"),
            ),
        ) {
            LocalSettingPaneComponents.current.KgSwitch(
                title = stringResource(Res.string.pref_item_autofill_locked_suggestions_title),
                text = stringResource(Res.string.pref_item_autofill_locked_suggestions_text),
                checked = enabled,
                onCheckedChange = { index.setEnabled(it).launchIn(scope) },
            )
        }
    }
}
