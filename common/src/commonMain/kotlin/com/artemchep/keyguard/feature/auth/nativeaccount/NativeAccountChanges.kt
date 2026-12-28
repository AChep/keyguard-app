package com.artemchep.keyguard.feature.auth.nativeaccount

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.usecase.SyncById
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** How long a change waits for a sync that nobody answers. */
internal val NATIVE_SYNC_LIMIT = 15.seconds

/**
 * What a screen changes a native account with, one change at a time. The [collections] are the
 * account's own.
 */
internal open class NativeAccountChanges(
    val actions: NativeAccountActions,
    val collections: Flow<List<DCollection>>,
    private val syncById: SyncById,
    private val syncLimit: Duration = NATIVE_SYNC_LIMIT,
) {
    /**
     * The change under way.
     *
     * @property busy there is one: no other starts until it ends.
     * @property syncing what the change is about while it waits for a sync: a person, a device or
     * a collection.
     */
    data class State(
        val busy: Boolean = false,
        val syncing: Id? = null,
    )

    /** The names the reviews show. */
    val names: NativeNamesNow = nativeNamesNow(actions, collections)

    private val sink = MutableStateFlow(State())

    val state: StateFlow<State> = sink.asStateFlow()

    /** Runs [change] unless another one is under way. */
    suspend fun run(change: suspend () -> Unit) {
        if (sink.getAndUpdate { it.copy(busy = true) }.busy) return
        try {
            change()
        } finally {
            sink.update { it.copy(busy = false) }
        }
    }

    /**
     * Waits for a sync of the account to end, so that a review shows what the others wrote last.
     * [of] is what the change is about. The change goes on where the sync fails or takes too long:
     * the review says how old what this device holds is. A sync that takes too long goes on as well.
     */
    suspend fun sync(of: Id) {
        sink.update { it.copy(syncing = of) }
        try {
            runCatchingUnlessCancelled {
                withTimeoutOrNull(syncLimit) {
                    syncById(AccountId(actions.accountId)).bind()
                }
            }
        } finally {
            sink.update { it.copy(syncing = null) }
        }
    }
}

/** Waits for a sync of the account; false where the screen is not the one shown any more, and asks nothing. */
internal suspend fun RememberStateFlowScope.syncBefore(
    changes: NativeAccountChanges,
    of: Id,
): Boolean {
    changes.sync(of)
    return isStartedFlow.first()
}
