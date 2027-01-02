package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.feature.auth.nativeaccount.review.nativeReviewAction
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.model.VaultItem2
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.provider.nativeaccount.save.NativeConflictIndex
import com.artemchep.keyguard.provider.nativeaccount.save.NativeReviewTarget
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_conflicts_fields_plural
import com.artemchep.keyguard.res.native_conflicts_title
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.icons.KeyguardConflicts
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/** Join once per account. No list row owns a query or a subscription. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun nativeConflictBadges(
    accounts: Flow<List<DAccount>>,
    index: (String) -> Flow<NativeConflictIndex>,
): Flow<Map<String, Map<String, NativeReviewTarget>>> = accounts
    .map { all -> all.filter { it.type == AccountType.NATIVE }.map { it.id.id }.toSet() }
    .distinctUntilChanged()
    .flatMapLatest { ids ->
        if (ids.isEmpty()) return@flatMapLatest flowOf(emptyMap())
        val sources = ids.map { id ->
            index(id).map { result ->
                val items = (result as? NativeConflictIndex.Ready)?.items.orEmpty()
                id to items.mapValues { it.value.target }
            }
        }
        combine(sources) { all -> all.filter { it.second.isNotEmpty() }.toMap() }.onStart { emit(emptyMap()) }
    }
    .onStart { emit(emptyMap()) }
    .distinctUntilChanged()

internal fun List<VaultItem2>.withConflictBadges(
    badges: Map<String, Map<String, NativeReviewTarget>>,
): List<VaultItem2> {
    if (badges.isEmpty()) return this
    return map { row ->
        if (row !is VaultItem2.Item) return@map row
        val cipher = row.source
        val target = badges[cipher.accountId]?.get(cipher.id)
        if (target != null && target.matches(cipher)) row.copy(hasConflicts = true) else row
    }
}

private fun NativeReviewTarget.matches(cipher: DSecret) =
    id == cipher.id && revision == cipher.revision && collectionId == cipher.collectionIds.singleOrNull() &&
        reprompt == cipher.reprompt && !cipher.isKeptCopy && !cipher.deleted

internal class VaultConflictAction(
    val menu: FlatItemAction,
    val notice: VaultViewItem.Action?,
)

internal suspend fun VaultDetailAccess.vaultConflictAction(
    index: NativeConflictIndex?,
    sessionId: String,
): VaultConflictAction? {
    val collection = account.reviewCollection(cipher, collections)
    val known = (index as? NativeConflictIndex.Ready)?.items?.get(cipher.id)?.takeIf { it.target.matches(cipher) }
    val target = when {
        collection == null -> null

        // An unavailable or rebuilding index must never strand the existing point review.
        index == NativeConflictIndex.Checking || index == NativeConflictIndex.Failed ->
            NativeReviewTarget(cipher.id, collection.id, cipher.revision, cipher.reprompt, canEdit)

        else -> known?.target
    } ?: return null
    val open = binding.nativeReviewAction(cipher.accountId, target, sessionId, ::authorize) {
        binding.navigate(NavigationIntent.NavigateToRoute(it))
    }
    val menu = FlatItemAction(
        id = "cipher.native.conflicts",
        icon = Icons.Outlined.KeyguardConflicts,
        title = Res.string.native_conflicts_title.wrap(),
        onClick = open,
    )
    val notice = known?.let {
        VaultViewItem.Action(
            id = "native.conflicts",
            title = binding.translate(Res.string.native_conflicts_title),
            text = binding.translate(Res.plurals.native_conflicts_fields_plural, it.count, it.count),
            leading = { Icon(Icons.Outlined.KeyguardConflicts, contentDescription = null) },
            onClick = open,
        )
    }
    return VaultConflictAction(menu, notice)
}

internal fun DAccount.reviewCollection(
    cipher: DSecret,
    collections: List<DCollection>,
): DCollection? = itemCollection(cipher, collections)?.takeUnless { it.hidePasswords }

/** The collection of a live item of this native account. A kept copy has none to read from. */
internal fun DAccount.itemCollection(
    cipher: DSecret,
    collections: List<DCollection>,
): DCollection? {
    val owned = type == AccountType.NATIVE && id.id == cipher.accountId
    val live = !cipher.isKeptCopy && !cipher.deleted && !cipher.service.deleted
    if (!owned || !live) return null
    return collections.singleOrNull {
        it.id == cipher.collectionIds.singleOrNull() && it.accountId == cipher.accountId
    }
}
