package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.common.service.browser.ItemReceiveReview
import com.artemchep.keyguard.common.service.browser.ReceiveStage
import com.artemchep.keyguard.feature.navigation.ExitGuard
import com.artemchep.keyguard.feature.navigation.ExitReply
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.PersistedStorage
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.res.*
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** The editor may rebind rows, but the navigation bundle and the recoverable draft must never own them. */
internal class ReceivedItemEditor(
    private val parent: RememberStateFlowScope,
    private val review: ItemReceiveReview,
) : RememberStateFlowScope by parent {
    private val lock = SynchronizedObject()
    private val controls = mutableMapOf<String, MutableStateFlow<*>>()
    private var pendingExit: ExitReply? = null

    // A save may not outlive this editor or the unlocked vault.
    override val appScope get() = screenScope

    override fun interceptExit(callback: ExitGuard) {
        parent.interceptExit { reply ->
            if (review.live) {
                // A covered editor still needs the window's prompt. Withdraw it with this review.
                callback(object : ExitReply by reply {
                    override fun present(answer: (Boolean) -> Unit): Boolean {
                        pendingExit = reply
                        return reply.present { discard ->
                            pendingExit = null
                            answer(discard)
                        }
                    }
                })
            } else {
                reply(true)
            }
        }
    }

    override fun <T> mutablePersistedFlow(
        key: String,
        storage: PersistedStorage,
        initialValue: () -> T,
    ): MutableStateFlow<T> = control(key, initialValue)

    private fun <T> control(
        key: String,
        initialValue: () -> T,
    ): MutableStateFlow<T> = synchronized(lock) {
        @Suppress("UNCHECKED_CAST")
        controls.getOrPut(key) { MutableStateFlow(initialValue()) } as MutableStateFlow<T>
    }

    override fun <T, S> mutablePersistedFlow(
        key: String,
        storage: PersistedStorage,
        serialize: (Json, T) -> S,
        deserialize: (Json, S) -> T,
        initialValue: () -> T,
    ): MutableStateFlow<T> = control(key, initialValue)

    override fun clearPersistedFlow(key: String) {
        synchronized(lock) { controls.remove(key) }
    }

    suspend fun start(
        args: AddRoute.Args,
        dependencies: VaultEditorDependencies,
    ): Flow<Loadable<AddState>> {
        val pop = NavigationIntent.PopById(screenId, exclusive = false)
        val initial = withContext(Dispatchers.Main.immediate) {
            review.initialItem(translate(Res.string.item_receive_default_name), translate(Res.string.custom_field))
        }
        if (initial == null) {
            navigate(pop)
            return flowOf(Loadable.Loading)
        }
        screenScope.launch(Dispatchers.Main.immediate) {
            try {
                review.state.first { it.stage != ReceiveStage.RECEIVED }
                if (review.attached) navigate(pop)
            } finally {
                pendingExit?.invoke(false)
                review.close()
            }
        }
        val editor = buildVaultEditor(
            args.copy(type = initial.type),
            dependencies,
            initial,
            // Keep the ordinary account preference and cleanup of user-dropped files outside the transient controls.
            parent,
        )
        return combine(editor, review.state, review.canSave) { result, receipt, write ->
            val state = result.getOrNull()
            when {
                state == null || receipt.stage != ReceiveStage.RECEIVED -> Loadable.Loading
                !write -> Loadable.Ok(state.copy(onSave = null))
                else -> result
            }
        }
    }
}
