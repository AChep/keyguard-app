package com.artemchep.keyguard.feature.auth.keepass.access

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.feature.filepicker.FilePickerEffect
import com.artemchep.keyguard.feature.navigation.DialogRoute

internal data class KeePassAccessRoute(val accountId: AccountId) : DialogRoute {
    @Composable
    override fun Content() {
        val state = produceKeePassAccessState(accountId) ?: return
        FilePickerEffect(state.filePickerIntents)
        KeePassAccessScreen(state)
    }
}
