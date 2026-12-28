package com.artemchep.keyguard.provider.nativeaccount.save

import com.artemchep.keyguard.common.exception.NativeItemChangedException
import com.artemchep.keyguard.common.exception.NativeItemConflictException
import com.artemchep.keyguard.common.exception.NativeSaveRefusedException
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeStrictJson
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject

// What the app's own writers need to hand a native account's rows to the save: which
// accounts are native, and what an answer that is not saved becomes.

/**
 * Of [accountIds], those of a native account, read from their tokens: one read for each
 * account. Include unsupported formats so other providers cannot write their rows.
 */
fun Database.nativeAccountIds(accountIds: Collection<String>): Set<String> = accountIds
    .toSet()
    .filterTo(mutableSetOf()) { accountId ->
        accountQueries.getByAccountId(accountId).executeAsOneOrNull()?.data_ is NativeAccountToken
    }

/** Of [cipherIds], those whose row is of a native account. */
fun Database.nativeCipherIds(cipherIds: Collection<String>): Set<String> =
    nativeItemsByAccount(cipherIds).values.flatten().toSet()

internal fun Database.nativeItemsByAccount(
    cipherIds: Collection<String>,
    checkAccount: (NativeAccountToken) -> Unit = {},
): Map<String, List<String>> {
    val owners = cipherIds.distinct().mapNotNull { id ->
        cipherQueries.getOwnerByCipherId(id).executeAsOneOrNull()?.let { it to id }
    }
    return owners.groupBy({ it.first }, { it.second }).filterKeys { accountId ->
        val token = accountQueries.getByAccountId(accountId).executeAsOneOrNull()?.data_ as? NativeAccountToken
        token?.let(checkAccount)
        token != null
    }
}

/**
 * The answer as saved; otherwise the error a screen shows for it, which its caller throws to
 * roll its transaction back: the item changed, it has values that are also there, or the
 * save is refused for a reason.
 */
fun NativeSaveAnswer.requireSaved(): NativeSaveAnswer.Saved = when (this) {
    is NativeSaveAnswer.Saved -> this

    is NativeSaveAnswer.HandedBack -> if (reasons.any { it is NativeHandBack.RowChanged }) {
        throw NativeItemChangedException()
    } else {
        throw NativeItemConflictException()
    }

    is NativeSaveAnswer.Refused -> throw NativeSaveRefusedException(reason)
}

/**
 * The changes of a folder [before] and [after] at the [pointers] its writer means: a part
 * whose value differs is set, one that is gone is deleted.
 */
fun nativeFolderChanges(
    before: BitwardenFolder,
    after: BitwardenFolder,
    pointers: Set<String>,
): List<NativePartChange> {
    val old = NativeStrictJson.encodeToJsonElement(BitwardenFolder.serializer(), before).jsonObject
    val new = NativeStrictJson.encodeToJsonElement(BitwardenFolder.serializer(), after).jsonObject
    return pointers.sorted().mapNotNull { pointer ->
        val member = pointer.removePrefix("/")
        val was = old[member]?.takeUnless { it is JsonNull }
        val now = new[member]?.takeUnless { it is JsonNull }
        when {
            now == was -> null
            now == null -> NativePartChange.Delete(pointer)
            else -> NativePartChange.Set(pointer, NativeStrictJson.encodeToString(now), whole = true)
        }
    }
}

/**
 * Writes what the device worked out of [rows], the rows its writer made, into the rows [saved] wrote:
 * a password's strength or a GPG key's metadata, by a save of its own that signs nothing. Dropped,
 * and nothing more, where a row moved on: it is a device's own. Called in the transaction that saved
 * [saved], under the lock ([NativeAccountSave.workedOutAfterSave]).
 */
fun NativeAccountSave.workedOutOf(
    database: Database,
    accountId: String,
    saved: NativeSaveAnswer.Saved,
    rows: Collection<BitwardenCipher>,
) {
    val workedOut = rows.mapNotNull { row ->
        val written = saved.rows.ciphers[row.cipherId]
            ?: return@mapNotNull null
        val strength = row.login?.passwordStrength
            ?.takeIf { it.password == written.row.login?.password }
            ?.takeIf { written.row.login?.passwordStrength == null }
        val metadata = row.gpgKey?.metadata
            ?.takeIf { written.row.gpgKey != null && written.row.gpgKey.metadata == null }
        if (strength == null && metadata == null) {
            return@mapNotNull null
        }
        NativeWorkedOut(
            cipherId = row.cipherId,
            revision = written.revision,
            passwordStrength = strength,
            gpgKeyMetadata = metadata,
        )
    }
    workedOutAfterSave(database, accountId, workedOut)
}
