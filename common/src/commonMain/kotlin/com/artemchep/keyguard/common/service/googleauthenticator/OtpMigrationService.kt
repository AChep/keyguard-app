package com.artemchep.keyguard.common.service.googleauthenticator

import arrow.core.Either
import com.artemchep.keyguard.common.service.googleauthenticator.model.OtpMigrationBatch

interface OtpMigrationService {
    /**
     * Returns a migrations service to use, or
     * `null` if there no tool to use.
     */
    fun handler(uri: String): OtpMigrationService?

    /**
     * Reads every account of a Google Authenticator
     * export QR code.
     */
    fun parse(uri: String): Either<Throwable, OtpMigrationBatch>
}
