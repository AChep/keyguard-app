package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.NetworkProxyConfig

interface PutNetworkProxy : (NetworkProxyConfig) -> IO<Unit>
