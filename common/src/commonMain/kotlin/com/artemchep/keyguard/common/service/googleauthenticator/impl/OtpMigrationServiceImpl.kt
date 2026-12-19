package com.artemchep.keyguard.common.service.googleauthenticator.impl

import arrow.core.Either
import arrow.core.flatMap
import com.artemchep.keyguard.common.model.TotpToken
import com.artemchep.keyguard.common.service.googleauthenticator.OtpMigrationService
import com.artemchep.keyguard.common.service.googleauthenticator.model.OtpMigrationBatch
import com.artemchep.keyguard.common.service.googleauthenticator.model.OtpMigrationEntry
import com.artemchep.keyguard.common.service.googleauthenticator.util.OtpMigrationConst
import com.artemchep.keyguard.common.service.googleauthenticator.util.OtpMigrationParser
import com.artemchep.keyguard.common.service.googleauthenticator.util.build
import com.artemchep.keyguard.common.service.imports.mapping.canonicalSecretOrNull
import com.artemchep.keyguard.common.service.text.Base32Service

class OtpMigrationServiceImpl(
    private val base32Service: Base32Service,
    private val otpMigrationParser: OtpMigrationParser,
) : OtpMigrationService {
    override fun handler(uri: String): OtpMigrationService? =
        this.takeIf { uri.startsWith(OtpMigrationConst.PREFIX, ignoreCase = true) }

    override fun parse(
        uri: String,
    ): Either<Throwable, OtpMigrationBatch> = otpMigrationParser.parse(uri)
        .flatMap { data ->
            Either.catch {
                val entries = data.otpParameters
                    .mapNotNull { params ->
                        val entryUri = params
                            .build(base32Service = base32Service)
                            .getOrNull()
                            ?: return@mapNotNull null
                        // Keyguard must be able to generate the codes,
                        // or the account would replace a working key
                        // with one that doesn't work.
                        val token = TotpToken.parse(entryUri)
                            .getOrNull()
                            ?: return@mapNotNull null
                        // The vault matches items by the same rule.
                        val secret = token.canonicalSecretOrNull()
                            ?: return@mapNotNull null
                        OtpMigrationEntry(
                            issuer = params.issuer?.takeIf(String::isNotBlank),
                            name = params.name?.takeIf(String::isNotBlank),
                            token = token,
                            secret = secret,
                        )
                    }
                OtpMigrationBatch(
                    batchId = data.batchId,
                    batchIndex = data.batchIndex,
                    batchSize = data.batchSize,
                    entries = entries,
                    unsupportedCount = data.otpParameters.size - entries.size,
                )
            }
        }
}
