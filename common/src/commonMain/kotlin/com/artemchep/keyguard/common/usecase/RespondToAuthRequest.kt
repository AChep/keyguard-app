package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.DAuthRequest

/**
 * Approves or denies the login request the user was shown. An
 * approval encrypts the user key to the public key of that request,
 * and fails if the server no longer reports it as pending with the
 * same key.
 */
interface RespondToAuthRequest : (DAuthRequest, Boolean) -> IO<Unit>
