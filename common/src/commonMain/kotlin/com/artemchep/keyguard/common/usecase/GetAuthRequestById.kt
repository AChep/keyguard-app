package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DAuthRequest

/**
 * Returns a login request of the account by its id.
 */
interface GetAuthRequestById : (AccountId, String) -> IO<DAuthRequest>
