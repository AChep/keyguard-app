package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.feature.loading.LoadingTask
import com.artemchep.keyguard.feature.navigation.ExitGuard
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.keyboard.KeyPress
import com.artemchep.keyguard.feature.navigation.state.DiskHandle
import com.artemchep.keyguard.feature.navigation.state.PersistedStorage
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.ScreenAppearance
import com.artemchep.keyguard.platform.LeBundle
import com.artemchep.keyguard.platform.LeContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import org.jetbrains.compose.resources.PluralStringResource
import org.jetbrains.compose.resources.StringResource

/**
 * The screen of an add-screen producer: translations are the resource
 * keys, and the [intents] it navigates with are recorded.
 */
internal class AddStateTestScope(override val appScope: CoroutineScope) :
    RememberStateFlowScope,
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

    val messages = mutableListOf<ToastMessage>()

    override fun message(message: ToastMessage) {
        messages += message
    }

    override fun message(exception: Throwable): Unit = throw exception

    var exitGuard: ExitGuard? = null

    override fun interceptExit(callback: ExitGuard) {
        exitGuard = callback
    }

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

    override fun clearPersistedFlow(key: String) {
        persisted.remove(key)
    }

    override fun persistedState(): LeBundle = error("Unused")
}
