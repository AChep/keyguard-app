package com.artemchep.keyguard.feature.auth.nativeaccount.icon

import com.artemchep.keyguard.common.model.icon.AccountIcons
import com.artemchep.keyguard.feature.filepicker.FilePickerIntent
import kotlinx.coroutines.flow.Flow

internal enum class IconAudience { Personal, Shared }

internal class NativeIconState(
    val icons: AccountIcons,
    /** This person owns the shared vault. False in a private vault, which has no shared icon. */
    val owner: Boolean,
    val pending: IconAudience?,
    val busy: Boolean,
    val picker: Flow<FilePickerIntent<*>>,
    val choose: (IconAudience) -> Unit,
    val remove: (IconAudience) -> Unit,
    val save: (() -> Unit)?,
    val cancel: () -> Unit,
)
