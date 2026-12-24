package com.artemchep.keyguard.feature.tfa.directory

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.service.twofa.TwoFaServiceInfo
import com.artemchep.keyguard.common.usecase.GetTwoFa
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.navigateToDetail
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.feature.servicedirectory.ServiceDirectoryListException
import com.artemchep.keyguard.feature.servicedirectory.ServiceDirectoryListState
import com.artemchep.keyguard.feature.servicedirectory.serviceDirectoryListStateProducer
import kotlinx.coroutines.flow.Flow
import org.koin.compose.currentKoinScope

@Composable
fun produceTwoFaServiceListState(
) = with(currentKoinScope()) {
    produceTwoFaServiceListState(
        getTwoFa = get(),
    )
}

@Composable
fun produceTwoFaServiceListState(
    getTwoFa: GetTwoFa,
): Loadable<ServiceDirectoryListState<TwoFaServiceInfo>> = produceScreenState(
    key = "tfa_service_list",
    initial = Loadable.Loading,
    args = arrayOf(),
) {
    twoFaServiceListStateProducer(
        getTwoFa = getTwoFa,
    )
}

suspend fun RememberStateFlowScope.twoFaServiceListStateProducer(
    getTwoFa: GetTwoFa,
): Flow<Loadable<ServiceDirectoryListState<TwoFaServiceInfo>>> = serviceDirectoryListStateProducer(
    source = getTwoFa(),
    nameOf = TwoFaServiceInfo::name,
    keyOf = TwoFaServiceInfo::name,
    faviconUrlOf = TwoFaServiceInfo::documentation,
    tag = "TwoFaServiceList",
    wrapError = { e ->
        ServiceDirectoryListException(
            msg = "Failed to get the 2fa service list!",
            cause = e,
        )
    },
    onClick = { model ->
        navigateToDetail(
            routerId = TwoFaServicesRoute.ROUTER_NAME,
            route = TwoFaServiceViewFullRoute(
                args = TwoFaServiceViewDialogRoute.Args(
                    model = model,
                ),
            ),
        )
    },
)
