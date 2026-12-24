package com.artemchep.keyguard.feature.search.list

import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.feature.home.vault.apple.InMemoryScreenStateStore
import com.artemchep.keyguard.feature.home.vault.apple.RecordingClipboardService
import com.artemchep.keyguard.feature.home.vault.apple.RecordingNavigationController
import com.artemchep.keyguard.feature.home.vault.apple.RecordingShowMessage
import com.artemchep.keyguard.feature.home.vault.apple.newVaultListTestScope
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/** The scope of a searchable list that starts without a stored query. */
internal fun newSearchListTestScope(
    screenName: String,
    scope: CoroutineScope,
    navigation: RecordingNavigationController = RecordingNavigationController(scope),
): RememberStateFlowScope = newVaultListTestScope(
    screenName = screenName,
    screenScope = scope,
    appScope = scope,
    screenStateStore = InMemoryScreenStateStore(),
    navigationController = navigation,
    showMessage = RecordingShowMessage(),
    clipboardService = RecordingClipboardService(),
)

internal class SearchListTestScreen<State : SearchListState<Item>, Item>(
    val navigation: RecordingNavigationController,
    flow: Flow<Loadable<State>>,
) {
    val snapshots: Flow<Snapshot<State, Item>> = flow.flatMapLatest { loadable ->
        val state = assertIs<Loadable.Ok<State>>(loadable).value
        state.filter.map { filter ->
            Snapshot(
                state = state,
                filter = filter,
            )
        }
    }

    /** The state once the rows match the [query]. */
    suspend fun settled(query: String = "") = snapshots.first {
        it.filter.query.text == query && it.content.getOrNull()?.revision == it.filter.revision
    }

    class Snapshot<State : SearchListState<Item>, Item>(
        val state: State,
        val filter: SearchListFilter,
    ) {
        val content get() = state.content

        fun rows() = assertNotNull(content.getOrNull()).items
    }
}
