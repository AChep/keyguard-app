package com.artemchep.keyguard.provider.bitwarden.usecase

import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.models.Group
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.AccountTask
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.keepass.rootGroupId
import com.artemchep.keyguard.common.usecase.SupervisorRead
import com.artemchep.keyguard.core.store.bitwarden.FileLocation
import com.artemchep.keyguard.core.store.bitwarden.KeePassToken
import com.artemchep.keyguard.data.Database
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

internal enum class KeePassRepair {
    Saved,
    SavedWithoutSync,
    WrongTarget,
    Busy,
    Stale,
    Cancelled,
    PermissionDenied,
}

/** The caller has already checked the location and opened the candidate read-only. */
internal suspend fun VaultDatabaseManager.commitKeePassRepair(
    expected: KeePassToken,
    candidate: KeePassToken,
    opened: KeePassDatabase,
    supervisor: SupervisorRead,
    confirmOriginal: suspend (String) -> Boolean,
    afterSave: suspend () -> Boolean,
    save: suspend Database.(KeePassToken) -> KeePassRepair,
): KeePassRepair {
    val root = opened.rootGroupId
    val updated = candidate.copy(database = candidate.database.copy(rootGroupId = root))

    val caller = currentCoroutineContext()
    suspend fun attempt(confirmed: Boolean): KeePassRepair? = withContext(NonCancellable) {
        val result = mutate("KeePassRepair") { vault ->
            val current = vault.accountQueries.getByAccountId(expected.id).executeAsOneOrNull()?.data_
            if (current != expected) return@mutate KeePassRepair.Stale
            if (AccountId(expected.id) in supervisor.get(AccountTask.SYNC).first()) return@mutate KeePassRepair.Busy
            val profileId = vault.profileQueries.getByAccountId(expected.id).executeAsOneOrNull()?.profileId
            if (!expected.verifiesRoot(profileId, root, allowUnpinned = true)) return@mutate KeePassRepair.WrongTarget
            if (!expected.verifiesRoot(profileId, root)) {
                if (vault.hasOtherOwner(expected.id, root)) return@mutate KeePassRepair.WrongTarget
                if (!confirmed && !vault.recognizesContents(expected.id, opened)) return@mutate null
            }
            caller.ensureActive()
            vault.save(updated)
        }.bind()
        if (result == KeePassRepair.Saved && !afterSave()) KeePassRepair.SavedWithoutSync else result
    }

    // Never hold the vault lock across a dialog. Repeat every account and identity check afterwards.
    attempt(confirmed = false)?.let { return it }
    caller.ensureActive()
    val name = opened.content.meta.name.ifBlank { expected.database.fileName }
    return if (confirmOriginal(name)) {
        checkNotNull(attempt(confirmed = true))
    } else {
        KeePassRepair.Cancelled
    }
}

internal fun Database.hasOtherOwner(
    accountId: String?,
    root: String,
): Boolean {
    val owner = profileQueries.getByProfileId(root).executeAsOneOrNull()?.accountId
    if (owner != null && owner != accountId) return true
    return accountQueries.get().executeAsList().any {
        val token = it.data_ as? KeePassToken
        token != null && token.id != accountId && token.database.rootGroupId == root
    }
}

/**
 * Older accounts may only have a local profile ID. Match all previously synced IDs by type.
 * Local-only edits provide no evidence. A partial match may be a legitimate external deletion,
 * so leave that decision to the user. An empty account has no local data to reconcile.
 */
private fun Database.recognizesContents(
    accountId: String,
    opened: KeePassDatabase,
): Boolean {
    val entries = cipherQueries.getByAccountId(accountId).executeAsList()
    val folders = folderQueries.getByAccountId(accountId).executeAsList()
    val entryIds = entries.mapNotNullTo(mutableSetOf()) { it.data_.service.remote?.id }
    val folderIds = folders.mapNotNullTo(mutableSetOf()) { it.data_.service.remote?.id }
    if (entryIds.isEmpty() && folderIds.isEmpty()) return entries.isEmpty() && folders.isEmpty()

    fun visit(group: Group) {
        group.entries.forEach { entryIds.remove(it.uuid.toString()) }
        group.groups.forEach {
            folderIds.remove(it.uuid.toString())
            visit(it)
        }
    }
    visit(opened.content.group)
    return entryIds.isEmpty() && folderIds.isEmpty()
}

/** Silent verification for operations without a confirmation dialog. */
internal fun Database.recognizesDatabase(
    expected: KeePassToken,
    opened: KeePassDatabase,
): Boolean {
    val root = opened.rootGroupId
    val profileId = profileQueries.getByAccountId(expected.id).executeAsOneOrNull()?.profileId
    if (expected.verifiesRoot(profileId, root)) return true
    // Old builds allowed multiple local profiles for the same database. On the
    // already linked file, a complete content match lets those profiles migrate.
    val legacyLocal = profileId == expected.id && expected.database.location is FileLocation.Local
    return expected.verifiesRoot(profileId, root, allowUnpinned = true) &&
        (legacyLocal || !hasOtherOwner(expected.id, root)) && recognizesContents(expected.id, opened)
}

/** A legacy local ID is not evidence that a replacement file belongs to this account. */
internal fun KeePassToken.verifiesRoot(
    profileId: String?,
    rootId: String,
    allowUnpinned: Boolean = false,
): Boolean {
    val known = listOfNotNull(database.rootGroupId, profileId?.takeUnless { it == id })
    return if (known.isEmpty()) allowUnpinned else known.all { it == rootId }
}
