package com.artemchep.keyguard.provider.nativeaccount.host

import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.Planned
import com.artemchep.keyguard.feature.nativeaccount.write.StatementRefusal
import com.artemchep.keyguard.feature.nativeaccount.write.hostKindRefusal
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore

/**
 * A collection as it was when the host was asked to delete it: its name, its items as they were
 * written, and who reads it. The command deletes it only if it still is so. The mark lives only
 * for the duration of the confirmation, and holds a hash of each item, not what is in it.
 */
@ConsistentCopyVisibility
data class NativeCollectionDeleteMark internal constructor(
    private val collection: Id,
    private val name: String?,
    private val items: Map<String, Int>,
    private val readers: List<Id>,
) {
    override fun toString(): String = "NativeCollectionDeleteMark"
}

/**
 * What deleting [collection] for good takes away, for a screen to show before the host approves
 * it. It holds no secret.
 *
 * @property mark of all of this: the command takes it, and deletes nothing where it changed.
 * @property name the collection's name, where the device has one.
 * @property items how many items the app shows in it, those in the trash not among them.
 * @property trashed how many more are in the trash.
 * @property mayKeep the guests who read it now, sorted: each of their devices may keep a
 * read-only copy of what it holds. The host keeps none.
 */
data class NativeCollectionDeletePreview(
    val collection: Id,
    val mark: NativeCollectionDeleteMark,
    val name: String?,
    val items: Int,
    val trashed: Int,
    val mayKeep: List<Id>,
)

/** What asking for the preview of a collection's deletion gives. */
sealed interface NativeCollectionDeletePreviewAnswer {
    data class Ready(val preview: NativeCollectionDeletePreview) : NativeCollectionDeletePreviewAnswer

    /** The account is not there, or another build made it. */
    data object NoAccount : NativeCollectionDeletePreviewAnswer

    /** Nothing would be signed, for [reason]. */
    data class Refused(val reason: StatementRefusal) : NativeCollectionDeletePreviewAnswer
}

/** The preview of a `collectionDelete` of [collection], by what [store] holds inside the caller's transaction. */
internal fun collectionDeletePreview(
    database: Database,
    store: NativeAccountStore,
    collection: Id,
): Planned<NativeCollectionDeletePreview> {
    val state = store.giverState().state
    val refusal = hostKindRefusal(store.statements(), inPrivate = true)
        ?: StatementRefusal.NoSuchCollection.takeIf { collection !in state.collections }
    if (refusal != null) return Planned.Refused(refusal)

    val items = database.cipherQueries.getByAccountId(store.accountId).executeAsList()
        .map { it.data_ }
        .filter { collection.toString() in it.collectionIds }
    val name = store.collectionName(database, collection)
    val readers = state.access.keys
        .filter { it.collection == collection && it.person != store.account.host }
        .map { it.person }
        .sorted()
    val hashes = items.associate { it.cipherId to it.hashCode() }
    return Planned.Ready(
        NativeCollectionDeletePreview(
            collection = collection,
            mark = NativeCollectionDeleteMark(collection, name, hashes, readers),
            name = name,
            items = items.count { it.deletedDate == null },
            trashed = items.count { it.deletedDate != null },
            mayKeep = readers,
        ),
    )
}
