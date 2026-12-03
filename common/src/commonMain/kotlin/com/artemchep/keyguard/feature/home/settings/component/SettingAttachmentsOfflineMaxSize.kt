package com.artemchep.keyguard.feature.home.settings.component

import androidx.compose.material.icons.Icons
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.AttachmentsOfflineMaxSize
import com.artemchep.keyguard.common.usecase.GetAttachmentsOfflineAll
import com.artemchep.keyguard.common.usecase.GetAttachmentsOfflineMaxSize
import com.artemchep.keyguard.common.usecase.GetAttachmentsOfflineMaxSizeVariants
import com.artemchep.keyguard.common.usecase.PutAttachmentsOfflineMaxSize
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.feature.filepicker.humanReadableByteCountSI
import com.artemchep.keyguard.feature.home.settings.KgPicker
import com.artemchep.keyguard.feature.home.settings.LocalSettingPaneComponents
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.platform.util.hasWatch
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.icons.Stub
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import org.jetbrains.compose.resources.stringResource
import org.koin.core.scope.Scope

fun settingAttachmentsOfflineMaxSizeProvider(
    koinScope: Scope,
): SettingComponent {
    // The watch app can't keep attachments offline.
    if (CurrentPlatform.hasWatch()) {
        return flowOf(null)
    }
    return settingAttachmentsOfflineMaxSizeProvider(
        getAttachmentsOfflineAll = koinScope.get(),
        getAttachmentsOfflineMaxSize = koinScope.get(),
        getAttachmentsOfflineMaxSizeVariants = koinScope.get(),
        putAttachmentsOfflineMaxSize = koinScope.get(),
        windowCoroutineScope = koinScope.get(),
        context = koinScope.get(),
    )
}

fun settingAttachmentsOfflineMaxSizeProvider(
    getAttachmentsOfflineAll: GetAttachmentsOfflineAll,
    getAttachmentsOfflineMaxSize: GetAttachmentsOfflineMaxSize,
    getAttachmentsOfflineMaxSizeVariants: GetAttachmentsOfflineMaxSizeVariants,
    putAttachmentsOfflineMaxSize: PutAttachmentsOfflineMaxSize,
    windowCoroutineScope: WindowCoroutineScope,
    context: LeContext,
): SettingComponent = getAttachmentsOfflineAll()
    .flatMapLatest { attachmentsOfflineAll ->
        if (attachmentsOfflineAll) {
            createSettingComponentFlow(
                getAttachmentsOfflineMaxSize = getAttachmentsOfflineMaxSize,
                getAttachmentsOfflineMaxSizeVariants = getAttachmentsOfflineMaxSizeVariants,
                putAttachmentsOfflineMaxSize = putAttachmentsOfflineMaxSize,
                windowCoroutineScope = windowCoroutineScope,
                context = context,
            )
        } else {
            // The limit only applies while the switch is on.
            flowOf(null)
        }
    }

private fun createSettingComponentFlow(
    getAttachmentsOfflineMaxSize: GetAttachmentsOfflineMaxSize,
    getAttachmentsOfflineMaxSizeVariants: GetAttachmentsOfflineMaxSizeVariants,
    putAttachmentsOfflineMaxSize: PutAttachmentsOfflineMaxSize,
    windowCoroutineScope: WindowCoroutineScope,
    context: LeContext,
): SettingComponent = combine(
    getAttachmentsOfflineMaxSize(),
    getAttachmentsOfflineMaxSizeVariants(),
) { maxSize, variants ->
    val text = formatAttachmentsOfflineMaxSize(maxSize, context)
    val dropdown = variants.map { bytes ->
        val actionTitle = formatAttachmentsOfflineMaxSize(bytes, context)
        FlatItemAction(
            id = "settings.attachmentsOfflineMaxSize.$bytes",
            title = TextHolder.Value(actionTitle),
            selected = bytes == maxSize,
            onClick = {
                putAttachmentsOfflineMaxSize(bytes)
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
                "size",
                "maximum",
                "limit",
            ),
        ),
    ) {
        LocalSettingPaneComponents.current.KgPicker(
            icon = Icons.Stub,
            title = stringResource(Res.string.pref_item_attachments_offline_max_size_title),
            text = text,
            dropdown = dropdown,
        )
    }
}

/**
 * Formats the size limit of offline attachments:
 * "No limit" for [AttachmentsOfflineMaxSize.NO_LIMIT], the size in SI units otherwise.
 */
suspend fun formatAttachmentsOfflineMaxSize(
    bytes: Long,
    context: LeContext,
): String = if (bytes == AttachmentsOfflineMaxSize.NO_LIMIT) {
    textResource(Res.string.pref_item_attachments_offline_max_size_no_limit_text, context)
} else {
    humanReadableByteCountSI(bytes)
}
