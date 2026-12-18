package com.artemchep.keyguard.apple.add

import com.artemchep.keyguard.core.store.bitwarden.KeePassIcon
import com.artemchep.keyguard.feature.home.vault.add.AddState
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.entry_icon_choose
import com.artemchep.keyguard.res.entry_icon_choose_image
import com.artemchep.keyguard.res.entry_icon_image
import com.artemchep.keyguard.res.entry_icon_images
import com.artemchep.keyguard.ui.icons.EntryIconCategory
import com.artemchep.keyguard.ui.icons.presentation

/** Localize once per cipher editor, independently of text field updates. */
internal suspend fun createAddIconCatalog(context: LeContext): AddIconCatalog {
    val options = KeePassIcon.entries.associateWith { icon ->
        val artwork = icon.presentation()
        AddIconOptionSnapshot("icon:${icon.name}", textResource(artwork.label, context), artwork.symbol)
    }
    val groups = EntryIconCategory.entries.map { category ->
        AddIconGroupSnapshot(
            id = category.name,
            title = textResource(category.label, context),
            icons = category.icons.map(options::getValue),
        )
    }
    return AddIconCatalog(
        context,
        textResource(Res.string.entry_icon_choose, context),
        options,
        groups,
        textResource(Res.string.entry_icon_images, context),
        AddIconOptionSnapshot("icon:file", textResource(Res.string.entry_icon_choose_image, context), "photo"),
    )
}

internal class AddIconCatalog(
    private val context: LeContext,
    private val title: String,
    private val options: Map<KeePassIcon, AddIconOptionSnapshot>,
    private val groups: List<AddIconGroupSnapshot>,
    private val imagesTitle: String,
    private val chooseImage: AddIconOptionSnapshot,
) {
    // Labels depend only on the position, even when the user switches accounts.
    private val imageLabels = mutableListOf<String>()

    suspend fun snapshot(
        picker: AddState.IconPicker,
        handlers: MutableMap<String, () -> Unit>,
    ): AddIconPickerSnapshot {
        options.forEach { (icon, option) ->
            handlers[option.id] = { picker.onSelect(icon) }
        }
        handlers[chooseImage.id] = picker.onChooseImage
        val images = picker.images.mapIndexed { index, image ->
            val id = "icon:image:$index"
            handlers[id] = { picker.onSelectImage(image) }
            val label = imageLabels.getOrNull(index)
                ?: textResource(Res.string.entry_icon_image, context, index + 1).also(imageLabels::add)
            AddIconOptionSnapshot(id, label, "photo", image.png)
        }
        val selected = images.getOrNull(picker.images.indexOf(picker.image))
        return AddIconPickerSnapshot(
            title = title,
            selected = selected ?: options.getValue(picker.selected),
            chooseImage = chooseImage,
            automatic = options.getValue(KeePassIcon.Key),
            groups = if (images.isEmpty()) groups else listOf(
                AddIconGroupSnapshot("images", imagesTitle, images),
            ) + groups,
        )
    }
}
