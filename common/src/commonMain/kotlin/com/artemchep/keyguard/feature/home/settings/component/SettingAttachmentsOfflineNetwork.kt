package com.artemchep.keyguard.feature.home.settings.component

import androidx.compose.material.icons.Icons
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.AttachmentsOfflineNetwork
import com.artemchep.keyguard.common.usecase.GetAttachmentsOfflineAll
import com.artemchep.keyguard.common.usecase.GetAttachmentsOfflineNetwork
import com.artemchep.keyguard.common.usecase.PutAttachmentsOfflineNetwork
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.feature.home.settings.KgPicker
import com.artemchep.keyguard.feature.home.settings.LocalSettingPaneComponents
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.util.hasWatch
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.icons.Stub
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.core.scope.Scope

fun settingAttachmentsOfflineNetworkProvider(
    koinScope: Scope,
): SettingComponent {
    // The watch app can't keep attachments offline.
    if (CurrentPlatform.hasWatch()) {
        return flowOf(null)
    }
    return settingAttachmentsOfflineNetworkProvider(
        getAttachmentsOfflineAll = koinScope.get(),
        getAttachmentsOfflineNetwork = koinScope.get(),
        putAttachmentsOfflineNetwork = koinScope.get(),
        windowCoroutineScope = koinScope.get(),
    )
}

fun settingAttachmentsOfflineNetworkProvider(
    getAttachmentsOfflineAll: GetAttachmentsOfflineAll,
    getAttachmentsOfflineNetwork: GetAttachmentsOfflineNetwork,
    putAttachmentsOfflineNetwork: PutAttachmentsOfflineNetwork,
    windowCoroutineScope: WindowCoroutineScope,
): SettingComponent = whileAttachmentsOfflineAll(getAttachmentsOfflineAll) {
    createSettingComponentFlow(
        getAttachmentsOfflineNetwork = getAttachmentsOfflineNetwork,
        putAttachmentsOfflineNetwork = putAttachmentsOfflineNetwork,
        windowCoroutineScope = windowCoroutineScope,
    )
}

private fun createSettingComponentFlow(
    getAttachmentsOfflineNetwork: GetAttachmentsOfflineNetwork,
    putAttachmentsOfflineNetwork: PutAttachmentsOfflineNetwork,
    windowCoroutineScope: WindowCoroutineScope,
): SettingComponent = getAttachmentsOfflineNetwork().map { network ->
    val dropdown = AttachmentsOfflineNetwork.entries.map { entry ->
        FlatItemAction(
            id = "settings.attachmentsOfflineNetwork.${entry.code}",
            title = TextHolder.Res(entry.titleRes()),
            selected = entry == network,
            onClick = {
                putAttachmentsOfflineNetwork(entry)
                    .launchIn(windowCoroutineScope)
            },
        )
    }

    SettingIi(
        search = SettingIi.Search(
            group = "about",
            tokens = listOf(
                "attachment",
                "attachments",
                "offline",
                "network",
                "metered",
                "unmetered",
                "wifi",
                "mobile data",
                "cellular",
            ),
        ),
    ) {
        LocalSettingPaneComponents.current.KgPicker(
            icon = Icons.Stub,
            title = stringResource(Res.string.pref_item_attachments_offline_network_title),
            text = stringResource(network.titleRes()),
            dropdown = dropdown,
        )
    }
}

/** The title of the networks that the offline copies of all attachments download over. */
fun AttachmentsOfflineNetwork.titleRes(): StringResource = when (this) {
    AttachmentsOfflineNetwork.ANY -> Res.string.pref_item_attachments_offline_network_any_text
    AttachmentsOfflineNetwork.UNMETERED -> Res.string.pref_item_attachments_offline_network_unmetered_text
}
