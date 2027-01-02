package com.artemchep.keyguard.feature.auth.nativeaccount.review

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.exception.NativeItemChangedException
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.GetCanWrite
import com.artemchep.keyguard.common.usecase.GetFolders
import com.artemchep.keyguard.common.usecase.SyncById
import com.artemchep.keyguard.di.LocalVaultSessionId
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeShownNames
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeExcluded
import com.artemchep.keyguard.provider.nativeaccount.people.NativeAccountPeople
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeReview
import com.artemchep.keyguard.provider.nativeaccount.save.NativeReviewSnapshot
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSyncStatus
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_change_review_required_text
import com.artemchep.keyguard.res.native_review_failed
import com.artemchep.keyguard.res.untitled
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.StringResource
import org.koin.compose.currentKoinScope

@Composable
internal fun produceNativeReviewState(route: NativeReviewRoute): NativeReviewState = with(currentKoinScope()) {
    val sessionId = LocalVaultSessionId.current
    val review = get<NativeAccountSave>().review
    val dates = get<DateFormatter>()
    val people = get<NativeAccountPeople>()
    val getFolders = get<GetFolders>()
    val canWrite = get<GetCanWrite>()
    val syncById = get<SyncById>()
    val sync = get<NativeSyncStatus>()
    produceScreenState<NativeReviewState>(
        initial = NativeReviewState.Loading,
        key = "native_review:$route",
        args = arrayOf(route, sessionId, review, dates, people, getFolders, canWrite, syncById, sync),
    ) {
        suspend fun folderNames() = getFolders().first()
            .filter { it.accountId == route.accountId }
            .associate { it.id to it.name }

        when (route) {
            is NativeReviewRoute.Item -> NativeItemReviewStateProducer(
                scope = this,
                route = route,
                review = review,
                dates = dates,
                people = people,
                folderNames = ::folderNames,
                canWrite = canWrite(),
                syncing = sync.waitingSync(route.accountId).map { it.busy },
                syncNow = { syncById(AccountId(route.accountId)).bind() },
            ).states(sessionId)

            is NativeReviewRoute.Copy -> excludedStates(route, review, dates, ::folderNames)
        }
    }
}

internal class NativeItemReviewStateProducer(
    private val scope: RememberStateFlowScope,
    private val route: NativeReviewRoute.Item,
    private val review: NativeReview,
    private val dates: DateFormatter,
    private val people: NativeAccountPeople,
    private val folderNames: suspend () -> Map<String, String>,
    private val canWrite: Flow<Boolean>,
    private val syncing: Flow<Boolean>,
    private val syncNow: suspend () -> Boolean,
) {
    private val state = MutableStateFlow<NativeReviewState>(NativeReviewState.Loading)
    private val accountId = route.accountId
    private var observer: Job? = null

    fun states(sessionId: String?): Flow<NativeReviewState> {
        if (!route.belongsTo(sessionId)) return flowOf(NativeReviewState.Unavailable)
        scope.screenScope.coroutineContext.job.invokeOnCompletion {
            state.value = NativeReviewState.Unavailable
        }
        load(NativeReviewState.Loading)
        return state
    }

    private fun load(
        from: NativeReviewState,
        savedAt: Int? = null,
        sync: Boolean = false,
        save: (suspend () -> Unit)? = null,
    ) {
        // Only a callback belonging to the visible, verified snapshot can start a command.
        val pending = if (sync) NativeReviewState.Syncing else NativeReviewState.Loading
        if (!state.compareAndSet(from, pending)) return
        val refresh = from !== NativeReviewState.Loading
        observer?.cancel()
        observer = scope.screenScope.launch(Dispatchers.Default) {
            var showing: NativeReviewState = pending
            runCatchingUnlessCancelled {
                if (save != null) {
                    if (!canWrite.first()) throw NativeItemChangedException()
                    save()
                }
                val result = if (sync) runCatchingUnlessCancelled { syncNow() }.getOrDefault(false) else null
                val snapshot = snapshot(refresh)
                when {
                    // A committed choice can itself make the item private or move it to trash.
                    // Acknowledge the save without keeping the item or its previous values open.
                    save != null && snapshot?.fields.isNullOrEmpty() ->
                        state.compareAndSet(pending, NativeReviewState.Saved)

                    snapshot == null -> state.compareAndSet(pending, NativeReviewState.Unavailable)

                    else -> screens(snapshot, savedAt, result).collect { screen ->
                        if (state.compareAndSet(showing, screen)) showing = screen
                    }
                }
            }.onFailure { error ->
                lateinit var failure: NativeReviewState.Failed
                failure = NativeReviewState.Failed(error.reviewMessage) { load(failure) }
                state.compareAndSet(showing, failure)
            }
        }
    }

    private suspend fun snapshot(refresh: Boolean): NativeReviewSnapshot? = try {
        review.snapshot(accountId, route.target, refresh = refresh)
    } catch (e: NativeItemChangedException) {
        if (!refresh) throw e
        // Refresh already accepts newer revisions. A missing row, changed
        // collection or new verification requirement needs a fresh entry.
        null
    }

    private suspend fun screens(
        snapshot: NativeReviewSnapshot,
        savedAt: Int?,
        syncResult: Boolean?,
    ): Flow<NativeReviewState.Conflicts> {
        val title = snapshot.title?.takeIf { it.isNotBlank() } ?: scope.translate(Res.string.untitled)
        val fields = snapshot.fields
        val authors = if (fields.isEmpty()) emptyList() else people.people(accountId).first()
        val names = scope.nativeShownNames(authors, includeRemoved = true)
        val byId = authors.associateBy { it.id }
        val folders = if (fields.any { it.path == "/folderId" }) folderNames() else emptyMap()
        val missing = fields.any { it.missing }
        val busy = if (missing) syncing else flowOf(false)
        return combine(review.isCurrent(accountId, snapshot), canWrite, busy) { current, writable, running ->
            if (!current) throw NativeItemChangedException()
            val editable = writable && snapshot.target.canEdit
            lateinit var screen: NativeReviewState.Conflicts
            screen = NativeReviewState.Conflicts(
                title = title,
                fields = fields,
                folders = folders,
                people = byId,
                names = names,
                dates = dates,
                refresh = { load(screen) },
                resolve = if (editable) {
                    { field, choice ->
                        val index = fields.indexOf(field)
                        if (field.complete && index >= 0) {
                            load(screen, savedAt = index) {
                                review.resolve(accountId, field, choice)
                            }
                        }
                    }
                } else {
                    null
                },
                onSyncNow = if (missing && !running) ({ load(screen, sync = true) }) else null,
                syncResult = syncResult,
                savedAt = savedAt,
            )
            screen
        }
    }
}

private val Throwable.reviewMessage: StringResource
    get() = if (this is NativeItemChangedException) {
        Res.string.native_change_review_required_text
    } else {
        Res.string.native_review_failed
    }

private fun RememberStateFlowScope.excludedStates(
    route: NativeReviewRoute.Copy,
    review: NativeReview,
    dates: DateFormatter,
    folderNames: suspend () -> Map<String, String>,
): Flow<NativeReviewState> {
    val state = MutableStateFlow<NativeReviewState>(NativeReviewState.Loading)
    fun load() {
        state.value = NativeReviewState.Loading
        screenScope.launch(Dispatchers.Default) {
            state.value = try {
                val changes = review.excluded(route.accountId, route.collection)
                val hasFolder = changes.any { change -> change.paths.any { it.value == "/folderId" } }
                NativeReviewState.Excluded(
                    changes = changes,
                    folders = if (hasFolder) folderNames() else emptyMap(),
                    dates = dates,
                    expanded = null,
                    toggle = excludedToggle(screenScope, state) {
                        withContext(Dispatchers.Default) { review.values(route.accountId, route.collection, it) }
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: NativeItemChangedException) {
                NativeReviewState.Failed(Res.string.native_change_review_required_text) { load() }
            } catch (_: Exception) {
                NativeReviewState.Failed(Res.string.native_review_failed) { load() }
            }
        }
    }
    load()
    return state
}

/** Keep the list mounted while one change opens. Collapse drops both the read and its values. */
internal fun excludedToggle(
    scope: CoroutineScope,
    state: MutableStateFlow<NativeReviewState>,
    values: suspend (NativeExcluded) -> Map<FieldPath, String>,
): (NativeExcluded) -> Unit {
    var read: Job? = null

    fun open(change: NativeExcluded?) {
        val current = state.value as? NativeReviewState.Excluded ?: return
        read?.cancel()
        val pending = current.copy(
            expanded = change?.entry,
            loading = change != null,
            values = emptyMap(),
            failure = null,
        )
        state.value = pending
        if (change == null) return
        read = scope.launch {
            val result = runCatchingUnlessCancelled { values(change) }.fold(
                onSuccess = { pending.copy(loading = false, values = it) },
                onFailure = { error ->
                    val failure = NativeReviewState.Failed(error.reviewMessage) { open(change) }
                    pending.copy(loading = false, failure = failure)
                },
            )
            if (isActive) state.compareAndSet(pending, result)
        }
    }
    return { change ->
        val expanded = (state.value as? NativeReviewState.Excluded)?.expanded
        open(change.takeUnless { it.entry == expanded })
    }
}
