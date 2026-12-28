package com.artemchep.keyguard.common.service.watchtower

import com.artemchep.keyguard.common.model.P2pGroupId
import com.artemchep.keyguard.common.util.toHex
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.p2psync.crypto.P2pCrypto
import com.artemchep.keyguard.feature.p2psync.crypto.P2pEncoding
import com.artemchep.keyguard.provider.keyguard.applink.appLinkMembershipOrNull

/**
 * A read belongs to one linked group, remote item, check and alert value. Local IDs vary
 * across devices. The value can be a password or private key, so only the link-specific
 * identifier travels. Keep the input format stable across builds.
 */
internal class WatchtowerSyncToken(
    private val groupKeyBase64: String,
    private val crypto: P2pCrypto,
) {
    companion object {
        const val SIZE_BYTES = 8
        private val DOMAIN = "keyguard/watchtower/read/v1".encodeToByteArray()

        fun forLink(
            database: Database,
            crypto: P2pCrypto,
        ): WatchtowerSyncToken? =
            database.appLinkMembershipOrNull()?.let { WatchtowerSyncToken(it.groupKeyBase64, crypto) }
    }

    /** Empty marks a local item already checked for a remote ID. It is never shared. */
    fun of(
        remoteId: String?,
        type: Long,
        value: String?,
    ): String {
        if (remoteId.isNullOrEmpty()) return ""
        val key = requireNotNull(P2pEncoding.base64UrlOrNull(groupKeyBase64))
        val input = buildString {
            append(remoteId.length)
            append(':')
            append(remoteId)
            append(type)
            append(if (value == null) '-' else '+')
            if (value != null) append(value)
        }.encodeToByteArray()
        return try {
            // Keep the HKDF context fixed in size even for large keys or lists of URIs.
            crypto.hkdfSha256(key, DOMAIN, crypto.sha256(input), SIZE_BYTES).toHex()
        } finally {
            input.fill(0)
            key.fill(0)
        }
    }
}

/** Called in the same transaction as the read, including when an upload first gives an item its token. */
internal fun Database.recordWatchtowerReads(
    cipherIds: Collection<String>,
    now: Long,
) {
    if (cipherIds.isEmpty()) return
    watchtowerThreatOwnReadQueries.importByIds(
        now = now,
        groupId = P2pGroupId.APP_LINK_ID,
        cipherIds = cipherIds,
    )
}
