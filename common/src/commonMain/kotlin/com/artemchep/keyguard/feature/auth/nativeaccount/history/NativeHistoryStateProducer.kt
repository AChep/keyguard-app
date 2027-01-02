package com.artemchep.keyguard.feature.auth.nativeaccount.history

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.exception.NativeItemChangedException
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.di.LocalVaultSessionId
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeDeviceName
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeShownNames
import com.artemchep.keyguard.feature.auth.nativeaccount.people.nativePersonAvatar
import com.artemchep.keyguard.feature.auth.nativeaccount.shortId
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.provider.nativeaccount.people.NativeAccountPeople
import com.artemchep.keyguard.provider.nativeaccount.people.NativePerson
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeHistoryEvent
import com.artemchep.keyguard.provider.nativeaccount.save.NativeHistorySource
import com.artemchep.keyguard.provider.nativeaccount.save.NativeItemHistory
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_people_you
import com.artemchep.keyguard.res.native_person_unnamed
import com.artemchep.keyguard.res.unknown
import com.artemchep.keyguard.res.untitled
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.koin.compose.currentKoinScope
import kotlin.time.Instant

@Composable
internal fun produceNativeHistoryState(route: NativeHistoryRoute): NativeHistoryState = with(currentKoinScope()) {
    val sessionId = LocalVaultSessionId.current
    val history = get<NativeAccountSave>().history
    val dates = get<DateFormatter>()
    val people = get<NativeAccountPeople>()
    produceScreenState<NativeHistoryState>(
        initial = NativeHistoryState.Loading,
        key = "native_history",
        args = arrayOf(route, sessionId, history, dates, people),
    ) {
        NativeHistoryStateProducer(this, route, history, dates, people.people(route.item.accountId)).states(sessionId)
    }
}

internal class NativeHistoryStateProducer(
    private val scope: RememberStateFlowScope,
    private val route: NativeHistoryRoute,
    private val history: NativeItemHistory,
    private val dates: DateFormatter,
    private val people: Flow<List<NativePerson>>,
) {
    private val state = MutableStateFlow<NativeHistoryState>(NativeHistoryState.Loading)
    private var observer: Job? = null

    fun states(sessionId: String?): Flow<NativeHistoryState> {
        if (!route.belongsTo(sessionId)) return flowOf(NativeHistoryState.Restricted)
        scope.screenScope.coroutineContext.job.invokeOnCompletion {
            state.value = NativeHistoryState.Restricted
        }
        load(NativeHistoryState.Loading)
        return state
    }

    private fun load(from: NativeHistoryState) {
        if (!state.compareAndSet(from, NativeHistoryState.Loading)) return
        observer?.cancel()
        observer = scope.screenScope.launch(Dispatchers.Default) {
            runCatchingUnlessCancelled { watch() }.onFailure {
                // A revoked grant or a new verification requirement ends this visit.
                if (it is NativeItemChangedException) state.value = NativeHistoryState.Restricted else failed()
            }
        }
    }

    private suspend fun watch() {
        val pager = NativeHistoryPager()
        history.observe(route.item).collectLatest { source ->
            when (source) {
                NativeHistorySource.Restricted -> throw NativeItemChangedException()

                NativeHistorySource.Failed -> failed()

                is NativeHistorySource.Current -> {
                    val pages = pager.pages { history.page(route.item, source, it) }
                    // A local rename refreshes attribution without reading any of the pages again.
                    combine(pages, people) { entries, authors ->
                        content(source, entries, authors)
                    }.collect { state.value = it }
                }
            }
        }
    }

    private fun failed() {
        lateinit var failure: NativeHistoryState.Failed
        failure = NativeHistoryState.Failed { load(failure) }
        state.value = failure
    }

    private suspend fun content(
        source: NativeHistorySource.Current,
        entries: NativeHistoryPager.Entries,
        authors: List<NativePerson>,
    ): NativeHistoryState.Content {
        val names = scope.nativeShownNames(authors, includeRemoved = true)
        val byId = authors.associateBy { it.id }
        val zone = TimeZone.currentSystemDefault()
        val days = linkedMapOf<LocalDate, MutableList<NativeHistoryState.Row>>()
        for (event in entries.events) {
            val local = Instant.fromEpochMilliseconds(event.cursor.receivedAt).toLocalDateTime(zone)
            val received = dates.formatTimeShort(local.time)
            days.getOrPut(local.date) { mutableListOf() } += row(event, byId[event.author], names, received)
        }
        return NativeHistoryState.Content(
            title = source.title?.takeIf { it.isNotBlank() } ?: scope.translate(Res.string.untitled),
            collection = source.collection,
            partial = source.partial,
            days = days.map { (date, rows) ->
                NativeHistoryState.Day(date.toString(), dates.formatDateMedium(date), rows)
            },
            more = entries.more,
        )
    }

    private suspend fun row(
        event: NativeHistoryEvent,
        person: NativePerson?,
        names: Map<Id, String>,
        received: String,
    ): NativeHistoryState.Row {
        val author = when {
            person?.isOwn == true -> scope.translate(Res.string.native_people_you)
            person != null -> names[person.id] ?: scope.translate(Res.string.native_person_unnamed)
            else -> event.author?.let(::shortId) ?: scope.translate(Res.string.unknown)
        }
        val device = person?.devices?.firstOrNull { it.id == event.device }
        val text = scope.nativeHistoryText(event.fields)
        return NativeHistoryState.Row(
            id = event.cursor.id.toString(),
            actor = author,
            avatar = person?.let { nativePersonAvatar(it, it.name ?: author) },
            active = person?.active == true,
            device = scope.nativeDeviceName(device?.label, event.device),
            personal = event.personal,
            received = received,
            edited = event.editedAt?.let(dates::formatDateTime) ?: scope.translate(Res.string.unknown),
            summary = text.summary,
            details = text.details,
        )
    }
}
