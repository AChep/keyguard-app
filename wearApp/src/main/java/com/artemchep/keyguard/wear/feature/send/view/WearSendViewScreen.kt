package com.artemchep.keyguard.wear.feature.send.view

import androidx.compose.runtime.Composable
import androidx.wear.compose.material3.LocalContentColor
import com.artemchep.keyguard.feature.home.vault.screen.toVaultViewHeaderState
import com.artemchep.keyguard.feature.send.view.SendViewState
import com.artemchep.keyguard.feature.send.view.sendViewScreenState
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.OptionallyKeepScreenOnEffect
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.wear.feature.detail.WearItemDetailScaffold

@Composable
fun WearSendViewScreen(
    sendId: String,
    accountId: String,
) {
    OptionallyKeepScreenOnEffect()

    val state = sendViewScreenState(
        contentColor = LocalContentColor.current,
        disabledContentColor = LocalContentColor.current
            .combineAlpha(MediumEmphasisAlpha),
        sendId = sendId,
        accountId = accountId,
    )
    val content = state.content as? SendViewState.Content.Cipher
    WearItemDetailScaffold(
        header = state.toVaultViewHeaderState(),
        rows = content?.items,
        version = content?.version,
    )
}
