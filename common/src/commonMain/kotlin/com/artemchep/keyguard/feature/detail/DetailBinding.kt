package com.artemchep.keyguard.feature.detail

import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.whileCurrent
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.job

/**
 * One version of an open item and its access rules. Dialogs, native handlers and menus
 * can survive that version. Retire their authority before building the next one.
 *
 * Only observations belong to [liveScope]. A user operation that has already started
 * can finish in the session's app scope, and drag promises keep their screen lifetime.
 */
internal class DetailBinding(private val host: RememberStateFlowScope) : RememberStateFlowScope by host {
    private val lifetime = SupervisorJob(host.screenScope.coroutineContext.job)
    val liveScope = CoroutineScope(host.screenScope.coroutineContext + lifetime)

    val version = DetailVersion(lifetime)

    fun isCurrent(): Boolean = version.isCurrent

    fun retire() {
        version.retire()
        lifetime.cancel()
    }

    fun runIfCurrent(block: () -> Unit) {
        if (isCurrent()) block()
    }

    fun confirmations(factory: ConfirmationRouteFactory) = factory.whileCurrent(::isCurrent)

    override fun copier(): CopyText = host.copier().whileCurrent(::isCurrent)

    override fun navigate(intent: NavigationIntent) = runIfCurrent { host.navigate(intent) }

    override fun action(block: suspend () -> Unit) {
        if (isCurrent()) host.action { if (isCurrent()) block() }
    }
}

/**
 * Monitor the cheap selection even when the screen is covered by a prompt. The input
 * excludes optional decorations and other items. Cancellation of old work never holds
 * up revocation, and a return to an equal value creates a new binding.
 */
internal suspend fun <I, T> RememberStateFlowScope.bindDetail(
    inputs: Flow<I>,
    bind: DetailBinding.(I) -> T,
): StateFlow<T> {
    var previous: DetailBinding? = null
    return inputs
        .distinctUntilChanged()
        .map { input ->
            previous?.retire()
            val next = DetailBinding(this)
            previous = next
            next.bind(input)
        }.stateIn(screenScope)
}

/** Ephemeral identity for native reveal state and for suppressing stale, already built rows. */
class DetailVersion internal constructor(private val job: Job) {
    private val valid = MutableStateFlow(true)
    internal val active: StateFlow<Boolean> = valid
    val isCurrent: Boolean get() = valid.value && job.isActive

    internal fun retire() {
        valid.value = false
    }
}

/**
 * Clear previously displayed content immediately on revocation. A slow section of
 * the next revision must not leave the previous revision on screen while it loads.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun <T> Flow<T>.whileDetailCurrent(
    initial: T,
    version: (T) -> DetailVersion?,
): Flow<T> = flatMapLatest { state ->
    val owner = version(state) ?: return@flatMapLatest flowOf(state)
    owner.active.map { active -> if (active && owner.isCurrent) state else initial }
}.distinctUntilChanged()
