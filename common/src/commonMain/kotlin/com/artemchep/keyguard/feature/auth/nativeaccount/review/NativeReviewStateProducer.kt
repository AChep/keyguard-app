package com.artemchep.keyguard.feature.auth.nativeaccount.review

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.exception.NativeItemChangedException
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.GetFolders
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeShownNames
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeExcluded
import com.artemchep.keyguard.provider.nativeaccount.people.NativeAccountPeople
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAccountSave
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_change_review_required_text
import com.artemchep.keyguard.res.native_review_failed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.currentKoinScope

@Composable
internal fun produceNativeReviewState(route: NativeReviewRoute): NativeReviewState = with(currentKoinScope()) {
    val review = get<NativeAccountSave>().review
    val dates = get<DateFormatter>()
    val people = get<NativeAccountPeople>()
    val getFolders = get<GetFolders>()
    produceScreenState<NativeReviewState>(
        initial = NativeReviewState.Loading,
        key = "native_review:$route",
        args = arrayOf(route, review, dates, people, getFolders),
    ) {
        val state = MutableStateFlow<NativeReviewState>(NativeReviewState.Loading)
        val accountId = route.accountId

        suspend fun folderNames() = getFolders().first()
            .filter { it.accountId == accountId }
            .associate { it.id to it.name }

        fun load(save: suspend () -> Unit = {}) {
            state.value = NativeReviewState.Loading
            screenScope.launch(Dispatchers.Default) {
                state.value = try {
                    save()
                    when (route) {
                        is NativeReviewRoute.Item -> {
                            val fields = review.conflicts(accountId, route.cipherId)
                            val authors = if (fields.isEmpty()) emptyList() else people.people(accountId).first()
                            NativeReviewState.Conflicts(
                                fields = fields,
                                folders = if (fields.any { it.path == "/folderId" }) folderNames() else emptyMap(),
                                people = authors.associateBy { it.id },
                                names = nativeShownNames(authors, includeRemoved = true),
                                dates = dates,
                                refresh = { load() },
                                resolve = if (route.canEdit) {
                                    { field, choice -> load { review.resolve(accountId, field, choice) } }
                                } else {
                                    null
                                },
                            )
                        }

                        is NativeReviewRoute.Copy -> {
                            val changes = review.excluded(accountId, route.collection)
                            val hasFolder = changes.any { change -> change.paths.any { it.value == "/folderId" } }
                            NativeReviewState.Excluded(
                                changes = changes,
                                folders = if (hasFolder) folderNames() else emptyMap(),
                                dates = dates,
                                expanded = null,
                                toggle = excludedToggle(screenScope, state) {
                                    withContext(Dispatchers.Default) { review.values(accountId, route.collection, it) }
                                },
                            )
                        }
                    }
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
        state
    }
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
                    val message = if (error is NativeItemChangedException) {
                        Res.string.native_change_review_required_text
                    } else {
                        Res.string.native_review_failed
                    }
                    val failure = NativeReviewState.Failed(message) { open(change) }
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
