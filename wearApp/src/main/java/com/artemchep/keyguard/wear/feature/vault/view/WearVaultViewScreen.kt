package com.artemchep.keyguard.wear.feature.vault.view

import androidx.compose.runtime.Composable
import androidx.wear.compose.material3.LocalContentColor
import com.artemchep.keyguard.LocalAppMode
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewState
import com.artemchep.keyguard.feature.home.vault.screen.toVaultViewHeaderState
import com.artemchep.keyguard.feature.home.vault.screen.vaultViewScreenState
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.OptionallyKeepScreenOnEffect
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.wear.feature.detail.WearItemDetailScaffold

@Composable
fun WearVaultViewScreen(
    itemId: String,
    accountId: String,
) {
    OptionallyKeepScreenOnEffect()

    val state = vaultViewScreenState(
        mode = LocalAppMode.current,
        contentColor = LocalContentColor.current,
        disabledContentColor = LocalContentColor.current
            .combineAlpha(MediumEmphasisAlpha),
        itemId = itemId,
        accountId = accountId,
    )
    val content = state.content as? VaultViewState.Content.Cipher
    WearItemDetailScaffold(
        header = state.toVaultViewHeaderState(),
        rows = content?.items,
        version = content?.version,
    )
}
