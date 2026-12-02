package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DAuthRequest

/**
 * Returns the login requests of the account that wait for an answer
 * and have not expired.
 */
interface GetAuthRequests : (AccountId) -> IO<List<DAuthRequest>>
