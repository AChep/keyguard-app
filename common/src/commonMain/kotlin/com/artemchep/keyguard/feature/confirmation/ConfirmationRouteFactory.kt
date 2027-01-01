package com.artemchep.keyguard.feature.confirmation

import com.artemchep.keyguard.feature.navigation.DialogRouteForResult
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.feature.navigation.RouteForResult
import com.artemchep.keyguard.feature.navigation.registerRouteResultReceiver
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.suspendCancellableCoroutine

interface ConfirmationRouteFactory {
    fun create(
        args: ConfirmationRoute.Args,
    ): RouteForResult<ConfirmationResult>
}

object ConfirmationRouteFactoryDefault : ConfirmationRouteFactory {
    override fun create(
        args: ConfirmationRoute.Args,
    ): RouteForResult<ConfirmationResult> {
        return ConfirmationRoute(args = args)
    }
}

/** A confirmation for an item that was replaced or lost access is a dismissal. */
private class BoundConfirmationRouteFactory(
    delegate: ConfirmationRouteFactory,
    val isCurrent: () -> Boolean,
) : ConfirmationRouteFactory by delegate

internal fun ConfirmationRouteFactory.whileCurrent(
    isCurrent: () -> Boolean,
): ConfirmationRouteFactory = BoundConfirmationRouteFactory(this, isCurrent)

private val ConfirmationRouteFactory.isRetired: Boolean
    get() = this is BoundConfirmationRouteFactory && !isCurrent()

fun ConfirmationRouteFactory.registerRouteResultReceiver(
    args: ConfirmationRoute.Args,
    block: (ConfirmationResult) -> Unit,
): Route = registerPrompt(create(args), ConfirmationResult.Deny, null, block)

/** A prompt belongs to the same account or item as the action that opened it. */
internal suspend fun <T> RememberStateFlowScope.awaitPromptResult(
    factory: ConfirmationRouteFactory,
    dismissed: T,
    onUndelivered: ((T) -> Unit)? = null,
    create: () -> RouteForResult<T>,
): T = suspendCancellableCoroutine { continuation ->
    // A restored dialog can reply again through the original receiver.
    val delivered = atomic(false)
    val receive: (T) -> Unit = { result ->
        if (delivered.compareAndSet(expect = false, update = true)) {
            continuation.resume(result) { _, undelivered, _ -> onUndelivered?.invoke(undelivered) }
        } else {
            onUndelivered?.invoke(result)
        }
    }
    if (!factory.isRetired) {
        val route = factory.registerPrompt(create(), dismissed, onUndelivered, receive)
        navigate(NavigationIntent.NavigateToRoute(route))
    }
    // Retirement during preparation can drop the navigation. No dialog will resume this action.
    if (factory.isRetired) receive(dismissed)
}

private fun <T> ConfirmationRouteFactory.registerPrompt(
    route: RouteForResult<T>,
    dismissed: T,
    onUndelivered: ((T) -> Unit)?,
    block: (T) -> Unit,
): Route {
    val receive: (T) -> Unit = if (this is BoundConfirmationRouteFactory) {
        { result ->
            if (isCurrent()) {
                block(result)
            } else {
                // A rejected reply may own a temporary file from the picker.
                if (result != dismissed) onUndelivered?.invoke(result)
                block(dismissed)
            }
        }
    } else {
        block
    }
    return if (route is DialogRouteForResult<*>) {
        @Suppress("UNCHECKED_CAST")
        registerRouteResultReceiver(
            route = route as DialogRouteForResult<T>,
            block = receive,
        )
    } else {
        registerRouteResultReceiver(
            route = route,
            block = receive,
        )
    }
}
