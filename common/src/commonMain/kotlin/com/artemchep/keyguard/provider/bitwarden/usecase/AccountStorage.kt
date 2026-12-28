package com.artemchep.keyguard.provider.bitwarden.usecase

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToOne
import app.cash.sqldelight.coroutines.mapToOneOrNull
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.keepass.isKeePassAttachmentUrl
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetSends
import com.artemchep.keyguard.core.store.bitwarden.BitwardenMeta
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/** Files visible in the local vault. The server's quota and free space cannot be inferred from them. */
internal data class AccountStorage(
    val attachments: Files,
    val trash: Files,
    val sends: Files,
    val organizations: Map<String, Files>,
    val offline: Files,
    val largest: List<File>,
    val type: AccountType,
    val databaseBytes: Long? = null,
) {
    val total = attachments + trash + sends

    data class Files(
        val count: Int = 0,
        val bytes: Long = 0,
        val unknown: Int = 0,
    ) {
        operator fun plus(other: Files) = Files(count + other.count, bytes + other.bytes, unknown + other.unknown)
    }

    enum class Kind { Attachment, Trash, Send }

    data class File(
        val kind: Kind,
        val ownerId: String,
        val fileId: String,
        val name: String,
        val bytes: Long,
    )
}

private const val LARGEST_FILE_COUNT = 5

internal suspend fun accountStorageUsage(
    accountId: String,
    type: AccountType,
    db: VaultDatabaseManager,
    getCiphers: GetCiphers,
    getSends: GetSends,
    includeLargest: Boolean,
): Flow<AccountStorage> {
    val vault = db.get().bind()
    val offline = vault.attachmentOfflineQueries.getStoredSize(accountId)
        .asFlow()
        .mapToOne(Dispatchers.IO)
        .map { AccountStorage.Files(it.files.toInt(), it.bytes?.toLong() ?: 0L) }
        .distinctUntilChanged()
    val sends = if (type.capabilities.supportsSends) getSends() else flowOf(emptyList())
    val usage = combine(getCiphers(), sends, offline) { ciphers, sent, copies ->
        accountStorage(accountId, ciphers, sent, copies, includeLargest, type)
    }.distinctUntilChanged().flowOn(Dispatchers.Default)
    if (type != AccountType.KEEPASS) return usage

    val size = vault.metaQueries.getByAccountId(accountId)
        .asFlow()
        .mapToOneOrNull(Dispatchers.IO)
        .map { (it?.data_?.providerData as? BitwardenMeta.ProviderData.KeePass)?.databaseSizeBytes }
        .distinctUntilChanged()
    return usage.combine(size) { storage, bytes -> storage.copy(databaseBytes = bytes) }
}

internal fun accountStorage(
    accountId: String,
    ciphers: List<DSecret>,
    sends: List<DSend>,
    offline: AccountStorage.Files,
    includeLargest: Boolean,
    type: AccountType,
): AccountStorage {
    val totals = StorageTotals(includeLargest)
    val entries = ciphers.asSequence().filter { it.accountId == accountId && !it.service.deleted }
    when (type) {
        AccountType.NATIVE -> error("Native accounts use NativeStorageUsage")
        AccountType.KEEPASS -> {
            // References share a binary. Only attribute it to Trash when no live entry uses it.
            val seen = mutableSetOf<String>()
            entries.filter { it.deletedDate == null }.forEach { totals.add(it, seen) }
            entries.filter { it.deletedDate != null }.forEach { totals.add(it, seen) }
        }
        AccountType.BITWARDEN -> {
            entries.forEach { totals.add(it) }
            for (send in sends) {
                if (send.accountId == accountId && !send.service.deleted) totals.add(send)
            }
        }
    }
    return totals.result(offline, type)
}

private class StorageTotals(private val includeLargest: Boolean) {
    private var attachments = AccountStorage.Files()
    private var trash = AccountStorage.Files()
    private var sent = AccountStorage.Files()
    private val organizations = mutableMapOf<String, AccountStorage.Files>()
    private val largest = mutableListOf<AccountStorage.File>()

    fun add(cipher: DSecret, seen: MutableSet<String>? = null) {
        val organization = cipher.organizationId
        val kind = if (cipher.deletedDate == null) AccountStorage.Kind.Attachment else AccountStorage.Kind.Trash
        for (file in cipher.attachments) {
            if (file !is DSecret.Attachment.Remote || (seen != null && file.alreadyCounted(seen))) continue
            if (organization != null) {
                val previous = organizations[organization] ?: AccountStorage.Files()
                organizations[organization] = previous.add(file.size)
            } else {
                if (kind == AccountStorage.Kind.Trash) trash = trash.add(file.size)
                else attachments = attachments.add(file.size)
                if (includeLargest) {
                    val name = if (cipher.reprompt) cipher.name else file.fileName.ifBlank { cipher.name }
                    rank(kind, cipher.id, file.id, name, file.size)
                }
            }
        }
    }

    private fun DSecret.Attachment.Remote.alreadyCounted(seen: MutableSet<String>): Boolean {
        val reference = url ?: return false
        return reference.isKeePassAttachmentUrl() && !seen.add(reference)
    }

    fun add(send: DSend) {
        // Expiration and scheduled deletion are independent of whether the file still exists.
        val file = send.file ?: return
        if (send.type != DSend.Type.File || send.service.remote == null || file.pendingUpload) return
        sent = sent.add(file.size)
        if (includeLargest && file.size != null) {
            rank(AccountStorage.Kind.Send, send.id, file.id, file.fileName.ifBlank { send.name }, file.size)
        }
    }

    private fun AccountStorage.Files.add(size: Long?) = if (size == null || size < 0L) {
        copy(count = count + 1, unknown = unknown + 1)
    } else {
        copy(count = count + 1, bytes = bytes + size)
    }

    // Keep only the top few files, even in accounts with thousands of attachments.
    private fun rank(kind: AccountStorage.Kind, ownerId: String, fileId: String, name: String, bytes: Long) {
        if (bytes < 0L) return
        val index = largest.indexOfFirst { it.bytes < bytes }.takeIf { it >= 0 } ?: largest.size
        if (index < LARGEST_FILE_COUNT) {
            largest.add(index, AccountStorage.File(kind, ownerId, fileId, name, bytes))
            if (largest.size > LARGEST_FILE_COUNT) largest.removeAt(LARGEST_FILE_COUNT)
        }
    }

    fun result(offline: AccountStorage.Files, type: AccountType) =
        AccountStorage(attachments, trash, sent, organizations, offline, largest, type)
}
