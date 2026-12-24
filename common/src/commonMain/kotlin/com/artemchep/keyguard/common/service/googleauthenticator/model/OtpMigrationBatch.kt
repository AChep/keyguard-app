package com.artemchep.keyguard.common.service.googleauthenticator.model

import com.artemchep.keyguard.common.model.TotpToken

/**
 * The accounts of one Google Authenticator export QR code. A large export
 * is split into several codes that share a [batchId]; [batchIndex] is the
 * zero-based position of this code among [batchSize] codes.
 */
data class OtpMigrationBatch(
    val batchId: Int,
    val batchIndex: Int,
    val batchSize: Int,
    val entries: List<OtpMigrationEntry>,
    /**
     * The number of accounts in the code that Keyguard can't represent,
     * for example of an unknown one-time password type.
     */
    val unsupportedCount: Int = 0,
)

/**
 * One account of a Google Authenticator export.
 */
data class OtpMigrationEntry(
    val issuer: String?,
    val name: String?,
    /**
     * The account's one-time password. An account Keyguard can't
     * generate codes for is not an entry: it counts as unsupported.
     */
    val token: TotpToken,
    /**
     * The canonical Base32 secret of the [token]. Two entries
     * with the same secret are the same account.
     */
    val secret: String,
) {
    /**
     * The account as an `otpauth://` URI, ready to be stored in the
     * one-time password field of an item.
     */
    val uri: String get() = token.raw

    /**
     * The issuer, or the account name when there is no issuer.
     */
    val title: String? get() = issuer ?: name

    /**
     * The account name when the [title] is the issuer.
     */
    val text: String? get() = name?.takeIf { issuer != null }

    // Never print the secret.
    override fun toString(): String = "OtpMigrationEntry(issuer=$issuer, name=$name)"
}
