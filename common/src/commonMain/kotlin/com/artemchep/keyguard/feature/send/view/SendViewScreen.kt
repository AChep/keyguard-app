package com.artemchep.keyguard.feature.send.view

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.detail.ItemDetailScaffold
import com.artemchep.keyguard.feature.home.vault.screen.toVaultViewHeaderState
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.DefaultFab
import com.artemchep.keyguard.ui.FabState
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.OptionsButton
import com.artemchep.keyguard.ui.SmallFab
import com.artemchep.keyguard.ui.icons.IconBox
import com.artemchep.keyguard.ui.icons.OfflineIcon
import com.artemchep.keyguard.ui.theme.combineAlpha
import org.jetbrains.compose.resources.stringResource

@Composable
fun SendViewScreen(
    sendId: String,
    accountId: String,
) {
    val state = sendViewScreenState(
        contentColor = LocalContentColor.current,
        disabledContentColor = LocalContentColor.current
            .combineAlpha(MediumEmphasisAlpha),
        sendId = sendId,
        accountId = accountId,
    )
    SendViewScreenContent(state)
}

@Composable
internal fun SendViewScreenContent(state: SendViewState) {
    val content = state.content as? SendViewState.Content.Cipher
    ItemDetailScaffold(
        header = state.toVaultViewHeaderState(),
        rows = content?.items,
        version = content?.version,
        focusFirstField = true,
        animateRows = true,
        useLocalAccent = true,
        actions = { edit, options ->
            SendViewTitleActions(state, editModifier = edit, optionsModifier = options)
        },
        floatingAction = content?.onCopy?.let { FabState(it, null) },
        floatingActionButton = {
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                SmallFab(
                    onClick = content?.onShare,
                    icon = { IconBox(main = Icons.Outlined.Share) },
                )
                DefaultFab(
                    icon = { IconBox(main = Icons.Outlined.ContentCopy) },
                    text = { Text(stringResource(Res.string.copy_send)) },
                )
            }
        },
    )
}

@Composable
private fun RowScope.SendViewTitleActions(
    state: SendViewState,
    editModifier: Modifier,
    optionsModifier: Modifier,
) {
    if (state.content is SendViewState.Content.Cipher) {
        val synced = state.content.synced
        AnimatedVisibility(
            modifier = Modifier
                .alpha(LocalContentColor.current.alpha),
            visible = !synced,
        ) {
            OfflineIcon(
                modifier = Modifier
                    .minimumInteractiveComponentSize(),
            )
        }
        // A send that can not be changed at all has no edit button.
        val onEdit = state.content.onEdit
        if (onEdit != null) {
            IconButton(
                modifier = editModifier,
                onClick = onEdit,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Edit,
                    contentDescription = stringResource(Res.string.edit),
                )
            }
        }
        OptionsButton(
            modifier = optionsModifier,
            actions = state.content.actions,
        )
    }
}
