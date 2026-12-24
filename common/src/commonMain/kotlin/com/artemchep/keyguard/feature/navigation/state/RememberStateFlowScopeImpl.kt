package com.artemchep.keyguard.feature.navigation.state

import com.artemchep.keyguard.feature.navigation.ExitGuard
import arrow.core.partially1
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.service.clipboard.ClipboardEventBus
import com.artemchep.keyguard.common.service.clipboard.ClipboardService
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.common.usecase.GetScreenState
import com.artemchep.keyguard.common.usecase.PutScreenState
import com.artemchep.keyguard.common.usecase.ShowMessage
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.common.util.newChildScope
import com.artemchep.keyguard.feature.loading.LoadingTask
import com.artemchep.keyguard.feature.loading.getErrorReadableMessage
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.feature.navigation.NavigationEntryImpl
import com.artemchep.keyguard.feature.navigation.NavigationController
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.backpress.BackPressInterceptorHost
import com.artemchep.keyguard.feature.navigation.backpress.interceptBackPress
import com.artemchep.keyguard.feature.navigation.keyboard.KeyEventInterceptorHost
import com.artemchep.keyguard.feature.navigation.keyboard.KeyPress
import com.artemchep.keyguard.feature.navigation.keyboard.interceptKeyEvent
import com.artemchep.keyguard.platform.LeBundle
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.platform.WindowId
import com.artemchep.keyguard.platform.contains
import com.artemchep.keyguard.platform.get
import com.artemchep.keyguard.platform.leBundleOf
import com.artemchep.keyguard.platform.util.isRelease
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.serialization.json.Json
import org.jetbrains.compose.resources.PluralStringResource

/**
 * The key of the persisted state that `loadDiskHandle(key, global = true)`
 * reads and writes: one for every screen that uses the [key].
 */
internal fun globalDiskHandleKey(key: String): String = "$key@*"

class RememberStateFlowScopeImpl(
    private val key: String,
    private val bundle: LeBundle,
    private val showMessage: ShowMessage,
    private val clipboardService: ClipboardService,
    private val clipboardEventBus: ClipboardEventBus,
    private val getScreenState: GetScreenState,
    private val putScreenState: PutScreenState,
    private val windowCoroutineScope: WindowCoroutineScope,
    private val navigationController: NavigationController,
    private val backPressInterceptorHost: BackPressInterceptorHost,
    private val keyEventInterceptorHost: KeyEventInterceptorHost,
    private val json: Json,
    private val scope: CoroutineScope,
    private val screen: String,
    override val appearance: StateFlow<ScreenAppearance>,
    private val windowId: () -> WindowId,
    override val screenName: String,
    override val context: LeContext,
    private val isNavigationEntryDestroyed: () -> Boolean = { true },
) : RememberStateFlowScopeZygote,
    TranslatorScope by TranslatorScope.of(context),
    CoroutineScope by scope {
    private val lock = SynchronizedObject()

    private val registry = mutableMapOf<String, Entry<Any?, Any?>>()

    private data class Entry<T, S>(
        val sink: MutableStateFlow<T>,
        val serialize: (T) -> S,
        val deserialize: (S) -> T,
    )

    override val appScope: CoroutineScope
        get() = windowCoroutineScope

    override val screenScope: CoroutineScope
        get() = scope

    override val isScreenClosed: Boolean
        get() = isNavigationEntryDestroyed()

    override val screenId: String
        get() = screen

    /**
     * A flow that is getting observed while the user interface is
     * visible on a screen. Used to provide lifecycle events for the
     * screen.
     */
    private val keepAliveSharedFlow = MutableSharedFlow<Unit>()

    override val isStartedFlow = keepAliveSharedFlow
        .subscriptionCount
        .map { it > 0 }
        .distinctUntilChanged()

    override val keepAliveFlow get() = keepAliveSharedFlow

    private fun getBundleKey(key: String) = "${this.key}:$key"

    override fun copier(): CopyText {
        return CopyText(
            clipboardService = clipboardService,
            clipboardEventBus = clipboardEventBus,
            translator = this,
            onMessage = ::message,
            windowId = windowId,
        )
    }

    override fun navigate(
        intent: NavigationIntent,
    ) {
        navigationController.queue(intent)
    }

    override fun message(
        message: ToastMessage,
    ) {
        // Show the message in the window of the screen, even
        // if another window is focused.
        val value = if (message.windowId != null) {
            message
        } else {
            message.copy(windowId = windowId())
        }
        showMessage.copy(
            value = value,
            target = key,
        )
    }

    override fun message(
        exception: Throwable,
    ) {
        action {
            val parsedMessage = getErrorReadableMessage(exception, this)
            val message = ToastMessage(
                type = ToastMessage.Type.ERROR,
                title = parsedMessage.title,
                text = parsedMessage.text,
            )
            message(message)
        }
    }

    override fun screenExecutor(): LoadingTask {
        return LoadingTask(
            translator = this,
            scope = appScope,
            onFailure = { failure ->
                val model = ToastMessage(
                    title = failure.title,
                    text = failure.text,
                    type = ToastMessage.Type.ERROR,
                )
                message(model)
            },
        )
    }

    override fun interceptExit(callback: ExitGuard) {
        val entry = backPressInterceptorHost as? NavigationEntryImpl ?: return
        screenScope.launch(start = CoroutineStart.UNDISPATCHED) {
            val unregister = entry.guardExit(callback)
            try {
                awaitCancellation()
            } finally {
                unregister()
            }
        }
    }

    override fun interceptBackPress(
        interceptorFlow: Flow<(() -> Unit)?>,
    ): () -> Unit {
        // We want to launch back interceptor only when the
        // screen is currently added to the composable. Otherwise
        // it would intercept the back press event if visually invisible
        // to a user.
        return launchUi {
            backPressInterceptorHost.interceptBackPress(
                scope = this,
                interceptorFlow = interceptorFlow,
            )
        }
    }

    override fun interceptKeyEvent(
        interceptorFlow: Flow<((KeyPress) -> Boolean)?>,
    ): () -> Unit {
        // We want to launch key event interceptor only when the
        // screen is currently added to the composable. Otherwise
        // it would intercept the e event if visually invisible
        // to a user.
        return launchUi {
            keyEventInterceptorHost.interceptKeyEvent(
                scope = this,
                interceptorFlow = interceptorFlow,
            )
        }
    }

    override fun launchUi(block: suspend CoroutineScope.() -> Unit): () -> Unit {
        val job = isStartedFlow
            .mapLatest { active ->
                if (!active) {
                    return@mapLatest
                }

                coroutineScope {
                    block()
                }
            }
            .launchIn(scope)
        return {
            job.cancel()
        }
    }

    override fun action(block: suspend () -> Unit) {
        appScope.launch {
            block()
        }
    }

    override suspend fun loadDiskHandle(
        key: String,
        global: Boolean,
    ): DiskHandle = kotlin.run {
        val diskHandleKey = if (global) {
            globalDiskHandleKey(key)
        } else {
            "$key@$screenName"
        }
        DiskHandleImpl
            .read(
                scope = screenScope,
                getScreenState = getScreenState,
                putScreenState = putScreenState,
                key = diskHandleKey,
            )
    }

    // This is the identity delegation that backs the plain overload, so its persisted type is
    // the unbounded T of that overload and cannot be checked here. Safety is enforced at the
    // call sites, which is where a concrete type is known.
    @Suppress("MutablePersistedFlowTypeSafety")
    override fun <T> mutablePersistedFlow(
        key: String,
        storage: PersistedStorage,
        initialValue: () -> T,
    ): MutableStateFlow<T> = mutablePersistedFlow(
        key = key,
        storage = storage,
        serialize = { _, value -> value },
        deserialize = { _, value -> value },
        initialValue = initialValue,
    )

    override fun <T, S> mutablePersistedFlow(
        key: String,
        storage: PersistedStorage,
        serialize: (Json, T) -> S,
        deserialize: (Json, S) -> T,
        initialValue: () -> T,
    ): MutableStateFlow<T> = synchronized(lock) {
        registry.getOrPut(key) {
            val value = kotlin.run {
                val bundleKey = getBundleKey(key)
                if (bundle.contains(bundleKey)) {
                    // Obtain the persisted value from the bundle. We can not guarantee
                    // the type, so we yolo it.
                    val serializedValue = bundle[bundleKey]
                    try {
                        val v = serializedValue as S
                        return@run deserialize(json, v)
                    } catch (_: Exception) {
                        // Fall down.
                    }
                }

                if (
                    storage is PersistedStorage.InDisk &&
                    storage.disk.restoredState.containsKey(key)
                ) {
                    try {
                        val v = storage.disk.restoredState[key] as S
                        return@run deserialize(json, v)
                    } catch (_: Exception) {
                        // Fall down.
                    }
                }

                initialValue().also { value ->
                    // On dev builds immediately try to serialize the
                    // initial value to make sure that it is parcelable
                    // and in other case crash during the dev process.
                    if (!isRelease) {
                        runCatching {
                            val serializedValue = serialize(json, value)
                            leBundleOf("_" to serializedValue)
                        }.getOrElse { e ->
                            val msg = "The provided as '$key' value must be Parcelable!"
                            throw IllegalArgumentException(msg, e)
                        }
                    }
                }
            }

            val sink = MutableStateFlow(value)
            val entry = Entry(
                sink = sink,
                serialize = serialize.partially1(json),
                deserialize = deserialize.partially1(json),
            ) as Entry<Any?, Any?>
            // Remember all the updates of the flow in the
            // persisted storage.
            if (storage is PersistedStorage.InDisk) {
                val flow = entry
                    .sink
                    .map {
                        serialize(json, it as T)
                    }
                storage.disk.link(key, flow)
            }
            entry
        }.sink.let {
            @Suppress("UNCHECKED_CAST")
            it as MutableStateFlow<T>
        }
    }

    override fun clearPersistedFlow(key: String) {
        synchronized(lock) {
            registry.remove(key)
        }
    }

    override fun persistedState(): LeBundle {
        val state = synchronized(lock) {
            registry
                .map { (key, entry) ->
                    val fullKey = getBundleKey(key)
                    val serializableValue = kotlin.run {
                        val rawValue = entry.sink.value
                        entry.serialize(rawValue)
                    }
                    fullKey to serializableValue
                }
                .toTypedArray()
        }
        return leBundleOf(*state)
    }
}
