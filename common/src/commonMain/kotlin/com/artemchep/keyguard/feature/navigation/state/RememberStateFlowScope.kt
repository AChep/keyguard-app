package com.artemchep.keyguard.feature.navigation.state

import com.artemchep.keyguard.feature.navigation.ExitGuard
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.feature.loading.LoadingTask
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.feature.navigation.keyboard.KeyPress
import com.artemchep.keyguard.platform.LeContext
import org.jetbrains.compose.resources.StringResource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.shareIn
import org.jetbrains.compose.resources.PluralStringResource

interface TranslatorScope {
    companion object {
        fun of(context: LeContext) = TranslatorScopeContext(context)
    }

    suspend fun translate(
        res: StringResource,
    ): String

    suspend fun translate(
        res: StringResource,
        vararg args: Any,
    ): String

    suspend fun translate(
        res: PluralStringResource,
        quantity: Int,
        vararg args: Any,
    ): String
}

class TranslatorScopeContext(
    private val context: LeContext,
) : TranslatorScope {
    override suspend fun translate(res: StringResource): String =
        textResource(res, context)

    override suspend fun translate(res: StringResource, vararg args: Any): String =
        textResource(res, context, *args)

    override suspend fun translate(
        res: PluralStringResource,
        quantity: Int,
        vararg args: Any,
    ): String = textResource(res, context, quantity, *args)
}

suspend fun TranslatorScope.translate(text: TextHolder): String = when (text) {
    is TextHolder.Res -> translate(text.data)
    is TextHolder.Value -> text.data
    is TextHolder.Formatted -> translate(text.format, translate(text.argument))
}

interface RememberStateFlowScope : RememberStateFlowScopeSub, CoroutineScope, TranslatorScope {
    val appScope: CoroutineScope

    val screenScope: CoroutineScope

    /**
     * Whether the screen has closed, rather than only its work stopped
     * while the screen stays, for example when the vault locks. Read it
     * once [screenScope] has ended.
     */
    val isScreenClosed: Boolean
        get() = true

    val screenId: String

    val screenName: String

    val context: LeContext

    /**
     * The theme of the screen. It changes when the
     * user switches between light and dark mode.
     */
    val appearance: StateFlow<ScreenAppearance>

    val isStartedFlow: Flow<Boolean>

    /**
     * Commands a closest router to execute the
     * given intent.
     */
    fun navigate(
        intent: NavigationIntent,
    )

    fun copier(): CopyText

    /** Sends a message from this screen */
    fun message(
        message: ToastMessage,
    )

    /** Sends a message from this screen */
    fun message(
        exception: Throwable,
    )

    fun screenExecutor(): LoadingTask

    /**
     * Register a listener to exit request. Once registered, you must
     * call the callback with `true` if you can go back, `false` if that
     * should be ignored.
     */
    fun interceptExit(callback: ExitGuard)

    /**
     * Register a back press interceptor. Once registered, the view model subscribes to
     * the flow and if the given lambda is not empty -> invokes it on back press event.
     */
    fun interceptBackPress(
        interceptorFlow: Flow<(() -> Unit)?>,
    ): () -> Unit

    fun interceptKeyEvent(
        interceptorFlow: Flow<((KeyPress) -> Boolean)?>,
    ): () -> Unit

    fun launchUi(
        block: suspend CoroutineScope.() -> Unit,
    ): () -> Unit

    fun action(block: suspend () -> Unit)

    //
    // Helpers
    //

    fun <T> Flow<T>.shareInScreenScope(
        started: SharingStarted = SharingStarted.WhileSubscribed(1000),
        replay: Int = 1,
    ) = this
        .shareIn(
            scope = screenScope,
            started = started,
            replay = replay,
        )
}

interface RememberStateFlowScopeZygote : RememberStateFlowScope {
    val keepAliveFlow: Flow<Unit>
}

fun RememberStateFlowScope.onClick(block: suspend () -> Unit): () -> Unit = {
    action(block)
}

fun RememberStateFlowScope.navigatePopSelf() {
    val intent = NavigationIntent.PopById(screenId, exclusive = false)
    navigate(intent)
}

/** Opens the [route] in place of the detail that the router with the [routerId] shows. */
fun RememberStateFlowScope.navigateToDetail(
    routerId: String,
    route: Route,
) {
    val intent = NavigationIntent.Composite(
        listOf(
            NavigationIntent.PopById(routerId),
            NavigationIntent.NavigateToRoute(route),
        ),
    )
    navigate(intent)
}
