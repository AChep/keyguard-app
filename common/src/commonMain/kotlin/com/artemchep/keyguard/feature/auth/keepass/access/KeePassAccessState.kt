package com.artemchep.keyguard.feature.auth.keepass.access

import com.artemchep.keyguard.feature.filepicker.FilePickerIntent
import kotlinx.coroutines.flow.Flow

internal data class KeePassAccessState(
    val name: String,
    val busy: Boolean,
    val error: String?,
    val filePickerIntents: Flow<FilePickerIntent<*>>,
    val onFile: () -> Unit,
    val onFolder: (() -> Unit)?,
    val onDismiss: () -> Unit,
)
