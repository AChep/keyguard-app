package com.artemchep.keyguard.feature.home.settings.component

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LockOpen
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.AutoUnlockMethod
import com.artemchep.keyguard.common.model.UnlockAvailability
import com.artemchep.keyguard.common.service.settings.SettingsReadWriteRepository
import com.artemchep.keyguard.common.usecase.GetUnlockAvailability
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.feature.home.settings.KgPicker
import com.artemchep.keyguard.feature.home.settings.KgSwitch
import com.artemchep.keyguard.feature.home.settings.LocalSettingPaneComponents
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.FlatItemAction
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.stringResource
import org.koin.core.scope.Scope

data class AutoUnlockOption(val method: AutoUnlockMethod, val title: String, val selected: Boolean)

suspend fun UnlockAvailability.autoUnlockOptions(context: LeContext): List<AutoUnlockOption> {
    if (methods.available.isEmpty()) return emptyList()
    return (listOf(AutoUnlockMethod.None) + methods.available).map { method ->
        val title = when (method) {
            AutoUnlockMethod.None -> Res.string.none
            AutoUnlockMethod.Biometric -> Res.string.pref_item_biometric_unlock_title
            AutoUnlockMethod.YubiKey -> Res.string.pref_item_yubikey_unlock_title
            AutoUnlockMethod.Fido2 -> Res.string.fido2_unlock_title
        }
        AutoUnlockOption(method, textResource(title, context), method == selected)
    }
}

private val desktop = listOf(Platform.Desktop::class)

fun settingAutoUnlockMethodProvider(koinScope: Scope): SettingComponent = platformSettingProvider(desktop) {
    val settings = koinScope.get<SettingsReadWriteRepository>()
    val scope = koinScope.get<WindowCoroutineScope>()
    val context = koinScope.get<LeContext>()
    val availability = koinScope.get<GetUnlockAvailability>()
    availability().map { it.autoUnlockOptions(context) }.distinctUntilChanged().map { options ->
        if (options.isEmpty()) return@map null
        val dropdown = options.map { option ->
            FlatItemAction(
                id = "settings.autoUnlockMethod.${option.method.key}",
                title = TextHolder.Value(option.title),
                selected = option.selected,
                onClick = { settings.setAutoUnlockMethod(option.method).launchIn(scope) },
            )
        }
        SettingIi(
            platformClasses = desktop,
            search = SettingIi.Search(
                group = "security",
                tokens = listOf("automatic", "prompt", "unlock", "yubikey", "fido2", "biometric"),
            ),
        ) {
            LocalSettingPaneComponents.current.KgPicker(
                icon = Icons.Outlined.LockOpen,
                title = stringResource(Res.string.pref_item_auto_unlock_method_title),
                text = options.single { it.selected }.title,
                dropdown = dropdown,
            )
        }
    }
}

fun settingAutoUnlockFallbackProvider(koinScope: Scope): SettingComponent = platformSettingProvider(desktop) {
    val settings = koinScope.get<SettingsReadWriteRepository>()
    val scope = koinScope.get<WindowCoroutineScope>()
    val availability = koinScope.get<GetUnlockAvailability>()
    availability().map { it.biometricFallback }.distinctUntilChanged().map { enabled ->
        enabled ?: return@map null
        SettingIi(
            platformClasses = desktop,
            search = SettingIi.Search(
                group = "security",
                tokens = listOf("fallback", "biometric", "unlock", "yubikey", "fido2"),
            ),
        ) {
            LocalSettingPaneComponents.current.KgSwitch(
                title = stringResource(Res.string.pref_item_auto_unlock_fallback_title),
                text = stringResource(Res.string.pref_item_auto_unlock_fallback_text),
                checked = enabled,
                onCheckedChange = { settings.setAutoUnlockBiometricFallback(it).launchIn(scope) },
            )
        }
    }
}
