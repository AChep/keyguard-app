package com.artemchep.keyguard.feature.justgetdata.directory

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.service.justgetmydata.JustGetMyDataServiceInfo
import com.artemchep.keyguard.feature.servicedirectory.ServiceDirectoryViewState
import com.artemchep.keyguard.feature.servicedirectory.produceServiceDirectoryViewState

@Composable
fun produceJustGetMyDataViewState(
    args: JustGetMyDataViewDialogRoute.Args,
): Loadable<ServiceDirectoryViewState<JustGetMyDataServiceInfo>> = produceServiceDirectoryViewState(
    key = "justgetmydata_view",
    model = args.model,
)
