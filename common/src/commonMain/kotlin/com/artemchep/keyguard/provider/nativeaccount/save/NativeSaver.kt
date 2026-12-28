@file:Suppress("ReturnCount") // A save stops at the first reason it writes nothing.

package com.artemchep.keyguard.provider.nativeaccount.save

import app.cash.sqldelight.TransactionCallbacks
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.model.icon.IconPng
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.data.bitwarden.Cipher
import com.artemchep.keyguard.feature.nativeaccount.account.AccountFormats
import com.artemchep.keyguard.feature.nativeaccount.account.IMPLEMENTED_VERSION
import com.artemchep.keyguard.feature.nativeaccount.body.AttachmentValue
import com.artemchep.keyguard.feature.nativeaccount.body.Bodies
import com.artemchep.keyguard.feature.nativeaccount.body.BodyLayout
import com.artemchep.keyguard.feature.nativeaccount.body.BodyNames
import com.artemchep.keyguard.feature.nativeaccount.body.ElementIds
import com.artemchep.keyguard.feature.nativeaccount.body.FormatNames
import com.artemchep.keyguard.feature.nativeaccount.body.HeldOrder
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.body.JsonPointer
import com.artemchep.keyguard.feature.nativeaccount.body.ListLayout
import com.artemchep.keyguard.feature.nativeaccount.body.PathKind
import com.artemchep.keyguard.feature.nativeaccount.body.sameJson
import com.artemchep.keyguard.feature.nativeaccount.body.userOrder
import com.artemchep.keyguard.feature.nativeaccount.body.writeOver
import com.artemchep.keyguard.feature.nativeaccount.codec.BlobRef
import com.artemchep.keyguard.feature.nativeaccount.codec.PayloadValue
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.SigningKey
import com.artemchep.keyguard.feature.nativeaccount.item.Shown
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.pass.FieldAnswers
import com.artemchep.keyguard.feature.nativeaccount.pass.answerItem
import com.artemchep.keyguard.feature.nativeaccount.write.ChangeRequest
import com.artemchep.keyguard.feature.nativeaccount.write.EntryWriter
import com.artemchep.keyguard.feature.nativeaccount.write.FinishRefusal
import com.artemchep.keyguard.feature.nativeaccount.write.Finished
import com.artemchep.keyguard.feature.nativeaccount.write.WriteKey
import com.artemchep.keyguard.feature.nativeaccount.write.WritePlace
import com.artemchep.keyguard.feature.nativeaccount.write.WritePlan
import com.artemchep.keyguard.feature.nativeaccount.write.WriteRefusal
import com.artemchep.keyguard.feature.nativeaccount.write.WriteValue
import com.artemchep.keyguard.feature.nativeaccount.write.planChange
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeSealedBlob
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobStoredSize
import com.artemchep.keyguard.provider.nativeaccount.crypto.nativeSigningKey
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeKeptCopies
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeKeptIds
import com.artemchep.keyguard.provider.nativeaccount.nativeAccountToken
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountPass
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeRowsWritten
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeStored
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeStrictJson
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeWireElements
import com.artemchep.keyguard.provider.nativeaccount.rows.PassQuestions
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeBlobState
import com.artemchep.keyguard.provider.nativeaccount.store.NativeStatementSnapshots
import com.artemchep.keyguard.provider.nativeaccount.store.within
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.io.encoding.Base64
import kotlin.time.Instant

/**
 * The save: the one way in for every change this
 * device makes to a native account. It is given changes, never a row to store, and runs inside
 * one database transaction, which the caller opens under the vault's lock: all of a save is
 * written, or none.
 *
 * 1. Are the rows the ones read? A row written since, or gone, hands the save back.
 * 2. Was everything shown? A part it changes that has values also there, which its writer did
 *    not show, hands it back.
 * 3. May this device write them? The protocol module's plan answers; a refusal refuses the
 *    whole save. Nothing is queued.
 * 4. Ids: a new element of a list gets its id now, and an order of the same save can name it.
 * 5. Sign: the item's parts become one entry in its collection and the view's one in the
 *    private part, split where the writer says, at the device's clock, naming what a change
 *    names as the item stands in the transaction. The entries are stored as they are, held
 *    as entries of their chain with their payloads: a save never loads the account.
 * 6. Write: a pass takes them, and writes the rows made from what changed.
 *
 * `time` is the device's clock at the save, one for the whole save, as it is: a change names
 * every entry it replaces, so it wins over them whatever their `time`, and a clock that is
 * behind loses only a tie with a change it did not see. It is never raised
 * to a later `time` it names: a clock set ahead would then carry on into every later change.
 *
 * A save writes only what [format] names: a member it lacks is left out,
 * and a kind, an enum's value or an alert's type it does not list refuses the save, as
 * [NativeRefusal.NotInFormat]. A value copied as the account holds it is not checked.
 *
 * @param format a test may narrow the names of one writer to simulate a newer model.
 * @param snapshots the vault's statement snapshots: a save inside a transaction it is given
 * takes the statements from them. What it writes it keeps to itself.
 */
class NativeSaver(
    private val primitives: Primitives,
    format: FormatNames? = null,
    private val snapshots: NativeStatementSnapshots? = null,
) {
    private val ids = ItemIds(primitives)
    private val writer = EntryWriter(primitives)
    private val layouts = AccountFormats.WriterNames.mapValues { (version, names) ->
        Layouts(format?.takeIf { it.version.toULong() == version } ?: names)
    }

    private inner class Layouts(val format: FormatNames) {
        val itemLayout = BodyLayout.collectionItem(format)
        val viewLayout = BodyLayout.view(format)
        val folderLayout = BodyLayout.folder(format)
        val accountLayout = BodyLayout.account(format)
        val items = Bodies(itemLayout, ids)
        val views = Bodies(viewLayout, ids)
        val folders = Bodies(folderLayout, ids)
    }

    /** Saves [save] to the account [accountId] at [now], in one transaction of its own. */
    fun save(
        database: Database,
        accountId: String,
        save: NativeSave,
        now: Instant,
    ): NativeSaveAnswer = database.transactionWithResult {
        val answer = saveIn(database, accountId, save, now, this)
        if (answer !is NativeSaveAnswer.Saved) rollback(answer)
        answer
    }

    /**
     * Saves [save] inside the transaction its caller opened under the vault's lock, and opens
     * none of its own. Where the answer is not [NativeSaveAnswer.Saved] some of it may be
     * written: the caller rolls its whole transaction back, by throwing. A rollback here would
     * end the caller's transaction as well, and SQLDelight tells the caller nothing of it.
     * Given that [transaction], the save takes the statements from the vault's snapshots.
     */
    fun saveIn(
        database: Database,
        accountId: String,
        save: NativeSave,
        now: Instant,
        transaction: TransactionCallbacks? = null,
    ): NativeSaveAnswer = Saving(database, accountId, now, transaction, save.onCipherFailure).run(save)

    /**
     * The values of the row [cipherId] of the account [accountId] at the paths that a later
     * build of format 1 could have added as parts, as the account holds
     * them: what a copy of the row into another native account carries as they are
     * ([NativeChange.NewItem.carried]). Empty where the account or the row is gone. Reads in
     * the caller's transaction, and writes nothing.
     */
    fun laterParts(
        database: Database,
        accountId: String,
        cipherId: String,
    ): Map<String, String> = Saving(database, accountId, Instant.fromEpochMilliseconds(0)).laterParts(cipherId)

    /**
     * Writes what the device worked out, [workedOut], into its row, signing nothing: dropped, and
     * handed back, where the row was written since its revision or holds another password or key
     * than the one it was worked out from. Refused on a device that has stopped, whose rows stay
     * as they are, and for a kept copy's row, which is read-only and written from the copy alone.
     */
    fun saveWorkedOut(
        database: Database,
        accountId: String,
        workedOut: NativeWorkedOut,
    ): NativeSaveAnswer = database.transactionWithResult {
        val token = database.nativeAccountToken(accountId)
            ?: return@transactionWithResult refused(NativeRefusal.NoAccount)
        val store = storeOf(database, token, this)
        if (store.isStopped()) return@transactionWithResult refused(NativeRefusal.Stopped)
        writeWorkedOut(database, store, workedOut)
    }

    /**
     * [saveWorkedOut] of each of [workedOut], in order, in the transaction of a save of the
     * account [accountId] that this device just saved: one store for all of them, and no second
     * look at whether the device has stopped, which that save refused ([saveIn]). The caller
     * holds the lock, and rolls nothing back on what is handed back or refused.
     */
    fun saveWorkedOutAfterSave(
        database: Database,
        accountId: String,
        workedOut: List<NativeWorkedOut>,
    ): List<NativeSaveAnswer> {
        if (workedOut.isEmpty()) return emptyList()
        return database.transactionWithResult {
            val token = database.nativeAccountToken(accountId)
                ?: return@transactionWithResult workedOut.map { refused(NativeRefusal.NoAccount) }
            val store = storeOf(database, token, this)
            workedOut.map { writeWorkedOut(database, store, it) }
        }
    }

    /**
     * The store of [token] for a save: inside [transaction], where there is one, it takes the
     * statements from the vault's snapshots. A read outside one stays plain.
     */
    private fun storeOf(
        database: Database,
        token: NativeAccountToken,
        transaction: TransactionCallbacks?,
    ) = NativeAccountStore(database, token, primitives, shared = transaction?.let { snapshots?.within(it) })

    /** [saveWorkedOut] of [workedOut] with [store], once the device is known not to have stopped. */
    private fun writeWorkedOut(
        database: Database,
        store: NativeAccountStore,
        workedOut: NativeWorkedOut,
    ): NativeSaveAnswer {
        val accountId = store.accountId
        // A kept copy's row is read-only, written from the copy alone.
        if (database.nativeCopyQueries.getRow(accountId, workedOut.cipherId).executeAsOneOrNull() != null) {
            return refused(NativeRefusal.NoEdit, workedOut.cipherId)
        }
        val handedBack = NativeSaveAnswer.HandedBack(
            listOf(NativeHandBack.RowChanged(NativeRowKind.Cipher, workedOut.cipherId)),
        )
        val current = database.cipherQueries.getByCipherId(workedOut.cipherId).executeAsOneOrNull()
            ?.takeIf { it.accountId == accountId && it.dataRevCounter == workedOut.revision }
            ?: return handedBack
        val row = current.data_
        val strength = workedOut.passwordStrength
        val metadata = workedOut.gpgKeyMetadata
        val login = row.login
        val gpgKey = row.gpgKey
        val fits = (strength == null || (login?.password != null && strength.password == login.password)) &&
            (metadata == null || gpgKey != null)
        if (!fits) return handedBack
        val updated = row.copy(
            login = login?.let { if (strength != null) it.copy(passwordStrength = strength) else it },
            gpgKey = gpgKey?.let { if (metadata != null) it.copy(metadata = metadata) else it },
        )
        val revision = store.drawRevision()
        database.cipherQueries.insertWithRevision(
            folderId = updated.folderId,
            data = updated,
            updatedAt = updated.revisionDate,
            revision = revision,
            accountId = accountId,
            cipherId = updated.cipherId,
        )
        val written = NativeRowsWritten()
        written.recordCipher(updated, revision)
        return NativeSaveAnswer.Saved(written, emptyList())
    }

    /**
     * The changes to one item at one place, as they will be signed: a body cut into parts by
     * [layout], whose values have the shapes [names] gives.
     */
    private class ItemWrite(
        val place: WritePlace,
        val key: ItemKey,
        val layout: BodyLayout,
        val names: BodyNames,
        val kind: NativeRowKind,
        val rowId: String,
    ) {
        var shown = true
        val set = linkedMapOf<String, String>()
        val deleted = linkedSetOf<String>()

        /** The orders the user put, written once every other change of the save is known. */
        val orders = mutableListOf<Pair<ListLayout, List<String>>>()

        var answer: FieldAnswers? = null

        val isEmpty: Boolean get() = set.isEmpty() && deleted.isEmpty()
    }

    /** What the account holds at a part. */
    private sealed interface Held {
        /** No value: no entry wins the part, or the one that wins deletes it. */
        data object None : Held

        /** A value the device does not hold, or cannot open. */
        data object NotHeld : Held

        class Value(val json: String) : Held {
            override fun toString(): String = "Held.Value"
        }
    }

    /** Stops a refused or handed-back save so the caller can roll it back and return [answer]. */
    private class Stop(val answer: NativeSaveAnswer) : RuntimeException("The save was stopped.")

    @Suppress("TooManyFunctions", "LargeClass") // One function for each kind of change, and the steps.
    private inner class Saving(
        private val database: Database,
        private val accountId: String,
        private val now: Instant,
        /** The transaction a save runs in; none for a read such as [laterParts], which stays plain. */
        private val transaction: TransactionCallbacks? = null,
        private val onCipherFailure: ((String) -> Unit)? = null,
    ) {
        private val time: ULong = now.toEpochMilliseconds().toULong()
        private lateinit var store: NativeAccountStore
        private lateinit var schema: Layouts
        private val format get() = schema.format
        private val itemLayout get() = schema.itemLayout
        private val viewLayout get() = schema.viewLayout
        private val folderLayout get() = schema.folderLayout
        private val items get() = schema.items
        private val views get() = schema.views
        private val folders get() = schema.folders
        private val keptCopies by lazy(LazyThreadSafetyMode.NONE) { NativeKeptCopies(database, store) }
        private val writes = linkedMapOf<ItemKey, ItemWrite>()

        // A bulk import can introduce hundreds of blobs. Remember the first
        // claim instead of parsing every other item's fields for each file.
        private val blobClaims = mutableMapOf<Id, Pair<ItemKey, String>>()
        private val opened = mutableMapOf<Id, List<PayloadValue>?>()

        /** The values of the payloads of a kept copy, opened once for the save. */
        private val keptOpened = mutableMapOf<Id, List<PayloadValue>?>()

        /** The ids of the rows of the kept copies, where a copy of one of their items is made. */
        private val keptIds: NativeKeptIds by lazy { store.keptIds() }

        /** The rows this save makes: a new item, a copy, a new folder. Each must show after the pass. */
        private val newRows = mutableListOf<Pair<NativeRowKind, String>>()

        /**
         * A refusal found while the changes were read that comes after the hand-backs: a value
         * that is not held, a blob of another item.
         */
        private var later: NativeSaveAnswer.Refused? = null

        fun laterParts(cipherId: String): Map<String, String> {
            val token = database.nativeAccountToken(accountId) ?: return emptyMap()
            store = NativeAccountStore(database, token, primitives)
            // This read-only path also runs below the account minimum.
            schema = layouts[store.minimumVersion()] ?: layouts.getValue(IMPLEMENTED_VERSION)
            val (_, source) = try {
                cipherOf(cipherId)
            } catch (_: Stop) {
                return emptyMap()
            }
            val kept = isKept(cipherId)
            val answer = try {
                if (kept) keptAnswer(source) else answerItem(store, source)
            } catch (_: Stop) {
                return emptyMap()
            }
            if (answer.fields.values.any { it.field.pendingCut }) return emptyMap()
            return answer.fields.keys
                .map { it.value }
                .filter(itemLayout::isLaterPart)
                .sorted()
                .mapNotNull { path ->
                    val value = if (kept) {
                        keptValue(checkNotNull(source.collection), answer, path)
                    } else {
                        heldValue(answer, path)
                    }
                    value?.let { path to it }
                }
                .toMap()
        }

        fun run(save: NativeSave): NativeSaveAnswer {
            val token = database.nativeAccountToken(accountId) ?: return refused(NativeRefusal.NoAccount)
            store = storeOf(database, token, transaction)
            // Every save on a device that has stopped is refused, one with nothing in it too.
            if (store.isStopped()) return refused(NativeRefusal.Stopped)
            // And on a build below the account's minimum version, by the state now.
            val writing = AccountFormats.Current.writer(store.minimumVersion())
            schema = writing?.let(layouts::get) ?: return refused(NativeRefusal.BelowMinimum)
            // 1. Are the rows the ones read?
            val stale = save.reads.filterNot(::isCurrent)
            if (stale.isNotEmpty()) {
                return NativeSaveAnswer.HandedBack(stale.map { NativeHandBack.RowChanged(it.kind, it.id) })
            }
            try {
                save.changes.forEach { change ->
                    forCipher((change as? NativeChange.NewItem)?.row?.cipherId) { resolve(change) }
                }
                writes.values.forEach { write -> forCipher(write.cipherId) { writeOrders(write) } }
                writes.values.forEach { write -> forCipher(write.cipherId) { checkBlobs(write) } }
            } catch (stop: Stop) {
                return stop.answer
            }
            // 2. Was everything shown?
            val unseen = writes.values.filter { !it.shown }.mapNotNull(::alsoThere)
            if (unseen.isNotEmpty()) return NativeSaveAnswer.HandedBack(unseen)
            later?.let { return it }
            val answer = write(token)
            if (answer !is NativeSaveAnswer.Saved) return answer
            // A new row must show: an id the account deleted for good passes "no row has
            // this id", and its entries are signed and hidden at once.
            newRows.firstOrNull { (kind, id) -> !rowShows(kind, id) }
                ?.let { (_, id) -> return refused(NativeRefusal.RowExists, id) }
            return answer
        }

        private val ItemWrite.cipherId get() = rowId.takeIf { kind == NativeRowKind.Cipher }

        // An account or collection refusal can surface on the first item even when
        // nothing about that item caused it. Never attribute those to a row.
        private inline fun <T> forCipher(
            id: String?,
            block: () -> T,
        ): T {
            if (id == null || onCipherFailure == null) return block()
            return runCatchingNonFatal(block).onFailure { error ->
                val answer = (error as? Stop)?.answer
                if (answer == null || (answer is NativeSaveAnswer.Refused && answer.reason in ITEM_REFUSALS)) {
                    onCipherFailure(id)
                }
            }.getOrThrow()
        }

        private fun rowShows(
            kind: NativeRowKind,
            id: String,
        ): Boolean = when (kind) {
            NativeRowKind.Cipher -> cipherRow(id) != null

            NativeRowKind.Folder -> database.folderQueries.getByFolderId(id).executeAsOneOrNull()
                ?.takeIf { it.accountId == accountId } != null

            NativeRowKind.Collection -> true

            NativeRowKind.Account -> id == accountId
        }

        // ------------------------------------------------------------ step 1

        private fun isCurrent(read: NativeRead): Boolean = when (read.kind) {
            NativeRowKind.Cipher -> database.cipherQueries.getByCipherId(read.id).executeAsOneOrNull()
                ?.let { it.accountId == accountId && it.dataRevCounter == read.revision }

            NativeRowKind.Folder -> database.folderQueries.getByFolderId(read.id).executeAsOneOrNull()
                ?.let { it.accountId == accountId && it.revision == read.revision }

            NativeRowKind.Account -> false // The private metadata item has no user-editable row revision.

            NativeRowKind.Collection -> database.collectionQueries.getByCollectionId(read.id).executeAsOneOrNull()
                ?.let { it.accountId == accountId && it.revision == read.revision }
        } == true

        // ------------------------------------------------------------ the changes

        private fun resolve(change: NativeChange) {
            when (change) {
                is NativeChange.PersonalIcon -> personalIcon(change)

                is NativeChange.NewItem -> newItem(change)

                is NativeChange.Parts -> {
                    val (row, key) = cipherOf(change.cipherId)
                    // The item's parts of a kept copy are never written.
                    if (isKept(change.cipherId)) stop(NativeRefusal.NoEdit, change.cipherId)
                    applyParts(itemWrite(key, row, change.shown), change.parts)
                }

                is NativeChange.Rows -> rows(change)

                is NativeChange.Copy -> copy(change)

                is NativeChange.View -> {
                    val (row, key) = cipherOf(change.cipherId)
                    applyParts(viewWrite(key, row, change.shown), change.parts)
                }

                is NativeChange.NewFolder -> newFolder(change.folder)

                is NativeChange.Folder -> {
                    folderOf(change.folderId)
                    applyParts(folderWrite(change.folderId, change.shown), change.parts)
                }

                is NativeChange.DeleteFolder -> deleteFolder(change)

                is NativeChange.CollectionName -> collectionName(change)
            }
        }

        private fun newItem(change: NativeChange.NewItem) {
            val row = change.row
            val item = newId(row.cipherId)
            if (database.cipherQueries.getByCipherId(row.cipherId).executeAsOneOrNull() != null) {
                stop(NativeRefusal.RowExists, row.cipherId)
            }
            if (row.attachments.any { it !is BitwardenCipher.Attachment.Remote }) {
                stop(NativeRefusal.FileNotSealed, row.cipherId)
            }
            val collection = collectionFor(change.collection)
            val key = ItemKey(collection, item)
            val body = NativeStrictJson.encodeToJsonElement(BitwardenCipher.serializer(), row).jsonObject
            // Before its parts: a kind's object outside the format is no part either.
            checkKind(body)
            val parts = items.parts(NativeWireElements.bodyToWire(body), collection, item, time)
            parts.unnamed.firstOrNull()?.let { stop(NativeRefusal.NotAPart, it) }
            val write = itemWrite(key, row.cipherId)
            newRows += NativeRowKind.Cipher to row.cipherId
            parts.parts.forEach { name(write, it.path, written(write, it.path, it.value)) }
            change.carried.forEach { (path, value) ->
                if (!itemLayout.isLaterPart(path)) stop(NativeRefusal.NotAPart, path)
                name(write, path, value)
            }
            newView(key, row.cipherId, row)
        }

        /** Refuses the kind at `/type` of [body] where the format does not list it. */
        private fun checkKind(body: JsonObject) {
            val kind = (body[TYPE.removePrefix("/")] as? JsonPrimitive)?.content
            if (kind == null || kind !in format.item.kinds) stop(NativeRefusal.NotInFormat, TYPE)
        }

        /**
         * Refuses an ignored alert of [row] whose type the format does not list, where [meant]
         * takes its part: it has no part, and would be lost.
         */
        private fun checkAlerts(
            row: BitwardenCipher,
            meant: (String) -> Boolean = { true },
        ) {
            val alerts = viewBody(row, defaults = false)[IGNORED_ALERTS.removePrefix("/")] as? JsonObject
            alerts?.keys
                ?.map { type -> JsonPointer.write(listOf(IGNORED_ALERTS.removePrefix("/"), type)) }
                ?.firstOrNull { path -> path !in format.view.parts && meant(path) }
                ?.let { stop(NativeRefusal.NotInFormat, it) }
        }

        /** The person's view of the new item [key], [cipherId], from the members of [row] that are theirs. */
        private fun newView(
            key: ItemKey,
            cipherId: String,
            row: BitwardenCipher,
        ) {
            checkAlerts(row)
            val view = views.parts(viewBody(row, defaults = false), checkNotNull(key.collection), key.item, time)
            if (view.parts.isNotEmpty()) {
                val viewWrite = viewWrite(key, cipherId, shown = true)
                view.parts.forEach { name(viewWrite, it.path, written(viewWrite, it.path, it.value)) }
            }
        }

        private fun rows(change: NativeChange.Rows) {
            val (row, key) = cipherOf(change.after.cipherId)
            val collection = checkNotNull(key.collection)
            val viewScope = change.parts.flatMap(::viewPaths).toSet()
            val itemScope = change.parts - change.parts.filter { viewPaths(it).isNotEmpty() }.toSet()
            val body = { cipher: BitwardenCipher ->
                NativeWireElements.bodyToWire(
                    NativeStrictJson.encodeToJsonElement(BitwardenCipher.serializer(), cipher).jsonObject,
                )
            }
            val after = body(change.after)
            // Before the parts are checked: a kind's object outside the format is no part either.
            if (TYPE in itemScope) checkKind(after)
            // An alert's type outside the format has no part of the view, so it would be lost.
            checkAlerts(change.after) { path -> IGNORED_ALERTS in change.parts || path in change.parts }
            itemScope.firstOrNull { pointer ->
                itemLayout.classify(pointer) !is PathKind.Part && itemLayout.lists.none { it.pointer == pointer }
            }?.let { stop(NativeRefusal.NotAPart, it) }
            val itemChange = items.change(
                before = body(change.before),
                after = after,
                scope = itemScope,
                ordered = change.ordered,
                item = key.item,
                collection = collection,
                time = time,
            )
            // The item's parts of a kept copy are never written; the person's view is.
            val itemChanges = itemChange.deleted.isNotEmpty() || itemChange.set.isNotEmpty()
            if (itemChanges && isKept(change.after.cipherId)) stop(NativeRefusal.NoEdit, change.after.cipherId)
            val write = itemWrite(key, row, change.shown)
            itemChange.deleted.forEach { delete(write, it) }
            itemChange.set.forEach { value ->
                val kind = itemLayout.classify(value.path)
                if (kind is PathKind.Order) {
                    val user = (NativeValueModel.parse(value.value) as? JsonArray).orEmpty()
                        .mapNotNull { (it as? JsonPrimitive)?.content }
                    write.orders += kind.list to user
                } else {
                    set(write, value.path, value.value, whole = false)
                }
            }
            if (viewScope.isEmpty()) return
            val viewChange = views.change(
                before = viewBody(change.before, defaults = true),
                after = viewBody(change.after, defaults = true),
                scope = viewScope,
                ordered = emptySet(),
                item = ids.view(collection, key.item),
                collection = collection,
                time = time,
            )
            val viewWrite = viewWrite(key, row, change.shown)
            viewChange.deleted.forEach { delete(viewWrite, it) }
            viewChange.set.forEach { set(viewWrite, it.path, it.value, whole = false) }
        }

        /** The parts of the person's view [pointer] means; none where it is not of the view. */
        private fun viewPaths(pointer: String): List<String> = when (pointer) {
            FAVORITE, FOLDER_ID -> listOf(pointer)
            IGNORED_ALERTS -> format.view.parts.keys.filter { it.startsWith("$IGNORED_ALERTS/") }
            else -> listOf(pointer).filter { it.startsWith("$IGNORED_ALERTS/") }
        }

        private fun copy(change: NativeChange.Copy) {
            val (_, source) = cipherOf(change.cipherId)
            val item = newId(change.newCipherId)
            if (database.cipherQueries.getByCipherId(change.newCipherId).executeAsOneOrNull() != null) {
                stop(NativeRefusal.RowExists, change.newCipherId)
            }
            val collection = change.collection?.let(::collectionFor) ?: checkNotNull(source.collection)
            // A kept copy's row: its values are the merged copy's, opened from what the copies hold.
            val kept = isKept(change.cipherId)
            val answer = if (kept) keptAnswer(source) else answerItem(store, source)
            if (answer.fields.values.any { it.field.pendingCut }) stop(NativeRefusal.ValueNotHeld)
            val key = ItemKey(collection, item)
            val write = itemWrite(key, change.newCipherId)
            newRows += NativeRowKind.Cipher to change.newCipherId
            val given = change.parts.filterIsInstance<NativePartChange.Set>().map { it.path }.toSet()
            val sealed = if (kept) keptAttachments(source, answer, change.attachments) else change.attachments
            val valueOf: (String) -> String? = if (kept) {
                { path -> keptValue(checkNotNull(source.collection), answer, path) }
            } else {
                { path -> heldValue(answer, path) }
            }
            copiedValues(answer, key, sealed, valueOf)
                .filterKeys { it !in given }
                .forEach { (path, value) -> name(write, path, value) }
            applyParts(write, change.parts)
            change.view?.let { view -> newView(key, change.newCipherId, view) }
        }

        /**
         * The values of [answer] as the copy [copy] holds them: each value that shows, as the
         * account holds it, its elements with ids of the copy and each order in them; never
         * `/copies` nor `/movedFrom`. A path this build does not know is copied as it is where a
         * later build of format 1 could have added it as a part, and not otherwise: the ids it
         * holds could not be told. An attachment is the one [sealed] gives for its element, its
         * file sealed again into a blob of the copy's own; one it does not give names the blob of
         * the item, which the save refuses.
         */
        private fun copiedValues(
            answer: FieldAnswers,
            copy: ItemKey,
            sealed: Map<String, NativeSealedBlob>,
            /** The value at a path of [answer]: the account's, or a kept copy's. */
            valueOf: (String) -> String? = { path -> heldValue(answer, path) },
        ): Map<String, String> {
            val values = linkedMapOf<String, String>()
            val newIds = mutableMapOf<Pair<ListLayout, String>, String>()
            val orders = mutableListOf<Pair<ListLayout, String>>()
            answer.fields.keys.sortedBy { it.value }.forEach { path ->
                val value = valueOf(path.value) ?: return@forEach
                val kind = itemLayout.classify(path.value)
                when {
                    isNeverCopied(kind, path.value) -> Unit

                    kind is PathKind.Part -> values[path.value] = value

                    kind is PathKind.Element -> copiedId(kind.list, kind.id, value, copy)?.let { id ->
                        newIds[kind.list to kind.id] = id
                        val blob = sealed[kind.id].takeIf { kind.list.pointer == ATTACHMENTS }
                        values[kind.list.element(id)] = blob?.let { resealed(value, it) } ?: value
                    }

                    kind is PathKind.Order -> orders += kind.list to value

                    itemLayout.isLaterPart(path.value) -> values[path.value] = value
                }
            }
            orders.forEach { (list, value) ->
                val order = orderIds(value).orEmpty().mapNotNull { newIds[list to it] }.distinct()
                if (order.isNotEmpty()) {
                    values[list.pointer] = NativeValueModel.text(JsonArray(order.map(::JsonPrimitive)))
                }
            }
            return values
        }

        /** `true` for `/copies`, its elements and `/movedFrom`, which a copy never takes. */
        private fun isNeverCopied(
            kind: PathKind,
            path: String,
        ): Boolean {
            val list = (kind as? PathKind.Element)?.list ?: (kind as? PathKind.Order)?.list
            return list?.pointer == COPIES || path == MOVED_FROM
        }

        /**
         * The attachment [value] as the account holds it, naming [blob], its file sealed again
         * under a new key: every other member goes along. Null where it is not an object.
         */
        private fun resealed(
            value: String,
            blob: NativeSealedBlob,
        ): String? {
            val element = NativeValueModel.parse(value) as? JsonObject ?: return null
            val members = element + mapOf(
                AttachmentValue.BLOB to JsonPrimitive(blob.id.toString()),
                AttachmentValue.KEY to JsonPrimitive(blob.keyHex),
            )
            return NativeValueModel.text(JsonObject(members))
        }

        /** The id an element of a copy gets in the new item. */
        private fun copiedId(
            list: ListLayout,
            id: String,
            value: String,
            copy: ItemKey,
        ): String? = when (list.ids) {
            ElementIds.Drawn -> ids.drawn(time)

            ElementIds.Link -> id

            ElementIds.Tag -> elementMember(list, value)
                ?.let { name -> ids.tag(checkNotNull(copy.collection), copy.item, name) }
        }

        private fun personalIcon(change: NativeChange.PersonalIcon) {
            val write = write(
                WritePlace.PrivatePart,
                ItemKey(store.person, ItemIds.CollectionItem),
                schema.accountLayout,
                format.account,
                NativeRowKind.Account,
                accountId,
            )
            write.shown = true
            val path = FormatNames.ACCOUNT_ICON
            // The profile may still be awaiting a rebuild or the winning payload.
            val previous = when (val current = held(write, path)) {
                Held.None -> null

                Held.NotHeld -> stop(NativeRefusal.ValueNotHeld, path)

                is Held.Value -> (NativeValueModel.parse(current.json) as? JsonPrimitive)
                    ?.takeIf { it.isString }?.content?.takeIf(IconPng::isValid)
            }
            if (previous != change.previous) {
                val reason = NativeHandBack.RowChanged(NativeRowKind.Account, accountId)
                throw Stop(NativeSaveAnswer.HandedBack(listOf(reason)))
            }
            val png = change.png
            if (png == null) delete(write, path) else name(write, path, NativeValueModel.text(JsonPrimitive(png)))
        }

        private fun newFolder(folder: BitwardenFolder) {
            val item = newId(folder.folderId)
            if (database.folderQueries.getByFolderId(folder.folderId).executeAsOneOrNull() != null) {
                stop(NativeRefusal.RowExists, folder.folderId)
            }
            val body = NativeStrictJson.encodeToJsonElement(BitwardenFolder.serializer(), folder).jsonObject
            val write = folderWrite(folder.folderId, shown = true)
            newRows += NativeRowKind.Folder to folder.folderId
            folders.parts(body, store.person, item, time).parts.forEach { part ->
                name(write, part.path, written(write, part.path, part.value))
            }
        }

        private fun deleteFolder(change: NativeChange.DeleteFolder) {
            folderOf(change.folderId)
            delete(folderWrite(change.folderId, change.shown), NAME)
            if (!change.withItems) return
            val trashed = NativeValueModel.text(NativeStrictJson.encodeToJsonElement(Instant.serializer(), now))
            store.itemsInFolder(change.folderId).forEach { key ->
                val cipherId = ItemIds.text(key.item)
                val row = cipherRow(cipherId) ?: return@forEach
                if (row.data_.folderId != change.folderId || row.data_.deletedDate != null) return@forEach
                set(itemWrite(key, row, change.shown), DELETED_DATE, trashed, whole = true)
            }
        }

        private fun collectionName(change: NativeChange.CollectionName) {
            collectionIdOf(change.collectionId)
            val row = database.collectionQueries.getByCollectionId(change.collectionId).executeAsOneOrNull()
                ?.takeIf { it.accountId == accountId }
                ?: stop(NativeRefusal.NoSuchRow, change.collectionId)
            val collection = Id.parseHex(row.collectionId)
            val write = write(
                WritePlace.Collection(collection),
                ItemKey(collection, ItemIds.CollectionItem),
                itemLayout,
                format.item,
                NativeRowKind.Collection,
                row.collectionId,
            )
            write.shown = change.shown
            name(write, NAME, NativeValueModel.text(JsonPrimitive(change.name)))
        }

        // ------------------------------------------------------------ parts

        private fun applyParts(
            write: ItemWrite,
            parts: List<NativePartChange>,
        ) {
            parts.forEach { part ->
                when (part) {
                    is NativePartChange.Set -> set(write, part.path, part.json, part.whole)

                    is NativePartChange.Delete -> delete(write, part.path)

                    is NativePartChange.EmptyList -> {
                        val list = listOf(write, part.list)
                        there(write, list).forEach { delete(write, list.element(it)) }
                    }
                }
            }
        }

        /**
         * Sets [path] of [write] to [json], written over the value the account holds unless
         * [whole], each list inside it element by element where format 1 gives the list a key.
         * Where that is the value the account holds, and no other value is there with it, the
         * part is not written: an entry would change nothing.
         */
        private fun set(
            write: ItemWrite,
            path: String,
            json: String,
            whole: Boolean,
        ) {
            val kind = write.layout.classify(path)
            val pointer = pointerOf(kind, path)
            val made = written(write, path, json)
            if (whole || !NativeValueModel.known(kind, pointer)) {
                name(write, path, made)
                return
            }
            val held = held(write, path)
            val value = when (held) {
                Held.None -> made

                Held.NotHeld -> made.also { refuseLater(NativeRefusal.ValueNotHeld, path) }

                is Held.Value -> when (val read = NativeValueModel.reading(write.names, kind, pointer, held.json)) {
                    null -> made.also { refuseLater(NativeRefusal.ValueNotHeld, path) }
                    else -> writeOver(held.json, read, made, NativeValueModel.shape(write.names, kind, pointer))
                }
            }
            // Such as a change of only a member format 1 does not name, which [written] took out.
            if (held is Held.Value && sameJson(value, held.json) && !isAlsoThere(write, path)) return
            name(write, path, value)
        }

        /**
         * [json] as it is written at [path] of [write]: without what format 1 does not name
         * there ([NativeValueModel.written]). A path the layout does not know, or a value that
         * is not JSON, is refused; so is an enum value the format does not list, at any depth,
         * named by its path.
         */
        private fun written(
            write: ItemWrite,
            path: String,
            json: String,
        ): String {
            val kind = write.layout.classify(path)
            val conformed = NativeValueModel.conformed(write.names, kind, pointerOf(kind, path), json)
                ?: stop(NativeRefusal.NotAPart, path)
            conformed.notInFormat.firstOrNull()?.let { stop(NativeRefusal.NotInFormat, path + it) }
            return NativeValueModel.text(conformed.value)
        }

        /** The pointer of the part or the list of [kind], at [path]; a path the layout does not know is refused. */
        private fun pointerOf(
            kind: PathKind,
            path: String,
        ): String = when (kind) {
            is PathKind.Element -> kind.list.pointer
            PathKind.Unknown -> stop(NativeRefusal.NotAPart, path)
            else -> path
        }

        /** `true` where other values are there at [path] of [write] with the one that shows. */
        private fun isAlsoThere(
            write: ItemWrite,
            path: String,
        ): Boolean = answer(write).fields[FieldPath(path)]?.field?.alsoThere?.isNotEmpty() == true

        private fun delete(
            write: ItemWrite,
            path: String,
        ) {
            if (write.layout.classify(path) == PathKind.Unknown) stop(NativeRefusal.NotAPart, path)
            if (path in write.set || !write.deleted.add(path)) stop(NativeRefusal.PathTwice, path)
        }

        /** Names [path] of [write] once, set to [value] as it is written. */
        private fun name(
            write: ItemWrite,
            path: String,
            value: String,
        ) {
            if (path in write.set || path in write.deleted) stop(NativeRefusal.PathTwice, path)
            write.set[path] = value
        }

        /**
         * Writes each order the user put: the ids the row does
         * not show keep their places, and the elements this save adds and takes out count.
         */
        private fun writeOrders(write: ItemWrite) {
            write.orders.forEach { (list, user) ->
                val held = when (answer(write).fields[FieldPath(list.pointer)]?.shown) {
                    is Shown.Value -> heldValue(answer(write), list.pointer)
                        ?.let { text -> orderIds(text)?.let(HeldOrder::Ids) ?: HeldOrder.None }
                        ?: HeldOrder.NotReceived

                    is Shown.NotReceived -> HeldOrder.NotReceived

                    else -> HeldOrder.None
                }
                val removed = write.deleted.toSet()
                val there = there(write, list)
                    .filterTo(mutableSetOf()) { list.element(it) !in removed }
                name(write, list.pointer, userOrder(held, there, user))
            }
        }

        /** The ids of an order's value; null where it is not an array of strings. */
        private fun orderIds(text: String): List<String>? {
            val ids = (NativeValueModel.parse(text) as? JsonArray)
                ?.map { (it as? JsonPrimitive)?.takeIf { primitive -> primitive.isString }?.content }
                ?: return null
            return ids.takeIf { it.none { id -> id == null } }?.filterNotNull()
        }

        /**
         * Refuses a blob that another item lists, and an attachment that does not name a blob on
         * this device: an [AttachmentValue], whose `blob` is an id of 32 bytes, and a row of
         * `nativeBlob` that holds its file and whose size as stored is the one the payload lists.
         * An element that a payload of the item the device holds has already, with the same id,
         * blob, size and file key, is not checked against the device's files: an item whose file
         * is on another device stays editable, and its element can be renamed. Any other element
         * needs its blob here.
         */
        private fun checkBlobs(write: ItemWrite) {
            write.set.forEach { (path, value) ->
                val blobs = blobsOf(write, path, value)
                if (isAttachment(write, path) && blobs.isEmpty()) stop(NativeRefusal.FileNotSealed, path)
                blobs.forEach { blob ->
                    val row = database.nativeBlobQueries
                        .getByBlobId(accountId, blob.id.toByteArray())
                        .executeAsOneOrNull()
                    val here = row != null && row.state == NativeBlobState.HELD && row.size.toULong() == blob.size
                    if (!here && !isHeldElement(write, path, value, blob)) stop(NativeRefusal.FileNotSealed, path)
                    val others = store.blobItems(blob.id) - write.key
                    val (owner, firstPath) = blobClaims.getOrPut(blob.id) { write.key to path }
                    if (others.isNotEmpty() || owner != write.key) {
                        refuseLater(NativeRefusal.BlobOfAnotherItem, firstPath)
                    }
                }
            }
        }

        /**
         * `true` where a payload of the item of [write] that the device holds has the element at
         * [path], its id, with the blob [blob] of [value], its size and its file key.
         */
        private fun isHeldElement(
            write: ItemWrite,
            path: String,
            value: String,
            blob: BlobRef,
        ): Boolean {
            val key = fileKeyOf(value) ?: return false
            return store.heldValuesListing(write.key, blob, path).any { held ->
                blobsOf(write, path, held) == listOf(blob) && fileKeyOf(held) == key
            }
        }

        /** The file key of an attachment's [value], as its text; null where it has none. */
        private fun fileKeyOf(value: String): String? = NativeValueModel.parse(value)
            ?.let(AttachmentValue::read)
            ?.key

        /** `true` where [path] of [write] is an element of `/attachments`. */
        private fun isAttachment(
            write: ItemWrite,
            path: String,
        ): Boolean {
            val kind = write.layout.classify(path)
            return kind is PathKind.Element && kind.list.pointer == ATTACHMENTS
        }

        /**
         * The blob an attachment's value at [path] lists, by its `blob`: an id of 32 bytes, and
         * its size as stored, worked out from the file's size the value holds. None where the
         * value is no [AttachmentValue].
         */
        private fun blobsOf(
            write: ItemWrite,
            path: String,
            value: String,
        ): List<BlobRef> {
            if (!isAttachment(write, path)) return emptyList()
            val attachment = NativeValueModel.parse(value)?.let(AttachmentValue::read) ?: return emptyList()
            return listOf(BlobRef(Id.parseHex(attachment.blob), nativeBlobStoredSize(attachment.size).toULong()))
        }

        // ------------------------------------------------------------ step 2

        private fun alsoThere(write: ItemWrite): NativeHandBack.AlsoThere? {
            val paths = (write.set.keys + write.deleted).filter { isAlsoThere(write, it) }
            if (paths.isEmpty()) return null
            return NativeHandBack.AlsoThere(write.kind, write.rowId, paths.sorted())
        }

        // ------------------------------------------------------------ steps 3 to 6

        private fun write(token: NativeAccountToken): NativeSaveAnswer {
            val ordered = writes.values
                .filterNot { it.isEmpty }
                .sortedBy { write ->
                    when {
                        write.place is WritePlace.Collection -> 0
                        write.kind == NativeRowKind.Folder -> 1
                        else -> 2
                    }
                }
            if (ordered.isEmpty()) return NativeSaveAnswer.Saved(NativeRowsWritten(), emptyList())
            val seed = (token.deviceKeys as? NativeAccountToken.DeviceKeys.InVault)
                ?.signingSeed
                ?.let(Base64::decode)
                ?: return refused(NativeRefusal.NotEnrolled)
            try {
                val device = nativeSigningKey(seed)
                val written = NativeRowsWritten()
                val pass = NativeAccountPass(database, store, primitives, written)
                val entries = ordered.flatMap { write ->
                    forCipher(write.cipherId) { sign(write, device, pass) }
                }
                return NativeSaveAnswer.Saved(written, entries)
            } catch (stop: Stop) {
                return stop.answer
            } finally {
                seed.fill(0)
            }
        }

        /**
         * Steps 3 to 6 for one item: planned by the protocol module, finished into entries and
         * signed by [device], stored as they are, and taken by [pass]. A refusal stops it.
         *
         * @return the entries, in the order they were stored.
         */
        private fun sign(
            write: ItemWrite,
            device: SigningKey,
            pass: NativeAccountPass,
        ): List<Id> {
            val request = ChangeRequest(
                place = write.place,
                item = write.key.item,
                time = time,
                set = write.set.keys.map(::FieldPath),
                deleted = write.deleted.map(::FieldPath),
            )
            val change = when (val plan = planChange(store, request, store::lastWritten)) {
                is WritePlan.Refused -> stop(plan.reason.toNative())
                is WritePlan.Planned -> plan.change
            }
            val key = store.writeKey(change) ?: stop(NativeRefusal.NoKey)
            val values = write.set.map { (path, value) ->
                WriteValue(FieldPath(path), value, blobsOf(write, path, value))
            }
            val finished = try {
                writer.finish(change, values, key, device)
            } finally {
                key.wipe()
            }
            val done = when (finished) {
                is Finished.Refused -> stop(finished.reason.toNative(), finished.path?.value)
                is Finished.Written -> finished
            }
            val stored = done.entries.map { entry ->
                val header = checkNotNull(store.storeEntry(entry.header, entry.payload, now)) {
                    "The device cannot read an entry it wrote."
                }
                header.id to (entry.payload != null)
            }
            store.recordWritten(change.chain, done.last)
            val ids = stored.mapTo(mutableSetOf()) { it.first }
            val payloads = stored.filter { it.second }.mapTo(mutableSetOf()) { it.first }
            pass.run(NativeStored(headers = ids, payloads = payloads), now)
            return stored.map { it.first }
        }

        // ------------------------------------------------------------ what the account holds

        private fun answer(write: ItemWrite): FieldAnswers = write.answer
            ?: answerItem(PassQuestions(store), write.key).also { answer ->
                if (answer.fields.values.any { it.field.pendingCut }) stop(NativeRefusal.ValueNotHeld)
                write.answer = answer
            }

        private fun held(
            write: ItemWrite,
            path: String,
        ): Held = when (answer(write).fields[FieldPath(path)]?.shown) {
            is Shown.Value -> heldValue(answer(write), path)?.let(Held::Value) ?: Held.NotHeld
            is Shown.NotReceived -> Held.NotHeld
            else -> Held.None
        }

        /** The value that shows at [path] of [answer]: its winner's, where the device holds and opens it. */
        private fun heldValue(
            answer: FieldAnswers,
            path: String,
        ): String? {
            val shown = answer.fields[FieldPath(path)]?.shown as? Shown.Value ?: return null
            return opened.getOrPut(shown.entry) { store.payloadValues(shown.entry) }
                ?.firstOrNull { it.path == path }
                ?.value
        }

        /** The ids of the elements of [list] that are there, whether or not the row shows them. */
        private fun there(
            write: ItemWrite,
            list: ListLayout,
        ): Set<String> = answer(write).fields
            .filter { (_, field) -> field.shown.isThere() }
            .keys
            .mapNotNullTo(mutableSetOf()) { path ->
                (write.layout.classify(path.value) as? PathKind.Element)?.takeIf { it.list == list }?.id
            }

        private fun Shown.isThere(): Boolean = this is Shown.Value || this is Shown.NotReceived

        // ------------------------------------------------------------ rows and writes

        /** `true` where [cipherId] is the row of an item of a kept copy. */
        private fun isKept(cipherId: String): Boolean = keptKeyOf(cipherId) != null

        /** The item of the kept copy whose row is [cipherId]; null for any other row. */
        private fun keptKeyOf(cipherId: String): ItemKey? = database.nativeCopyQueries
            .getRow(accountId, cipherId)
            .executeAsOneOrNull()
            ?.let { row -> row.item?.let { ItemKey(Id.of(row.collection), Id.of(it)) } }

        /** The answer of the item [key] of the merged kept copy of its collection. */
        private fun keptAnswer(key: ItemKey): FieldAnswers = keptCopies.row(checkNotNull(key.collection), key.item)
            ?: stop(NativeRefusal.NoSuchRow, ItemIds.text(key.item))

        /** The value that shows at [path] of [answer], an item of the kept copy of [collection]. */
        private fun keptValue(
            collection: Id,
            answer: FieldAnswers,
            path: String,
        ): String? {
            val shown = answer.fields[FieldPath(path)]?.shown as? Shown.Value ?: return null
            return keptOpened.getOrPut(shown.entry) { store.keptPayloadValues(shown.entry, collection) }
                ?.firstOrNull { it.path == path }
                ?.value
        }

        /**
         * The files sealed again for the copy of an item of a kept copy, by the ids of the
         * elements of [answer]: [sealed] names them by the ids the copy's row has.
         */
        private fun keptAttachments(
            key: ItemKey,
            answer: FieldAnswers,
            sealed: Map<String, NativeSealedBlob>,
        ): Map<String, NativeSealedBlob> = answer.fields.keys
            .mapNotNull { path -> itemLayout.classify(path.value) as? PathKind.Element }
            .filter { it.list.pointer == ATTACHMENTS }
            .mapNotNull { element ->
                sealed[keptIds.attachment(checkNotNull(key.collection), key.item, element.id)]
                    ?.let { element.id to it }
            }
            .toMap()

        private fun cipherRow(cipherId: String): Cipher? = database.cipherQueries
            .getByCipherId(cipherId)
            .executeAsOneOrNull()
            ?.takeIf { it.accountId == accountId }

        /** The row [cipherId] of this account and its item. */
        private fun cipherOf(cipherId: String): Pair<Cipher, ItemKey> {
            val item = idOf(cipherId)
            val row = cipherRow(cipherId) ?: stop(NativeRefusal.NoSuchRow, cipherId)
            // A kept copy's row has an id of its own: its item is the one of the collection.
            keptKeyOf(cipherId)?.let { return row to it }
            val collection = row.data_.collectionIds.singleOrNull()?.let(Id::parseHex)
                ?: stop(NativeRefusal.NoSuchRow, cipherId)
            return row to ItemKey(collection, item)
        }

        private fun folderOf(folderId: String) {
            idOf(folderId)
            database.folderQueries.getByFolderId(folderId).executeAsOneOrNull()
                ?.takeIf { it.accountId == accountId }
                ?: stop(NativeRefusal.NoSuchRow, folderId)
        }

        /** The collection [given] names, or the account's one the device may write to. */
        private fun collectionFor(given: String?): Id {
            val rows = database.collectionQueries.getByAccountId(accountId).executeAsList()
            if (given != null) {
                collectionIdOf(given)
                return rows.firstOrNull { it.collectionId == given }?.let { Id.parseHex(it.collectionId) }
                    ?: stop(NativeRefusal.NoSuchRow, given)
            }
            val writable = rows.filter { !it.data_.readOnly }
            return when (writable.size) {
                0 -> stop(NativeRefusal.NoEdit)
                1 -> Id.parseHex(writable.single().collectionId)
                else -> stop(NativeRefusal.CollectionNotNamed)
            }
        }

        private fun itemWrite(
            key: ItemKey,
            row: Cipher,
            shown: Boolean,
        ) = itemWrite(key, row.cipherId).also { it.shown = it.shown && shown }

        private fun itemWrite(
            key: ItemKey,
            cipherId: String,
        ) = write(
            WritePlace.Collection(checkNotNull(key.collection)),
            key,
            itemLayout,
            format.item,
            NativeRowKind.Cipher,
            cipherId,
        )

        private fun viewWrite(
            key: ItemKey,
            row: Cipher,
            shown: Boolean,
        ) = viewWrite(key, row.cipherId, shown)

        private fun viewWrite(
            key: ItemKey,
            cipherId: String,
            shown: Boolean,
        ): ItemWrite {
            val view = ItemKey(store.person, ids.view(checkNotNull(key.collection), key.item))
            return write(WritePlace.PrivatePart, view, viewLayout, format.view, NativeRowKind.Cipher, cipherId)
                .also { it.shown = it.shown && shown }
        }

        private fun folderWrite(
            folderId: String,
            shown: Boolean,
        ): ItemWrite {
            val key = ItemKey(store.person, idOf(folderId))
            return write(WritePlace.PrivatePart, key, folderLayout, format.folder, NativeRowKind.Folder, folderId)
                .also { it.shown = it.shown && shown }
        }

        @Suppress("LongParameterList") // An item's place, its body, and its row.
        private fun write(
            place: WritePlace,
            key: ItemKey,
            layout: BodyLayout,
            names: BodyNames,
            kind: NativeRowKind,
            rowId: String,
        ): ItemWrite = writes.getOrPut(key) { ItemWrite(place, key, layout, names, kind, rowId) }

        private fun listOf(
            write: ItemWrite,
            pointer: String,
        ): ListLayout = write.layout.lists.firstOrNull { it.pointer == pointer }
            ?: stop(NativeRefusal.NotAPart, pointer)

        /** The text of the member of [json] that names a tag or a link of [list]. */
        private fun elementMember(
            list: ListLayout,
            json: String,
        ): String? = ((NativeValueModel.parse(json) as? JsonObject)?.get(list.member) as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content

        /**
         * The item [text] names: a UUID spelled as the rows spell it, in lower case
         * (`ItemIds.text`). Any other spelling is refused: the rows are looked up by the text.
         */
        private fun idOf(text: String): Id = ItemIds.item(text)
            ?.takeIf { ItemIds.text(it) == text }
            ?: stop(NativeRefusal.NotAnId, text)

        /** The id of a new item, a copy or a new folder: never the collection's own item of all zeros. */
        private fun newId(text: String): Id = idOf(text)
            .takeIf { it != ItemIds.CollectionItem }
            ?: stop(NativeRefusal.NotAnId, text)

        /** A collection's id as the rows spell it: its bytes in lower-case hexadecimal. */
        private fun collectionIdOf(text: String): Id = runCatching { Id.parseHex(text) }.getOrNull()
            ?.takeIf { it.toString() == text }
            ?: stop(NativeRefusal.NotAnId, text)

        private fun refuseLater(
            reason: NativeRefusal,
            at: String,
        ) {
            if (later == null) later = NativeSaveAnswer.Refused(reason, at)
        }

        private fun stop(
            reason: NativeRefusal,
            at: String? = null,
        ): Nothing = throw Stop(NativeSaveAnswer.Refused(reason, at))
    }

    /**
     * The body of the person's view of [row]: `favorite`, `folderId` and
     * `ignoredAlerts`. Without [defaults], a member at its default is left out, so a new item
     * writes only what its person set.
     */
    private fun viewBody(
        row: BitwardenCipher,
        defaults: Boolean,
    ): JsonObject {
        val alerts = MapSerializer(
            BitwardenCipher.IgnoreAlertType.serializer(),
            BitwardenCipher.IgnoreAlertData.serializer(),
        )
        val members = buildMap<String, JsonElement> {
            if (defaults || row.favorite) put("favorite", JsonPrimitive(row.favorite))
            row.folderId?.let { put("folderId", JsonPrimitive(it)) }
            if (defaults || row.ignoredAlerts.isNotEmpty()) {
                put("ignoredAlerts", NativeStrictJson.encodeToJsonElement(alerts, row.ignoredAlerts))
            }
        }
        return JsonObject(members)
    }

    private companion object {
        const val NAME = "/name"
        const val TYPE = "/type"
        const val DELETED_DATE = "/deletedDate"
        const val MOVED_FROM = "/movedFrom"
        const val COPIES = "/copies"
        const val ATTACHMENTS = "/attachments"
        const val FAVORITE = "/favorite"
        const val FOLDER_ID = "/folderId"
        const val IGNORED_ALERTS = "/ignoredAlerts"
    }
}

private fun refused(
    reason: NativeRefusal,
    at: String? = null,
) = NativeSaveAnswer.Refused(reason, at)

private fun WriteKey.wipe() = when (this) {
    is WriteKey.OfCollection -> secret.fill(0)
    is WriteKey.OfPrivatePart -> sealingSecret.fill(0)
}

private val ITEM_REFUSALS = setOf(
    NativeRefusal.RowExists,
    NativeRefusal.NotAPart,
    NativeRefusal.PathTwice,
    NativeRefusal.ValueNotHeld,
    NativeRefusal.ValueTooLarge,
    NativeRefusal.PathTooLarge,
    NativeRefusal.FileNotSealed,
    NativeRefusal.NotInFormat,
)

private fun WriteRefusal.toNative(): NativeRefusal = when (this) {
    WriteRefusal.NotEnrolled -> NativeRefusal.NotEnrolled
    WriteRefusal.Stopped -> NativeRefusal.Stopped
    WriteRefusal.BelowMinimum -> NativeRefusal.BelowMinimum
    WriteRefusal.NoEdit -> NativeRefusal.NoEdit
    WriteRefusal.NoKey -> NativeRefusal.NoKey
    WriteRefusal.PathTwice -> NativeRefusal.PathTwice
    WriteRefusal.PendingCut -> NativeRefusal.ValueNotHeld
    WriteRefusal.Empty -> error("A save plans no change that is empty.")
}

private fun FinishRefusal.toNative(): NativeRefusal = when (this) {
    FinishRefusal.ValueTooLarge -> NativeRefusal.ValueTooLarge

    FinishRefusal.PathTooLarge -> NativeRefusal.PathTooLarge

    FinishRefusal.NotAPath -> NativeRefusal.NotAPart

    // The seed the device holds is not the key of its own `deviceAdd`: a vault put back
    // with another device's keys.
    FinishRefusal.NotTheDevice -> NativeRefusal.NotEnrolled

    FinishRefusal.ValuesDoNotMatch,
    FinishRefusal.ItemId,
    FinishRefusal.KeyDoesNotMatch,
    // The save checks every blob it lists first (`checkBlobs`): an id is 32 bytes.
    FinishRefusal.BlobId,
    -> error("The writer refused a change the save made: $this.")
}
