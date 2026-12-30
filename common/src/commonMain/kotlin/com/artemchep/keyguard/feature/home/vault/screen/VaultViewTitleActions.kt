package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.runtime.remember
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.qr.ScanQrRouteFactory
import com.artemchep.keyguard.feature.sharing.ShareProfile
import com.artemchep.keyguard.platform.util.isRelease
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.FlatItemAction
import org.koin.compose.currentKoinScope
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewState.Content.Cipher
import com.artemchep.keyguard.ui.DisabledEmphasisAlpha
import com.artemchep.keyguard.ui.OptionsButton
import com.artemchep.keyguard.ui.button.FavouriteToggleButton
import com.artemchep.keyguard.ui.icons.OfflineIcon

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
    val elevated = state.locked.collectAsState()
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
            contentDescription = null,
        )
    }
    val koin = currentKoinScope()
    val controller = LocalNavigationController.current
    val scanner = remember(koin) { if (!isRelease) koin.getOrNull<ScanQrRouteFactory>() else null }
    val share = scanner?.takeUnless { state.data.deleted || state.data.archived }?.let {
        FlatItemAction(
            id = "vaultView.shareWeb",
            title = Res.string.item_share_title.wrap(),
            leading = { Icon(Icons.AutoMirrored.Outlined.Send, null) },
            onClick = {
                controller.queue(NavigationIntent.NavigateToRoute(VaultShareRoute(it, ShareProfile.Web, state.data.id)))
            },
        )
    }
    OptionsButton(
        actions = listOfNotNull(share) + state.actions,
        modifier = optionsModifier,
    )
}
