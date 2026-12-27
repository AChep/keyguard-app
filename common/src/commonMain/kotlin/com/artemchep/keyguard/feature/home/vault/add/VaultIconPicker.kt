package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.model.icon.EntryImage
import com.artemchep.keyguard.core.store.bitwarden.KeePassIcon
import com.artemchep.keyguard.feature.entryicon.EntryIconPickerRoute
import com.artemchep.keyguard.feature.entryicon.EntryIconResult
import com.artemchep.keyguard.feature.filepicker.FilePickerIntent
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.registerRouteResultReceiver
import com.artemchep.keyguard.platform.icon.readIconPng
import com.artemchep.keyguard.provider.bitwarden.codec.transport.BitwardenIconImageCodec
import com.artemchep.keyguard.res.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource

internal suspend fun VaultPage.iconPicker(): Flow<AddState.IconPicker> {
    val catalog = entryImageCatalog(dependencies.iconVault, dependencies.getCiphers(), owner.map { it.accountId })
    val selectIcon: (KeePassIcon) -> Unit = { icon ->
        if (form.isCurrent(fields)) form.icon.value = EditorIcon(icon)
    }
    val selectImage: (EntryImage) -> Unit = { image ->
        if (form.isCurrent(fields)) form.icon.value = form.icon.value.copy(image = image)
    }
    val chooseImage = { chooseIconImage(selectImage) }
    return combine(form.icon, catalog) { selected, available ->
        val images = (listOfNotNull(selected.image?.takeIf { it.png != null }) + available).distinctBy { it.png }
        AddState.IconPicker(
            selected = selected.fallback,
            onOpen = {
                val picker = EntryIconPickerRoute(selected.fallback, selected.image, images)
                val route = registerRouteResultReceiver(picker) { result ->
                    when (result) {
                        EntryIconResult.ChooseImage -> chooseImage()
                        is EntryIconResult.Image -> selectImage(result.image)
                        is EntryIconResult.Predefined -> selectIcon(result.icon)
                    }
                }
                fields.navigate(NavigationIntent.NavigateToRoute(route))
            },
            onSelect = selectIcon,
            image = selected.image,
            images = images,
            onSelectImage = selectImage,
            onChooseImage = chooseImage,
        )
    }
}

private fun VaultPage.chooseIconImage(selectImage: (EntryImage) -> Unit) {
    if (!form.isCurrent(fields)) return
    filePickerEvents.emit(
        FilePickerIntent.OpenDocument(mimeTypes = FilePickerIntent.mimeTypesIcon) { info ->
            if (info == null || !form.isCurrent(fields)) return@OpenDocument
            if (!form.iconBusy.compareAndSet(false, true)) return@OpenDocument
            fields.screenScope.launch {
                val image = dependencies.fileService.readIconPng(info)?.let { EntryImage(png = it) }
                if (image != null) selectImage(image) else showIconError(Res.string.entry_icon_invalid_image)
            }.invokeOnCompletion { form.iconBusy.value = false }
        },
    )
}

internal fun VaultPage.canStoreIcon(request: CreateRequest): Boolean {
    val account = accounts.value.firstOrNull { it.id.id == request.ownership2?.accountId }
    if (account?.type == AccountType.BITWARDEN &&
        form.icon.value.image?.png != null &&
        request.fields.any { it.name == BitwardenIconImageCodec.NAME }
    ) {
        showIconError(Res.string.entry_icon_conflict)
        return false
    }
    return true
}

private fun VaultPage.showIconError(resource: StringResource) {
    fields.screenScope.launch {
        dependencies.showMessage.copy(ToastMessage(type = ToastMessage.Type.ERROR, title = fields.translate(resource)))
    }
}
