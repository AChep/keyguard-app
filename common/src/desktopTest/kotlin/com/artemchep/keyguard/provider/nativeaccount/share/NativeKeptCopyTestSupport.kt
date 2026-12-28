@file:Suppress("TooManyFunctions") // What the tests of kept copies read off a device.

package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCollection
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.keep.KeptCopy
import com.artemchep.keyguard.feature.nativeaccount.keep.MergedCopy
import com.artemchep.keyguard.feature.nativeaccount.keep.mergedCopy
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeKeptCopies
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeKeptCopyDiscard
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeKeptIds
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeClockPass
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeMailboxFetch
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.TestMail
import com.artemchep.keyguard.provider.nativeaccount.sync.leftItems
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlinx.coroutines.runBlocking
import kotlin.test.assertEquals
import kotlin.time.Instant

/** TEST ONLY: the ids [this] device works out for a kept copy's rows, under its own secret. */
internal val SyncDevice.keptIds: NativeKeptIds get() = NativeKeptIds.of(primitives, token)

/**
 * TEST ONLY: the id of the row of [item] of the kept copy of [collection] on [this] device, its
 * `collection` row where [item] is null, as the table that maps a copy's rows keeps it.
 */
internal fun SyncDevice.keptRowId(
    collection: Id,
    item: Id?,
): String? = rows(
    "SELECT rowId FROM nativeCopyRow WHERE accountId = ? AND collection = x'$collection' AND " +
        (if (item == null) "item IS NULL" else "item = x'$item'"),
    1,
).singleOrNull()

/** TEST ONLY: the id of the `collection` row of the kept copy of [collection] on [this] device. */
internal fun SyncDevice.keptCollectionId(collection: Id): String? = keptRowId(collection, item = null)

/** TEST ONLY: every copy [this] device fixed of [collection], as stored. */
internal fun SyncDevice.copiesOf(collection: Id): List<KeptCopy> =
    locked { NativeKeptCopies(it, store()).copiesOf(collection) }

/** TEST ONLY: the merged copy of [collection] on [this] device, from what is stored. */
internal fun SyncDevice.mergedOf(collection: Id): MergedCopy = mergedCopy(copiesOf(collection))

/** TEST ONLY: how many copies [this] device keeps, of any collection. */
internal fun SyncDevice.copyCount(): Int =
    rows("SELECT count(*) FROM nativeCopy WHERE accountId = ?", 1).single().toInt()

/** TEST ONLY: the `cipher` rows of [this] device whose collection row is [collectionId], by cipher id. */
internal fun SyncDevice.rowsIn(collectionId: String): Map<String, BitwardenCipher> = locked { database ->
    database.cipherQueries.getByAccountId(accountId).executeAsList()
        .filter { it.data_.collectionIds == setOf(collectionId) }
        .associate { it.cipherId to it.data_ }
}

/** TEST ONLY: the rows of the collection [collection] as [this] device reads it. */
internal fun SyncDevice.readRows(collection: Id): Map<String, BitwardenCipher> = rowsIn(collection.toString())

/** TEST ONLY: the rows of the kept copy of [collection] on [this] device. */
internal fun SyncDevice.keptRows(collection: Id): Map<String, BitwardenCipher> =
    keptCollectionId(collection)?.let(::rowsIn).orEmpty()

/** TEST ONLY: the `collection` row of [id] on [this] device. */
internal fun SyncDevice.collectionRow(id: String): BitwardenCollection? = locked { database ->
    database.collectionQueries.getByCollectionId(id).executeAsOneOrNull()?.takeIf { it.accountId == accountId }?.data_
}

/** TEST ONLY: the row of the kept copy of [collection] that is of the item [cipherId] of the collection. */
internal fun SyncDevice.keptRowOf(
    collection: Id,
    cipherId: String,
): BitwardenCipher? = keptRowId(collection, checkNotNull(ItemIds.item(cipherId)))?.let(::cipher)?.data_

/** TEST ONLY: the pass by the clock on [this] device at [at], in a transaction of its own; what it erased. */
internal fun SyncDevice.clockPass(at: Instant): Set<Id> = locked { database ->
    database.transactionWithResult { NativeClockPass(primitives).run(database, store(), at) }
}.also { checkAgainstRebuild() }

/** TEST ONLY: discards the kept copy of [collection] on [this] device, as the app's command does. */
internal fun SyncDevice.discardCopy(collection: Id): Boolean = runBlocking {
    NativeKeptCopyDiscard(manager, testNativeCrypto, clock, blobs)(accountId, collection).bind()
}.also { checkAgainstRebuild() }

/**
 * TEST ONLY: what [giver] leaves [receiver] in the mailbox now, fetched by [receiver] through the
 * app's round: how a device that is no longer active hears of its removal.
 */
internal fun byMailbox(
    giver: SyncDevice,
    receiver: SyncDevice,
) = runBlocking {
    val mail = TestMail()
    mail.put(giver, receiver, leftItems(giver, receiver))
    NativeMailboxFetch(receiver.manager, receiver.primitives, receiver.sessions, receiver.clock)
        .round(receiver.accountId, mail.mailbox, mail.ticket, mail.limits)
}.also { receiver.checkAgainstRebuild() }

/** TEST ONLY: the ids of the statements in [bundle]. */
internal fun SyncDevice.statementsIn(bundle: Bundle): Set<Id> = bundle.statements.mapNotNullTo(mutableSetOf()) {
    (Statements(primitives).read(it.toByteArray()) as? Read.Ok)?.value?.id
}

/** TEST ONLY: the payloads of [entries] on [this] device: hex id to "state|bytes length". */
internal fun SyncDevice.payloadsOf(entries: Collection<Id>): Map<Id, String> = entries.associateWith { entry ->
    rows(
        "SELECT state, length(bytes) FROM nativePayload WHERE accountId = ? AND entryId = x'$entry'",
        2,
    ).singleOrNull() ?: "none"
}

/** TEST ONLY: the entries of [this] device's item [cipherId] of [collection]. */
internal fun SyncDevice.entriesOf(
    collection: Id,
    cipherId: String,
): Set<Id> = rows(
    "SELECT hex(entryId) FROM nativeEntry WHERE accountId = ? AND collection = x'$collection' " +
        "AND item = x'${checkNotNull(ItemIds.item(cipherId))}'",
    1,
).mapTo(mutableSetOf(), Id::parseHex)

/**
 * TEST ONLY: [kept], a row of the kept copy of [collection] on [this] device, holds what
 * [original], the row of the collection as the device read it, held: field for field, but for
 * the ids of its own, which are those the table maps.
 */
internal fun SyncDevice.assertKeptAs(
    collection: Id,
    original: BitwardenCipher,
    kept: BitwardenCipher?,
) {
    val ids = keptIds
    val item = checkNotNull(ItemIds.item(original.cipherId))
    checkNotNull(kept) { "The copy has no row of ${original.name}." }
    assertEquals(keptRowId(collection, item), kept.cipherId)
    assertEquals(setOf(keptCollectionId(collection)), kept.collectionIds)
    assertEquals(kept.cipherId, kept.service.remote?.id)
    val attachments = original.attachments.map { attachment ->
        (attachment as BitwardenCipher.Attachment.Remote).copy(id = ids.attachment(collection, item, attachment.id))
    }
    assertEquals(attachments, kept.attachments)
    val back = kept.copy(
        cipherId = original.cipherId,
        collectionIds = original.collectionIds,
        service = original.service,
        attachments = original.attachments,
    )
    assertEquals(original, back, "The copy's row of ${original.name} is not the row it had.")
}
