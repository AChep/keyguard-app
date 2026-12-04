package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.AccountId

/**
 * Approves or denies a login request of the account. The answer
 * carries the user key, encrypted for the requesting device.
 */
interface RespondToAuthRequest : (AccountId, String, Boolean) -> IO<Unit>
