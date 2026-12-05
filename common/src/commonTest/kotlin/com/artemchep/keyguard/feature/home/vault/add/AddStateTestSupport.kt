package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.feature.add.AddStateItem
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.datedaypicker.DateDayPickerResult
import com.artemchep.keyguard.feature.datedaypicker.DateDayPickerRoute
import com.artemchep.keyguard.feature.loading.LoadingTask
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.RouteResultReceiver
import com.artemchep.keyguard.feature.navigation.keyboard.KeyPress
import com.artemchep.keyguard.feature.navigation.state.DiskHandle
import com.artemchep.keyguard.feature.navigation.state.PersistedStorage
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.ScreenAppearance
import com.artemchep.keyguard.platform.LeBundle
import com.artemchep.keyguard.platform.LeContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import org.jetbrains.compose.resources.PluralStringResource
import org.jetbrains.compose.resources.StringResource
import kotlin.time.Instant

/**
 * The screen of an add-screen producer: translations are the resource
 * keys, and the [intents] it navigates with are recorded.
 */
internal class AddStateTestScope(
    override val appScope: CoroutineScope,
) : RememberStateFlowScope,
    CoroutineScope by appScope {
    private val persisted = mutableMapOf<String, MutableStateFlow<*>>()

    val intents = mutableListOf<NavigationIntent>()

    override val screenScope: CoroutineScope = appScope
    override val screenId: String = "add_state_test"
    override val screenName: String = "add_state_test"
    override val context: LeContext get() = error("Unused")
    override val appearance: StateFlow<ScreenAppearance> get() = error("Unused")
    override val isStartedFlow: Flow<Boolean> = MutableStateFlow(true)

    override fun screenExecutor(): LoadingTask = error("Unused")

    override suspend fun translate(res: StringResource): String = res.key

    override suspend fun translate(
        res: StringResource,
        vararg args: Any,
    ): String = res.key

    override suspend fun translate(
        res: PluralStringResource,
        quantity: Int,
        vararg args: Any,
    ): String = res.key

    override fun navigate(intent: NavigationIntent) {
        intents += intent
    }

    override fun copier(): CopyText = error("Unused")

    override fun message(message: ToastMessage): Unit = error("Unused")

    override fun message(exception: Throwable): Unit = error("Unused")

    override fun interceptExit(
        isEnabledFlow: Flow<Boolean>,
        callback: ((Boolean) -> Unit) -> Unit,
    ): Unit = error("Unused")

    override fun interceptBackPress(interceptorFlow: Flow<(() -> Unit)?>): () -> Unit = error("Unused")

    override fun interceptKeyEvent(interceptorFlow: Flow<((KeyPress) -> Boolean)?>): () -> Unit = error("Unused")

    override fun launchUi(block: suspend CoroutineScope.() -> Unit): () -> Unit = error("Unused")

    override fun action(block: suspend () -> Unit): Unit = error("Unused")

    override suspend fun loadDiskHandle(
        key: String,
        global: Boolean,
    ): DiskHandle = error("Unused")

    @Suppress("UNCHECKED_CAST")
    override fun <T> mutablePersistedFlow(
        key: String,
        storage: PersistedStorage,
        initialValue: () -> T,
    ): MutableStateFlow<T> = persisted.getOrPut(key) {
        MutableStateFlow(initialValue())
    } as MutableStateFlow<T>

    override fun <T, S> mutablePersistedFlow(
        key: String,
        storage: PersistedStorage,
        serialize: (Json, T) -> S,
        deserialize: (Json, S) -> T,
        initialValue: () -> T,
    ): MutableStateFlow<T> = mutablePersistedFlow(key, storage, initialValue)

    override fun clearPersistedFlow(key: String): Unit = error("Unused")

    override fun persistedState(): LeBundle = error("Unused")
}

/**
 * The items of an add-screen section produced on [scope], whose ids
 * start with [prefix].
 */
internal class AddStateTestSection(
    val scope: AddStateTestScope,
    val prefix: String,
    val items: List<AddStateItem>,
) {
    /** Applies the items to a request, as saving the screen does. */
    @Suppress("UNCHECKED_CAST")
    fun save(): CreateRequest = items
        .filterIsInstance<AddStateItem.HasState<*, *>>()
        .fold(CreateRequest(now = Instant.fromEpochMilliseconds(0))) { request, item ->
            val state = (item as AddStateItem.HasState<Any?, CreateRequest>).state
            state.populator(request, state.flow.value)
        }

    fun textField(key: String): TextFieldModel = items
        .filterIsInstance<AddStateItem.Text<*>>()
        .first { it.id == "$prefix.$key" }
        .state.flow.value.value

    fun suggestions(key: String) = items
        .filterIsInstance<AddStateItem.Suggestion<*>>()
        .first { it.id == "$prefix.$key.suggestions" }
        .state.flow.value.items
}

/**
 * Produces a section of the add screen and subscribes to its items, as
 * the screen does.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun TestScope.produceSection(
    prefix: String,
    produce: suspend AddStateTestScope.() -> List<AddStateItem>,
): AddStateTestSection {
    val scope = AddStateTestScope(backgroundScope)
    val items = scope.produce()
    items
        .filterIsInstance<AddStateItem.HasState<*, *>>()
        .forEach { item ->
            backgroundScope.launch {
                item.state.flow.collect {}
            }
        }
    runCurrent()
    return AddStateTestSection(
        scope = scope,
        prefix = prefix,
        items = items,
    )
}

internal class DatePicker(
    val args: DateDayPickerRoute.Args,
    val confirm: (LocalDate) -> Unit,
)

/** Clicks the date field and returns the picker it opens. */
@Suppress("UNCHECKED_CAST")
internal fun AddStateTestScope.pickDate(date: AddStateItem.Date.State): DatePicker {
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
