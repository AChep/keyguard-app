package com.artemchep.keyguard.core.store.bitwarden

import arrow.optics.optics
import com.artemchep.keyguard.provider.bitwarden.entity.CipherTypeEntity
import com.artemchep.keyguard.provider.bitwarden.entity.SendTypeEntity
import kotlin.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
@optics
data class BitwardenMeta(
    /**
     * Id of the bitwarden account, generated on
     * login.
     */
    val accountId: String,
    // common
    val lastSyncTimestamp: Instant? = null,
    val lastSyncResult: LastSyncResult? = null,
    val lastServerRevisionDate: String? = null,
    val lastSyncServiceVersion: Int? = null,
    /**
     * The [KNOWN_TYPES_VERSION] of the last successful sync, or `null`
     * if no sync has stored it yet.
     */
    val lastSyncKnownTypesVersion: Int? = null,
    /** Provider-specific data from the last successful sync. */
    val providerData: ProviderData? = null,
) {
    companion object {
        /**
         * Identifies the set of cipher and Send types that Keyguard
         * understands. It changes whenever a type is added to
         * [CipherTypeEntity] or [SendTypeEntity], so the next sync is a full
         * one and brings in the items of that type that the server did not
         * change.
         *
         * Unlike [BitwardenService.VERSION], it does not overwrite the
         * local items.
         */
        val KNOWN_TYPES_VERSION: Int = listOf(
            CipherTypeEntity.entries.map { it.int }.sorted(),
            SendTypeEntity.entries.map { it.int }.sorted(),
        ).hashCode()
    }

    @Serializable
    sealed interface ProviderData {
        @Serializable
        @SerialName("keepass")
        data class KeePass(
            /** Encrypted KDBX file size, if reported by the storage backend. */
            val databaseSizeBytes: Long? = null,
        ) : ProviderData
    }

    @Serializable
    sealed interface LastSyncResult {
        @Serializable
        @SerialName("success")
        data object Success : LastSyncResult

        @Serializable
        @SerialName("failure")
        data class Failure(
            val timestamp: Instant,
            val reason: String? = null,
            /**
             * `true` if you should ask user to authenticate to use
             * this account, `false` otherwise.
             */
            val requiresAuthentication: Boolean = false,
            val requiresFileAccess: Boolean = false,
            val causeCode: String? = null,
        ) : LastSyncResult
    }
}
