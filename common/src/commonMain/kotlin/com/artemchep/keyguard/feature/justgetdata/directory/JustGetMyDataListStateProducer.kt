package com.artemchep.keyguard.feature.justgetdata.directory

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.service.justgetmydata.JustGetMyDataService
import com.artemchep.keyguard.common.service.justgetmydata.JustGetMyDataServiceInfo
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.navigateToDetail
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.feature.servicedirectory.ServiceDirectoryListException
import com.artemchep.keyguard.feature.servicedirectory.ServiceDirectoryListState
import com.artemchep.keyguard.feature.servicedirectory.serviceDirectoryListStateProducer
import kotlinx.coroutines.flow.Flow
import org.koin.compose.currentKoinScope

@Composable
fun produceJustGetMyDataListState(
) = with(currentKoinScope()) {
    produceJustGetMyDataListState(
        justGetMyDataService = get(),
    )
}

@Composable
fun produceJustGetMyDataListState(
    justGetMyDataService: JustGetMyDataService,
): Loadable<ServiceDirectoryListState<JustGetMyDataServiceInfo>> = produceScreenState(
    key = "justgetmydata_list",
    initial = Loadable.Loading,
    args = arrayOf(),
) {
    justGetMyDataListStateProducer(
        justGetMyDataService = justGetMyDataService,
    )
}

suspend fun RememberStateFlowScope.justGetMyDataListStateProducer(
    justGetMyDataService: JustGetMyDataService,
): Flow<Loadable<ServiceDirectoryListState<JustGetMyDataServiceInfo>>> = serviceDirectoryListStateProducer(
    source = justGetMyDataService.get(),
    nameOf = JustGetMyDataServiceInfo::name,
    keyOf = JustGetMyDataServiceInfo::name,
    faviconUrlOf = JustGetMyDataServiceInfo::url,
    tag = "JustGetMyDataList",
    wrapError = { e ->
        ServiceDirectoryListException(
            msg = "Failed to get the just-get-my-data list!",
            cause = e,
        )
    },
    onClick = { model ->
        navigateToDetail(
            routerId = JustGetMyDataServicesRoute.ROUTER_NAME,
            route = JustGetMyDataViewFullRoute(
                args = JustGetMyDataViewDialogRoute.Args(
                    model = model,
                ),
            ),
        )
    },
)
