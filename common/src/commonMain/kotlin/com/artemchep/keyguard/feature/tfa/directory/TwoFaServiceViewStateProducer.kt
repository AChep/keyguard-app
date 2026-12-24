package com.artemchep.keyguard.feature.tfa.directory

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.service.twofa.TwoFaServiceInfo
import com.artemchep.keyguard.feature.servicedirectory.ServiceDirectoryViewState
import com.artemchep.keyguard.feature.servicedirectory.produceServiceDirectoryViewState

@Composable
fun produceTwoFaServiceViewState(
    args: TwoFaServiceViewDialogRoute.Args,
): Loadable<ServiceDirectoryViewState<TwoFaServiceInfo>> = produceServiceDirectoryViewState(
    key = "tfa_service_view",
    model = args.model,
)
