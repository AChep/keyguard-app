package com.artemchep.keyguard.common.service.imports.impl.googleauthenticator

import com.artemchep.keyguard.common.service.googleauthenticator.model.OtpMigrationEntry
import com.artemchep.keyguard.common.service.imports.ImportPlan
import com.artemchep.keyguard.common.service.imports.impl.ImportPlanBuilder
import com.artemchep.keyguard.common.service.imports.impl.login
import com.artemchep.keyguard.common.service.imports.mapping.ImportedItemMeta
import kotlin.time.Instant

private const val SOURCE_NAME = "Google Authenticator"

/**
 * Plans one login per Google Authenticator account: named after the
 * issuer, with the account name as the username.
 */
internal fun otpMigrationImportPlan(
    entries: List<OtpMigrationEntry>,
    now: Instant,
): ImportPlan {
    val builder = ImportPlanBuilder(
        source = ImportPlan.Source(
            displayName = SOURCE_NAME,
        ),
    )
    entries.forEach { entry ->
        val meta = ImportedItemMeta(
            now = now,
            title = entry.title,
        )
        builder.login(
            meta = meta,
            username = entry.name,
            password = null,
            totp = entry.uri,
        )
    }
    return builder.build()
}
