package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.DropdownMenuItemFlat
import com.artemchep.keyguard.ui.KeyguardDropdownMenu
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

/**
 * Adds a vault to another device. Where there are linked devices, [onClick] opens the screen that
 * invites one of them or pairs with a code. Without any only the code is left, so a popup of the
 * [actions] asks right away which of the two devices shows it.
 */
@Immutable
data class NativeAddDevice(
    val onClick: (() -> Unit)? = null,
    val actions: ImmutableList<ContextItem> = persistentListOf(),
)

/** How to add the vault [accountId] to another device; nothing opens while [isBusy]. */
internal fun RememberStateFlowScope.nativeAddDevice(
    accountId: String,
    hasLinkedDevices: Boolean,
    isBusy: () -> Boolean = { false },
): NativeAddDevice = if (hasLinkedDevices) {
    NativeAddDevice(
        onClick = {
            if (!isBusy()) navigate(NavigationIntent.NavigateToRoute(LinkedVaultRoute(accountId)))
        },
    )
} else {
    NativeAddDevice(actions = pairingCodeActions(accountId, isBusy))
}

/** A [button] whose click runs [onClick] if there is one, else opens a popup of the [actions]. */
@Composable
internal fun NativeActionMenu(
    onClick: (() -> Unit)?,
    actions: List<ContextItem>,
    modifier: Modifier = Modifier,
    button: @Composable (onClick: () -> Unit) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        button {
            if (onClick != null) onClick() else expanded = true
        }
        KeyguardDropdownMenu(
            expanded = expanded && onClick == null && actions.isNotEmpty(),
            onDismissRequest = {
                expanded = false
            },
        ) {
            actions.forEach { action ->
                DropdownMenuItemFlat(
                    action = action,
                )
            }
        }
    }
}
