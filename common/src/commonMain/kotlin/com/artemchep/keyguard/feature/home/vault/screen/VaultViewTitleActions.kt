package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewState.Content.Cipher
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.qr.ScanQrRouteFactory
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.DisabledEmphasisAlpha
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.OptionsButton
import com.artemchep.keyguard.ui.button.FavouriteToggleButton
import com.artemchep.keyguard.ui.icons.OfflineIcon
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.currentKoinScope

/**
 * The toolbar actions of the item. The [editModifier] goes on
 * the Edit button, the [optionsModifier] on the options button.
 */
@Composable
internal fun RowScope.VaultViewCipherTitleActions(
    state: Cipher,
    editModifier: Modifier = Modifier,
    optionsModifier: Modifier = Modifier,
) {
    val elevated = state.elevatedAccessGranted.collectAsState()
    AnimatedVisibility(
        modifier = Modifier
            .alpha(LocalContentColor.current.alpha),
        visible = !elevated.value,
    ) {
        Icon(
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .alpha(DisabledEmphasisAlpha),
            imageVector = Icons.Outlined.Lock,
            contentDescription = null,
        )
    }
    val synced = state.synced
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
    FavouriteToggleButton(
        favorite = state.data.favorite,
        onChange = state.onFavourite,
    )
    IconButton(
        modifier = editModifier,
        onClick = {
            state.onEdit?.invoke()
        },
        enabled = state.onEdit != null,
    ) {
        Icon(
            imageVector = Icons.Outlined.Edit,
            contentDescription = stringResource(Res.string.edit),
        )
    }
    val koin = currentKoinScope()
    val scanner = remember(koin) { koin.getOrNull<ScanQrRouteFactory>() }
    val onShareWeb = state.onShareWeb
    val share = if (scanner != null && onShareWeb != null) {
        FlatItemAction(
            id = "vaultView.shareWeb",
            title = Res.string.item_share_title.wrap(),
            leading = { Icon(Icons.AutoMirrored.Outlined.Send, null) },
            onClick = { onShareWeb(scanner) },
        )
    } else {
        null
    }
    OptionsButton(
        actions = listOfNotNull(share) + state.actions,
        modifier = optionsModifier,
    )
}
