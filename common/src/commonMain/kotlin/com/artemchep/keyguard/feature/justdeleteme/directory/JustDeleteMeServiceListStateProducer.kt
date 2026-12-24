package com.artemchep.keyguard.feature.justdeleteme.directory

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.service.justdeleteme.JustDeleteMeService
import com.artemchep.keyguard.common.service.justdeleteme.JustDeleteMeServiceInfo
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.navigateToDetail
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.feature.servicedirectory.ServiceDirectoryListException
import com.artemchep.keyguard.feature.servicedirectory.ServiceDirectoryListState
import com.artemchep.keyguard.feature.servicedirectory.serviceDirectoryListStateProducer
import kotlinx.coroutines.flow.Flow
import org.koin.compose.currentKoinScope

@Composable
fun produceJustDeleteMeServiceListState(
) = with(currentKoinScope()) {
    produceJustDeleteMeServiceListState(
        justDeleteMeService = get(),
    )
}

@Composable
fun produceJustDeleteMeServiceListState(
    justDeleteMeService: JustDeleteMeService,
): Loadable<ServiceDirectoryListState<JustDeleteMeServiceInfo>> = produceScreenState(
    key = "justdeleteme_service_list",
    initial = Loadable.Loading,
    args = arrayOf(),
) {
    justDeleteMeServiceListStateProducer(
        justDeleteMeService = justDeleteMeService,
    )
}

suspend fun RememberStateFlowScope.justDeleteMeServiceListStateProducer(
    justDeleteMeService: JustDeleteMeService,
): Flow<Loadable<ServiceDirectoryListState<JustDeleteMeServiceInfo>>> = serviceDirectoryListStateProducer(
    source = justDeleteMeService.get(),
    nameOf = JustDeleteMeServiceInfo::name,
    keyOf = JustDeleteMeServiceInfo::name,
    faviconUrlOf = JustDeleteMeServiceInfo::url,
    tag = "JustDeleteMeList",
    wrapError = { e ->
        ServiceDirectoryListException(
            msg = "Failed to get the just-delete-me list!",
            cause = e,
        )
    },
    onClick = { model ->
        navigateToDetail(
            routerId = JustDeleteMeServicesRoute.ROUTER_NAME,
            route = JustDeleteMeServiceViewFullRoute(
                args = JustDeleteMeServiceViewDialogRoute.Args(
                    justDeleteMe = model,
                ),
            ),
        )
    },
)
