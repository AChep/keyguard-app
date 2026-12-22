package com.artemchep.keyguard.feature.passkeys.directory

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.service.passkey.PassKeyServiceInfo
import com.artemchep.keyguard.feature.servicedirectory.ServiceDirectoryViewState
import com.artemchep.keyguard.feature.servicedirectory.produceServiceDirectoryViewState

@Composable
fun producePasskeysServiceViewState(
    args: PasskeysServiceViewDialogRoute.Args,
): Loadable<ServiceDirectoryViewState<PassKeyServiceInfo>> = produceServiceDirectoryViewState(
    key = "passkeys_service_view",
    model = args.model,
)
