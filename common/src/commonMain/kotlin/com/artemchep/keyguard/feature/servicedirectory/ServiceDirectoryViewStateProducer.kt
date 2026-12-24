package com.artemchep.keyguard.feature.servicedirectory

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.navigatePopSelf
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** @param key follows the same rules as the key of [produceScreenState]. */
@Composable
internal fun <Model> produceServiceDirectoryViewState(
    key: String,
    model: Model,
): Loadable<ServiceDirectoryViewState<Model>> = produceScreenState(
    key = key,
    initial = Loadable.Loading,
) {
    serviceDirectoryViewStateProducer(
        model = model,
    )
}

internal fun <Model> RememberStateFlowScope.serviceDirectoryViewStateProducer(
    model: Model,
): Flow<Loadable<ServiceDirectoryViewState<Model>>> {
    val state = ServiceDirectoryViewState(
        model = model,
        onClose = {
            navigatePopSelf()
        },
    )
    return flowOf(Loadable.Ok(state))
}
