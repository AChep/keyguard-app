package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.AccountId

/**
 * Loads the pending login requests of the account from its
 * server again.
 */
interface RefreshAuthRequests : (AccountId) -> IO<Unit>
