package com.artemchep.keyguard.feature.justdeleteme.directory

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.service.justdeleteme.JustDeleteMeServiceInfo
import com.artemchep.keyguard.feature.servicedirectory.ServiceDirectoryViewState
import com.artemchep.keyguard.feature.servicedirectory.produceServiceDirectoryViewState

@Composable
fun produceJustDeleteMeServiceViewState(
    args: JustDeleteMeServiceViewDialogRoute.Args,
): Loadable<ServiceDirectoryViewState<JustDeleteMeServiceInfo>> = produceServiceDirectoryViewState(
    key = "justdeleteme_service_view",
    model = args.justDeleteMe,
)
