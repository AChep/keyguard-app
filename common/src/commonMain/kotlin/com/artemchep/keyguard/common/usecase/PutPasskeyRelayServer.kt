package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.PasskeyRelayServer

interface PutPasskeyRelayServer : (PasskeyRelayServer) -> IO<Unit>
