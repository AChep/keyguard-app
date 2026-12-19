package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.feature.editor.model.EditorItem
import kotlinx.coroutines.flow.Flow

data class SshKeySection(
    val capture: () -> CreateRequest.SshKey,
    val items: List<EditorItem>,
)

internal data class GpgKeySection(
    val capture: () -> CreateRequest.GpgKey?,
    val saveEnabled: Flow<Boolean>,
    val items: List<EditorItem>,
)
