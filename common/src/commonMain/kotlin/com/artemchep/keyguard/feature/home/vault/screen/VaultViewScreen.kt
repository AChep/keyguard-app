@file:OptIn(ExperimentalMaterial3Api::class)

package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.artemchep.keyguard.LocalAppMode
import com.artemchep.keyguard.feature.detail.ItemDetailScaffold
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.ui.DefaultFab
import com.artemchep.keyguard.ui.FabState
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.OptionallyKeepScreenOnEffect
import com.artemchep.keyguard.ui.theme.combineAlpha

@Composable
fun VaultViewScreen(
    itemId: String,
    accountId: String,
    focusFirstField: Boolean = false,
    expectedCollectionId: String? = null,
) {
    OptionallyKeepScreenOnEffect()

    val state = vaultViewScreenState(
        mode = LocalAppMode.current,
        contentColor = LocalContentColor.current,
        disabledContentColor = LocalContentColor.current
            .combineAlpha(MediumEmphasisAlpha),
        itemId = itemId,
        accountId = accountId,
        expectedCollectionId = expectedCollectionId,
    )
    VaultViewScreenContent(
        state = state,
        focusFirstField = focusFirstField,
    )
}

/**
 * The item of the [state]. Arrow keys move between its fields, and Up
 * from the top field enters the toolbar. In keyboard input mode the
 * item focuses the field or the toolbar button its entry focused last,
 * such as when a screen opened on top of it closes. With nothing focused
 * yet, [focusFirstField] focuses its first field once the field shows.
 *
 * The scroll position and the toolbar state are kept while the entry
 * of the item is alive. A new entry starts at the top.
 */
@Composable
fun VaultViewScreenContent(
    state: VaultViewState,
    focusFirstField: Boolean = false,
) {
    val content = state.content as? VaultViewState.Content.Cipher
    ItemDetailScaffold(
        header = state.toVaultViewHeaderState(),
        rows = content?.items,
        version = content?.version,
        focusFirstField = focusFirstField,
        actions = { edit, options ->
            if (content != null) {
                VaultViewCipherTitleActions(content, editModifier = edit, optionsModifier = options)
            }
        },
        floatingAction = content?.primaryAction?.let { FabState(it.onClick, it) },
        floatingActionButton = {
            val action = this.state.value?.model as? FlatItemAction
            if (action != null) {
                DefaultFab(
                    icon = { action.leading?.invoke() },
                    text = { Text(textResource(action.title)) },
                )
            }
        },
    )
}
