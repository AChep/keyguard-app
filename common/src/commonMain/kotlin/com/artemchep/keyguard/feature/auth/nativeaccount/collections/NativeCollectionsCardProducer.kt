package com.artemchep.keyguard.feature.auth.nativeaccount.collections

import com.artemchep.keyguard.feature.auth.nativeaccount.createNativeCollection
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostStatements
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_collections_count_plural
import kotlinx.collections.immutable.toPersistentList

/** More collections than this open in a list of their own. */
private const val CARD_ROWS = 4

/**
 * The card of the collections of the account [accountId], as they are [now]; null while they load,
 * and where the account has none to show: a private one, or on a device it removed.
 */
internal suspend fun RememberStateFlowScope.nativeCollectionsCard(
    accountId: String,
    now: NativeCollectionsNow?,
    host: NativeHostStatements,
    confirmationRouteFactory: ConfirmationRouteFactory,
): NativeCollectionsCardState? {
    if (now == null || !now.active) return null
    val onCreate = nativeCollectionCreate(accountId, now, host, confirmationRouteFactory)
    val none = nativeCollectionsNoneText(now)
    return when {
        none == null -> nativeCollectionsCardContent(accountId, now, onCreate)
        onCreate != null -> NativeCollectionsCardState.Create(onCreate)
        else -> NativeCollectionsCardState.Empty(translate(none))
    }
}

private suspend fun RememberStateFlowScope.nativeCollectionsCardContent(
    accountId: String,
    now: NativeCollectionsNow,
    onCreate: (() -> Unit)?,
): NativeCollectionsCardState.Content {
    val count = now.collections.size
    return NativeCollectionsCardState.Content(
        title = translate(Res.plurals.native_collections_count_plural, count, count),
        rows = now.collections
            .take(CARD_ROWS)
            .map { nativeCollectionRow(accountId, it) }
            .toPersistentList(),
        onCreate = onCreate,
        onShowAll = if (count > CARD_ROWS) {
            // lambda
            {
                val route = NativeCollectionsRoute(accountId)
                navigate(NavigationIntent.NavigateToRoute(route))
            }
        } else {
            null
        },
    )
}

/** Makes a collection of the account [accountId]; null where this device cannot. */
internal fun RememberStateFlowScope.nativeCollectionCreate(
    accountId: String,
    now: NativeCollectionsNow,
    host: NativeHostStatements,
    confirmationRouteFactory: ConfirmationRouteFactory,
): (() -> Unit)? = if (now.signs) {
    onClick {
        createNativeCollection(accountId, host, confirmationRouteFactory)
    }
} else {
    null
}
