package com.artemchep.keyguard.feature.entryicon

import com.artemchep.keyguard.common.model.icon.EntryImage
import com.artemchep.keyguard.core.store.bitwarden.KeePassIcon

internal data class EntryIconPickerState(
    val selected: KeePassIcon,
    val onSelect: (KeePassIcon) -> Unit,
    val onDismiss: () -> Unit,
    val image: EntryImage? = null,
    val images: List<EntryImage> = emptyList(),
    val onSelectImage: (EntryImage) -> Unit = {},
    val onChooseImage: () -> Unit = {},
)
