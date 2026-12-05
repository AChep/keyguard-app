package com.artemchep.keyguard.feature.home.settings.component

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DownloadForOffline
import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.usecase.GetAttachmentsOfflineAll
import com.artemchep.keyguard.common.usecase.PutAttachmentsOfflineAll
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.feature.home.settings.KgSwitch
import com.artemchep.keyguard.feature.home.settings.LocalSettingPaneComponents
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.util.hasWatch
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.stringResource
import org.koin.core.scope.Scope

fun settingAttachmentsOfflineAllProvider(
    koinScope: Scope,
): SettingComponent {
    // The watch app can't keep attachments offline.
    if (CurrentPlatform.hasWatch()) {
        return flowOf(null)
    }
    return settingAttachmentsOfflineAllProvider(
        getAttachmentsOfflineAll = koinScope.get(),
        putAttachmentsOfflineAll = koinScope.get(),
        windowCoroutineScope = koinScope.get(),
    )
}

fun settingAttachmentsOfflineAllProvider(
    getAttachmentsOfflineAll: GetAttachmentsOfflineAll,
    putAttachmentsOfflineAll: PutAttachmentsOfflineAll,
    windowCoroutineScope: WindowCoroutineScope,
): SettingComponent = getAttachmentsOfflineAll().map { attachmentsOfflineAll ->
    val onCheckedChange = { shouldKeepOffline: Boolean ->
        putAttachmentsOfflineAll(shouldKeepOffline)
            .launchIn(windowCoroutineScope)
        Unit
    }

    SettingIi(
        search = SettingIi.Search(
            group = "about",
            tokens = listOf(
                "attachment",
                "attachments",
                "offline",
                "download",
                "files",
            ),
        ),
    ) {
        SettingAttachmentsOfflineAll(
            checked = attachmentsOfflineAll,
            onCheckedChange = onCheckedChange,
        )
    }
}

/**
 * The [setting] while the switch that keeps every attachment offline is
 * on, nothing while it is off: the setting only applies to its copies.
 */
fun whileAttachmentsOfflineAll(
    getAttachmentsOfflineAll: GetAttachmentsOfflineAll,
    setting: () -> SettingComponent,
): SettingComponent = getAttachmentsOfflineAll()
    .flatMapLatest { attachmentsOfflineAll ->
        if (attachmentsOfflineAll) setting() else flowOf(null)
    }

@Composable
private fun SettingAttachmentsOfflineAll(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
) {
    LocalSettingPaneComponents.current.KgSwitch(
        icon = Icons.Outlined.DownloadForOffline,
        title = stringResource(Res.string.pref_item_attachments_offline_all_title),
        checked = checked,
        onCheckedChange = onCheckedChange,
    )
}
