package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.account.AccountFormats
import com.artemchep.keyguard.feature.nativeaccount.codec.formatOf

/** Local mapping revision. A change requires rebuilding the derived rows, never rewriting signed objects. */
const val NATIVE_ACCOUNT_ROWS_MODEL = 2L

/** The stored format selects which accounts we can open. The signed minimum version governs writes. */
internal val NativeAccountToken.hasSupportedFormat: Boolean get() = AccountFormats.Current.canOpen(format)

internal fun Database.nativeAccountToken(accountId: String): NativeAccountToken? =
    (accountQueries.getByAccountId(accountId).executeAsOneOrNull()?.data_ as? NativeAccountToken)
        ?.takeIf { it.hasSupportedFormat }

internal fun Database.nativeAccountTokens(): List<NativeAccountToken> = accountQueries.get().executeAsList()
    .mapNotNull { (it.data_ as? NativeAccountToken)?.takeIf { token -> token.hasSupportedFormat } }

/** The caller has validated these signed objects before installation. */
internal fun installedFormat(bytes: ByteArray): ULong =
    requireNotNull(formatOf(bytes)).also { require(AccountFormats.Current.canOpen(it)) }

/**
 * Called only after the reader has accepted and verified these bytes. An unsupported level
 * here is an invariant violation and must abort the retaining transaction. Re-read the token
 * to preserve concurrent field changes.
 */
internal fun Database.requireNativeReader(
    accountId: String,
    bytes: ByteArray,
    formats: AccountFormats = AccountFormats.Current,
) {
    if (formats.readable.size == 1) return
    val required = requireNotNull(formatOf(bytes))
    if (required == formats.readable.first()) return
    val token = accountQueries.getByAccountId(accountId).executeAsOne().data_ as NativeAccountToken
    val level = formats.storageAfter(checkNotNull(token.format), required)
    if (level != token.format) accountQueries.insert(accountId = accountId, data = token.copy(format = level))
}
