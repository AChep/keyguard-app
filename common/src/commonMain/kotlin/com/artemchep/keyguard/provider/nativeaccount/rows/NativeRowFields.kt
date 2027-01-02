package com.artemchep.keyguard.provider.nativeaccount.rows

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCollection
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.codec.PayloadValue
import com.artemchep.keyguard.feature.nativeaccount.item.Shown
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.pass.FieldAnswers
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import kotlin.time.Instant

/**
 * Project a live item or a kept copy from its own answers and payloads. The person's
 * folder and favourite always come from the current private part, even for a copy.
 * The callers own the separate payload caches and decide when to clear them.
 */
internal class NativeRowFields(
    private val store: NativeAccountStore,
    private val mapping: NativeRowMapping,
    private val ids: ItemIds,
    private val organizationId: String?,
    private val openView: (Id) -> Map<String, PayloadValue>,
) {
    /** Record the view even when a different collection owns the visible cipher row. */
    fun recordView(
        key: ItemKey,
        context: NativeRowContext,
        rebuilding: Boolean,
    ): FieldAnswers? {
        val viewId = ids.view(checkNotNull(key.collection), key.item)
        val view = context.viewOf(ItemKey(store.person, viewId))
        val folder = view?.shownValue(FOLDER_ID, openView)?.value?.let(mapping::text)
        store.recordView(viewId, key, folder, rebuilding = rebuilding)
        return view
    }

    inline fun cipher(
        key: ItemKey,
        answer: FieldAnswers,
        view: FieldAnswers?,
        context: NativeRowContext,
        open: (Id) -> Map<String, PayloadValue>,
    ): BitwardenCipher? = if (answer.fields.values.any { it.field.pendingCut }) {
        // The cached cipher also feeds autofill, export, search and external clients.
        null
    } else {
        mapping.cipher(
            accountId = store.accountId,
            organizationId = organizationId,
            collection = checkNotNull(key.collection),
            item = key.item,
            values = answer.shownValues(open),
            view = view?.shownValues(openView).orEmpty(),
            folderShows = context.folderShows,
            revisionDate = answer.rowRevisionDate(context.timeOf, view),
        )
    }

    fun collection(
        collection: Id,
        rowId: String,
        answer: FieldAnswers?,
        timeOf: (Id) -> ULong?,
        readOnly: Boolean,
        open: (Id) -> Map<String, PayloadValue>,
    ): BitwardenCollection {
        val name = mapping.collectionName(
            collection = collection,
            name = answer?.shownValue(NAME, open)?.value?.let(mapping::text),
            shareable = organizationId != null,
        )
        val revisionDate = answer.rowRevisionDate(timeOf)
        return BitwardenCollection(
            accountId = store.accountId,
            collectionId = rowId,
            externalId = null,
            organizationId = organizationId,
            revisionDate = revisionDate,
            service = BitwardenService(
                remote = BitwardenService.Remote(id = rowId, revisionDate = revisionDate, deletedDate = null),
                version = BitwardenService.VERSION,
            ),
            name = name,
            hidePasswords = false,
            readOnly = readOnly,
        )
    }

    private companion object {
        val NAME = FieldPath("/name")
        val FOLDER_ID = FieldPath("/folderId")
    }
}

internal fun FieldAnswers.conflictingFields(): Int =
    fields.values.count { !it.field.pendingCut && it.field.alsoThere.isNotEmpty() }

internal inline fun FieldAnswers.shownValue(
    path: FieldPath,
    open: (Id) -> Map<String, PayloadValue>,
): PayloadValue? {
    val shown = fields[path]?.shown as? Shown.Value ?: return null
    return open(shown.entry)[path.value]
}

internal inline fun FieldAnswers.shownValues(open: (Id) -> Map<String, PayloadValue>): List<PayloadValue> =
    fields.mapNotNull { (path, field) ->
        val shown = field.shown as? Shown.Value ?: return@mapNotNull null
        open(shown.entry)[path.value]
    }

/** A deletion or a winner with a missing payload still contributes to the revision. */
internal fun FieldAnswers?.rowRevisionDate(
    timeOf: (Id) -> ULong?,
    view: FieldAnswers? = null,
): Instant {
    val winners = mutableSetOf<Id>()
    this?.fields?.values?.mapNotNullTo(winners) { it.field.winner }
    view?.fields?.values?.mapNotNullTo(winners) { it.field.winner }
    val latest = winners.maxOfOrNull { timeOf(it) ?: 0uL } ?: 0uL
    return Instant.fromEpochMilliseconds(latest.toLong())
}
