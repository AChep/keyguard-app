package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.Icon
import com.artemchep.keyguard.feature.auth.nativeaccount.history.NativeHistoryRoute
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.provider.nativeaccount.save.NativeConflictIndex
import com.artemchep.keyguard.provider.nativeaccount.save.NativeHistoryItem
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_history_title
import com.artemchep.keyguard.ui.icons.ChevronIcon

/** Reuse the point observer's account check. Opening an item must never query its history. */
internal suspend fun VaultDetailAccess.vaultHistoryAction(
    index: NativeConflictIndex?,
    sessionId: String?,
): VaultViewItem.Action? {
    val collection = account.reviewCollection(cipher, collections)
    if (index !is NativeConflictIndex.Ready || collection == null || sessionId == null) return null
    val item = NativeHistoryItem(cipher.accountId, cipher.id, collection.id, cipher.reprompt)
    return VaultViewItem.Action(
        id = "native.history",
        title = binding.translate(Res.string.native_history_title),
        leading = { Icon(Icons.Outlined.History, contentDescription = null) },
        trailing = { ChevronIcon() },
        onClick = {
            authorize {
                binding.navigate(NavigationIntent.NavigateToRoute(NativeHistoryRoute(item, sessionId)))
            }
        },
    )
}
