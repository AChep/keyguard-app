package com.artemchep.keyguard.feature.authrequest

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.feature.loading.LoadingTask
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/**
 * The reloads asked by the user, see [AuthRequestState.onReload]. Each
 * runs the [load] in the screen scope; its result reaches the screen
 * through the repository, an error included.
 */
internal class AuthRequestManualReloads(
    scope: RememberStateFlowScope,
    private val load: IO<Unit>,
) {
    private val task = LoadingTask(
        translator = scope,
        scope = scope.screenScope,
    )

    fun reload() {
        task.execute(load)
    }

    fun toState(
        items: Flow<ImmutableList<AuthRequestItem>>,
    ): Flow<AuthRequestState> = combine(items, task.isExecutingFlow) { list, reloading ->
        AuthRequestState(
            items = Loadable.Ok(list),
            reloading = reloading,
            onReload = ::reload,
        )
    }
}
