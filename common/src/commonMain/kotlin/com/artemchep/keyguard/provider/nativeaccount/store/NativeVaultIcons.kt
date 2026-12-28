package com.artemchep.keyguard.provider.nativeaccount.store

import com.artemchep.keyguard.common.model.icon.AccountIcons
import com.artemchep.keyguard.common.model.icon.IconPng
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.VaultIconRecords
import com.artemchep.keyguard.feature.nativeaccount.give.RecordAnswer
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.Settings
import kotlin.io.encoding.Base64

/** A shared icon follows the latest owner decision, independently of person names and upgrades. */
internal class NativeVaultIcons(
    database: Database,
    private val store: NativeAccountStore,
    primitives: Primitives,
) {
    private val dao = database.nativeVaultIconQueries
    private val codec = VaultIconRecords(primitives)

    fun record(decision: Settings? = store.statements().vaultIcon): PublicBytes? {
        val expected = decision?.icon?.record ?: return null
        return dao.getByAccountId(store.accountId).executeAsOneOrNull()
            ?.takeIf { it.recordId.contentEquals(expected.toByteArray()) }
            ?.let { PublicBytes(it.bytes) }
    }

    private fun image(
        record: PublicBytes,
        id: Id,
    ) = codec.open(record, id)
        ?.let { Base64.encode(it) }?.takeIf(IconPng::isValid)

    /** Judge a whole delivery against one snapshot. An older authorized image is already obsolete. */
    fun take(
        records: List<PublicBytes>,
        deferred: Set<Id> = emptySet(),
        unreadableDecision: Boolean = false,
        accept: (RecordAnswer, Int) -> Boolean,
    ): Boolean {
        if (records.isEmpty()) return false
        val statements = store.statements()
        val known = statements.vaultIconChanges.mapNotNullTo(HashSet()) { it.icon?.record }
        val expected = statements.vaultIcon?.icon?.record
        var held = record(statements.vaultIcon) != null
        var saved = false
        for (record in records) {
            val id = codec.id(record)
            val answer = when {
                id !in known && id !in deferred && !unreadableDecision -> RecordAnswer.Refuse
                image(record, id) == null -> RecordAnswer.Refuse
                id !in known -> RecordAnswer.Waits
                id != expected || held -> RecordAnswer.Have
                else -> RecordAnswer.Keep
            }
            if (accept(answer, record.size) && answer == RecordAnswer.Keep) {
                dao.put(store.accountId, id.toByteArray(), record.toByteArray())
                held = true
                saved = true
            }
        }
        return saved
    }

    /** Called in the transaction projecting the profile, including when the record is still missing. */
    fun project(personal: String?): AccountIcons {
        if (store.account.type != AccountType.Shareable) return AccountIcons(personal)
        val decision = store.statements().vaultIcon
        val id = decision?.icon?.record
        val row = dao.getByAccountId(store.accountId).executeAsOneOrNull()
        val shared = if (row != null && id != null) image(PublicBytes(row.bytes), id) else null
        if (row != null && shared == null) dao.remove(store.accountId)
        return AccountIcons(
            personal = personal,
            shared = shared,
            sharedRevision = decision?.id?.toString(),
            sharedMissing = id != null && shared == null,
        )
    }
}
