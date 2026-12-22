package com.artemchep.keyguard.feature.passkeys.directory

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.service.passkey.PassKeyServiceInfo
import com.artemchep.keyguard.common.usecase.GetPasskeys
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.navigateToDetail
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.feature.servicedirectory.ServiceDirectoryListException
import com.artemchep.keyguard.feature.servicedirectory.ServiceDirectoryListState
import com.artemchep.keyguard.feature.servicedirectory.serviceDirectoryListStateProducer
import kotlinx.coroutines.flow.Flow
import org.koin.compose.currentKoinScope

@Composable
fun producePasskeysListState(
) = with(currentKoinScope()) {
    producePasskeysListState(
        getPasskeys = get(),
    )
}

@Composable
fun producePasskeysListState(
    getPasskeys: GetPasskeys,
): Loadable<ServiceDirectoryListState<PassKeyServiceInfo>> = produceScreenState(
    key = "passkeys_service_list",
    initial = Loadable.Loading,
    args = arrayOf(),
) {
    passkeysServiceListStateProducer(
        getPasskeys = getPasskeys,
    )
}

suspend fun RememberStateFlowScope.passkeysServiceListStateProducer(
    getPasskeys: GetPasskeys,
): Flow<Loadable<ServiceDirectoryListState<PassKeyServiceInfo>>> = serviceDirectoryListStateProducer(
    source = getPasskeys(),
    nameOf = PassKeyServiceInfo::name,
    keyOf = PassKeyServiceInfo::id,
    faviconUrlOf = PassKeyServiceInfo::documentation,
    tag = "PasskeysServiceList",
    wrapError = { e ->
        ServiceDirectoryListException(
            msg = "Failed to get the passkeys list!",
            cause = e,
        )
    },
    onClick = { model ->
        navigateToDetail(
            routerId = PasskeysServicesRoute.ROUTER_NAME,
            route = PasskeysServiceViewFullRoute(
                args = PasskeysServiceViewDialogRoute.Args(
                    model = model,
                ),
            ),
        )
    },
)
