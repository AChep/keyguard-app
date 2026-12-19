package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.model.create.MergeVersion
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.datedaypicker.DateDayPickerResult
import com.artemchep.keyguard.feature.datedaypicker.DateDayPickerRoute
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.RouteResultReceiver
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.datetime.LocalDate
import kotlin.time.Instant

/**
 * The items of an add-screen section produced on [scope], whose ids
 * start with [prefix].
 */
internal class AddStateTestSection(
    val scope: AddStateTestScope,
    val prefix: String,
    val items: List<EditorItem>,
    private val form: VaultForm,
) {
    fun save(): CreateRequest = form.capture().request(
        CreateRequest(now = Instant.fromEpochMilliseconds(0)),
        form.pages.value.args.merge?.let { MergeVersion(emptyList()) },
    )

    fun textField(key: String): TextFieldModel = items
        .filterIsInstance<EditorItem.Text>()
        .first { it.id == "$prefix.$key" }
        .state.value.value

    fun suggestions(key: String) = items
        .filterIsInstance<EditorItem.Suggestion>()
        .first { it.id == "$prefix.$key.suggestions" }
        .state.value.items
}

/**
 * Produces a section of the add screen and subscribes to its items, as
 * the screen does.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun TestScope.produceSection(
    prefix: String,
    args: AddRoute.Args,
    produce: suspend AddStateTestScope.(VaultForm) -> List<EditorItem>,
): AddStateTestSection {
    val scope = AddStateTestScope(backgroundScope)
    val form = VaultForm(scope, args)
    val items = scope.produce(form)
    items
        .filterIsInstance<EditorItem.HasState<*>>()
        .forEach { item ->
            backgroundScope.launch {
                item.state.collect {}
            }
        }
    runCurrent()
    return AddStateTestSection(
        scope = scope,
        prefix = prefix,
        items = items,
        form = form,
    )
}

internal class DatePicker(
    val args: DateDayPickerRoute.Args,
    val confirm: (LocalDate) -> Unit,
)

/** Clicks the date field and returns the picker it opens. */
@Suppress("UNCHECKED_CAST")
internal fun AddStateTestScope.pickDate(date: EditorItem.Date.State): DatePicker {
    date.onClick()
    val intent = intents.removeAt(intents.lastIndex) as NavigationIntent.NavigateToRoute
    val receiver = intent.route as RouteResultReceiver<DateDayPickerResult>
    val route = receiver.innerRoute as DateDayPickerRoute
    return DatePicker(
        args = route.args,
        confirm = { date ->
            receiver.resultTransmitter(DateDayPickerResult.Confirm(date))
        },
    )
}
