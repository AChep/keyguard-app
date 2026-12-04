package com.artemchep.keyguard.feature.add

import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.formatDateOrRaw
import com.artemchep.keyguard.common.util.flow.persistingStateIn
import com.artemchep.keyguard.common.util.toIsoLocalDateOrNull
import com.artemchep.keyguard.feature.auth.common.SwitchFieldModel
import com.artemchep.keyguard.feature.auth.common.TextCell
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.auth.common.Validated
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.datedaypicker.DateDayPickerRoute
import com.artemchep.keyguard.feature.datedaypicker.createDateDayPickerDialogIntent
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.registerRouteResultReceiver
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.timepicker.TimePickerResult
import com.artemchep.keyguard.feature.timepicker.TimePickerRoute
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlin.time.Clock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

context(stateScope: RememberStateFlowScope)
suspend fun <Request> AddStateItem.Switch.Companion.produceItemFlow(
    key: String,
    initialValue: Boolean,
    populator: Request.(SwitchFieldModel) -> Request,
    factory: suspend (String, LocalStateItem<SwitchFieldModel, Request>) -> AddStateItem.Switch<Request>,
): AddStateItem.Switch<Request> = with(stateScope) {
    val sink = mutablePersistedFlow(key) { initialValue }
    val stateItem = LocalStateItem<SwitchFieldModel, Request>(
        flow = sink
            .map { value ->
                val model = SwitchFieldModel(
                    checked = value,
                    onChange = sink::value::set,
                )
                model
            }
            .stateIn(
                scope = screenScope,
            ),
        populator = populator,
    )
    return factory(key, stateItem)
}

context(stateScope: RememberStateFlowScope)
suspend fun <Request> AddStateItem.DateTime.Companion.produceItemFlow(
    key: String,
    initialValue: LocalDateTime?,
    selectableDates: ClosedRange<LocalDate>? = null,
    dateFormatter: DateFormatter,
    badge: ((LocalDateTime) -> TextFieldModel.Vl?)? = null,
    populator: Request.(AddStateItem.DateTime.State) -> Request,
    factory: (String, LocalStateItem<AddStateItem.DateTime.State, Request>) -> AddStateItem.DateTime<Request>,
): AddStateItem.DateTime<Request> = with(stateScope) {
    val now = initialValue
        ?: Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())
    val localDateTimeSink = mutablePersistedFlow("$key.datetime") {
        now
    }
    val stateItem = LocalStateItem<AddStateItem.DateTime.State, Request>(
        flow = localDateTimeSink
            .map { localDateTime ->
                val localDateFormatted = dateFormatter.formatDateMedium(localDateTime.date)
                val localTimeFormatted = dateFormatter.formatTimeShort(localDateTime.time)
                AddStateItem.DateTime.State(
                    value = localDateTime,
                    date = localDateFormatted,
                    time = localTimeFormatted,
                    badge = badge?.invoke(localDateTime),
                    onSelectDate = {
                        val intent = createDateDayPickerDialogIntent(
                            args = DateDayPickerRoute.Args(
                                initialDate = localDateTime.date,
                                selectableDates = selectableDates,
                            ),
                        ) { date ->
                            localDateTimeSink.update {
                                LocalDateTime(
                                    date = date,
                                    time = localDateTime.time,
                                )
                            }
                        }
                        navigate(intent)
                    },
                    onSelectTime = {
                        val route = registerRouteResultReceiver(
                            TimePickerRoute(
                                TimePickerRoute.Args(
                                    initialTime = localDateTime.time,
                                ),
                            ),
                        ) { result ->
                            if (result is TimePickerResult.Confirm) {
                                localDateTimeSink.update {
                                    LocalDateTime(
                                        date = localDateTime.date,
                                        time = result.localTime,
                                    )
                                }
                            }
                        }
                        val intent = NavigationIntent.NavigateToRoute(route)
                        navigate(intent)
                    },
                )
            }
            .stateIn(screenScope),
        populator = populator,
    )
    return factory(key, stateItem)
}

/**
 * A full date stored as `YYYY-MM-DD` text. The picker writes that
 * form; a stored value in another form is shown and kept as it is,
 * until the user picks a date or clears it. Blank text populates
 * `null`.
 */
context(stateScope: RememberStateFlowScope)
fun <Request> AddStateItem.Date.Companion.produceItem(
    key: String,
    label: String,
    initialValue: String?,
    dateFormatter: DateFormatter,
    populator: Request.(String?) -> Request,
): AddStateItem.Date<Request> = with(stateScope) {
    val handle = textFieldHandle(
        key = key,
        initial = initialValue.orEmpty(),
    )
    val onClick = {
        val intent = createDateDayPickerDialogIntent(
            args = DateDayPickerRoute.Args(
                initialDate = handle.sink.value.text.toIsoLocalDateOrNull(),
            ),
        ) { pickedDate ->
            handle.setText(pickedDate.toString())
        }
        navigate(intent)
    }
    val onClear = {
        handle.setText("")
    }
    val toState = { cell: TextCell ->
        AddStateItem.Date.State(
            value = TextFieldModel.of(
                cell = cell,
                handle = handle,
                validated = Validated.Success(cell.text),
            ),
            text = dateFormatter.formatDateOrRaw(cell.text),
            onClick = onClick,
            onClear = onClear.takeIf { cell.text.isNotEmpty() },
        )
    }
    val stateItem = LocalStateItem<AddStateItem.Date.State, Request>(
        flow = handle.sink
            .map(toState)
            .persistingStateIn(
                scope = screenScope,
                started = SharingStarted.WhileSubscribed(),
                initialValue = toState(handle.sink.value),
            ),
        populator = { state ->
            populator(state.value.text.takeIf { it.isNotBlank() })
        },
    )
    AddStateItem.Date(
        id = key,
        state = stateItem,
        label = label,
    )
}
