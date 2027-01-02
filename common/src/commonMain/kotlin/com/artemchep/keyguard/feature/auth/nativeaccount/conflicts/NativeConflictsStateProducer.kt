package com.artemchep.keyguard.feature.auth.nativeaccount.conflicts

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.usecase.GetCanWrite
import com.artemchep.keyguard.common.util.StringComparatorIgnoreCase
import com.artemchep.keyguard.di.LocalVaultSessionId
import com.artemchep.keyguard.feature.auth.nativeaccount.review.NativeReviewRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.review.nativeReviewAction
import com.artemchep.keyguard.feature.auth.nativeaccount.waiting.NativeItemsRoute
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.navigateToDetail
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeConflictIndex
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.untitled
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import org.koin.compose.currentKoinScope

@OptIn(ExperimentalCoroutinesApi::class)
@Composable
internal fun produceNativeConflictsState(accountId: String): NativeConflictsState = with(currentKoinScope()) {
    val sessionId = LocalVaultSessionId.current ?: return@with NativeConflictsState.Restricted
    val review = get<NativeAccountSave>().review
    val canWrite = get<GetCanWrite>()
    produceScreenState<NativeConflictsState>(
        initial = NativeConflictsState.Loading,
        key = "native_conflicts:$accountId",
        args = arrayOf(accountId, sessionId, review, canWrite),
    ) {
        val retries = MutableStateFlow(0)
        val untitled = translate(Res.string.untitled)
        retries.flatMapLatest {
            combine(review.index(accountId, includeNames = true), canWrite()) { index, writable ->
                nativeConflictsState(
                    accountId = accountId,
                    sessionId = sessionId,
                    index = index,
                    canWrite = writable,
                    untitled = untitled,
                    retry = { retries.update { it + 1 } },
                    open = { navigateToDetail(NativeItemsRoute.ROUTER_NAME, it) },
                )
            }.onStart { emit(NativeConflictsState.Loading) }
        }.flowOn(Dispatchers.Default)
    }
}

internal fun RememberStateFlowScope.nativeConflictsState(
    accountId: String,
    sessionId: String,
    index: NativeConflictIndex,
    canWrite: Boolean,
    untitled: String,
    retry: () -> Unit,
    open: (NativeReviewRoute.Item) -> Unit,
): NativeConflictsState = when (index) {
    NativeConflictIndex.Checking -> NativeConflictsState.Loading

    NativeConflictIndex.Restricted -> NativeConflictsState.Restricted

    NativeConflictIndex.Failed -> NativeConflictsState.Failed(retry)

    is NativeConflictIndex.Ready -> if (index.items.isEmpty()) {
        NativeConflictsState.Empty
    } else {
        val rows = index.items.values.map { item ->
            NativeConflictsState.Row(
                id = item.target.id,
                collectionId = item.target.collectionId,
                title = item.name?.takeIf { it.isNotBlank() } ?: untitled,
                collection = item.collection,
                type = item.type,
                fields = item.count,
                viewOnly = !canWrite || !item.target.canEdit,
                onClick = nativeReviewAction(accountId, item.target, sessionId, open = open),
            )
        }
        NativeConflictsState.Ready(rows.sortedWith(rowOrder).toImmutableList())
    }
}

private val rowOrder = StringComparatorIgnoreCase<NativeConflictsState.Row> { it.title }.thenBy { it.id }
