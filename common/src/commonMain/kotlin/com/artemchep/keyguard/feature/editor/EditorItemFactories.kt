package com.artemchep.keyguard.feature.editor

import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.formatDateOrRaw
import com.artemchep.keyguard.common.util.flow.persistingStateIn
import com.artemchep.keyguard.common.util.toIsoLocalDateOrNull
import com.artemchep.keyguard.feature.auth.common.SwitchFieldModel
import com.artemchep.keyguard.feature.auth.common.TextCell
import com.artemchep.keyguard.feature.auth.common.TextFieldHandle
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.auth.common.Validated
import com.artemchep.keyguard.feature.datedaypicker.DateDayPickerRoute
import com.artemchep.keyguard.feature.datedaypicker.createDateDayPickerDialogIntent
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.registerRouteResultReceiver
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.timepicker.TimePickerResult
import com.artemchep.keyguard.feature.timepicker.TimePickerRoute
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

internal suspend fun RememberStateFlowScope.switchItem(
    field: FieldSpec<*, Boolean>,
    sink: MutableStateFlow<Boolean>,
) = EditorItem.Switch(
    id = field.controlId,
    title = translate(field.label),
    state = sink.map { SwitchFieldModel(checked = it, onChange = sink::value::set) }.stateIn(screenScope),
)

internal suspend fun RememberStateFlowScope.dateTimeItem(
    key: String,
    localDateTimeSink: MutableStateFlow<LocalDateTime>,
    dateFormatter: DateFormatter,
    selectableDates: ClosedRange<LocalDate>? = null,
): EditorItem.DateTime {
    val stateItem = localDateTimeSink
        .map { localDateTime ->
            val localDateFormatted = dateFormatter.formatDateMedium(localDateTime.date)
            val localTimeFormatted = dateFormatter.formatTimeShort(localDateTime.time)
            EditorItem.DateTime.State(
                value = localDateTime,
                date = localDateFormatted,
                time = localTimeFormatted,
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
        .stateIn(screenScope)
    return EditorItem.DateTime(id = key, state = stateItem)
}

/**
 * A full date stored as `YYYY-MM-DD` text. The picker writes that
 * form; a stored value in another form is shown and kept as it is,
 * until the user picks a date or clears it.
 */
context(stateScope: RememberStateFlowScope)
fun EditorItem.Date.Companion.produceItem(
    handle: TextFieldHandle,
    label: String,
    dateFormatter: DateFormatter,
): EditorItem.Date = with(stateScope) {
    val onClick = {
        val opened = handle.sink.value
        val intent = createDateDayPickerDialogIntent(
            args = DateDayPickerRoute.Args(
                initialDate = opened.text.toIsoLocalDateOrNull(),
            ),
        ) { pickedDate ->
            if (handle.sink.value == opened) handle.setText(pickedDate.toString())
        }
        navigate(intent)
    }
    val toState = { cell: TextCell ->
        val onClear = {
            if (handle.sink.value == cell) handle.setText("")
        }
        EditorItem.Date.State(
            value = TextFieldModel.of(
                cell = cell,
                handle = handle,
                validated = Validated.Success(cell.text),
                onChange = handle.editAt(cell.revision),
            ),
            text = dateFormatter.formatDateOrRaw(cell.text),
            onClick = onClick,
            onClear = onClear.takeIf { cell.text.isNotEmpty() },
        )
    }
    val stateItem = handle.sink
        .map(toState)
        .persistingStateIn(
            scope = screenScope,
            started = SharingStarted.WhileSubscribed(),
            initialValue = toState(handle.sink.value),
        )
    EditorItem.Date(
        id = handle.id,
        state = stateItem,
        label = label,
    )
}
