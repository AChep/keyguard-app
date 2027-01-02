@file:Suppress("ReturnCount") // An item has no row from the first reason it shows none.

package com.artemchep.keyguard.provider.nativeaccount.rows

import com.artemchep.keyguard.common.model.icon.IconPng
import com.artemchep.keyguard.core.store.bitwarden.BitwardenOrganization
import com.artemchep.keyguard.core.store.bitwarden.BitwardenProfile
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.data.nativeaccount.GetRebuildItem
import com.artemchep.keyguard.feature.nativeaccount.account.AccessLevel
import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.KeyState
import com.artemchep.keyguard.feature.nativeaccount.account.mayRead
import com.artemchep.keyguard.feature.nativeaccount.body.FormatNames
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.codec.PayloadValue
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.item.Shown
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.pass.FieldAnswers
import com.artemchep.keyguard.feature.nativeaccount.pass.Outcome
import com.artemchep.keyguard.feature.nativeaccount.pass.answerItem
import com.artemchep.keyguard.feature.nativeaccount.pass.rebuild
import com.artemchep.keyguard.provider.nativeaccount.NATIVE_ACCOUNT_ROWS_MODEL
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeKeptCopies
import com.artemchep.keyguard.provider.nativeaccount.keys.retireApproval
import com.artemchep.keyguard.provider.nativeaccount.nativeAccountToken
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeRebuild
import com.artemchep.keyguard.provider.nativeaccount.store.NativeRebuildBudget
import com.artemchep.keyguard.provider.nativeaccount.store.nativeHeapHeadroom
import kotlin.time.Instant

/**
 * What the rows of one item are made of besides the item's own answer, from the account as
 * the device holds it.
 *
 * @property collections the collections the device reads: their items have rows.
 * @property folderShows whether a folder's name shows in this account.
 * @property viewOf the answer of an item of the person's private part: a view of an item.
 * @property timeOf the `time` of a header the device holds.
 * @property lowerShows `true` where a collection the device reads, lower than an item's, has
 * an item of the same id that shows a row: that one is the row. Decided from the answers of
 * this run, never from the row in the table.
 */
class NativeRowContext(
    val collections: Set<Id>,
    val folderShows: (String) -> Boolean,
    val viewOf: (ItemKey) -> FieldAnswers?,
    val timeOf: (Id) -> ULong?,
    val lowerShows: (ItemKey) -> Boolean = { false },
)

/**
 * The rows the app reads of one native account: `profile`,
 * `meta`, `organization` (a shareable account's one), `collection`, `cipher` and `folder`,
 * worked out from the protocol's state, inside the caller's transaction. Every row written
 * gets the next revision of the account's one count, also where it comes out the same; the
 * `organization` row has no revision.
 */
@Suppress("TooManyFunctions") // One function for each kind of row, and the values they are made of.
class NativeAccountRows(
    private val database: Database,
    private val store: NativeAccountStore,
    primitives: Primitives,
    private val written: NativeRowsWritten? = null,
) {
    private val ids = ItemIds(primitives)
    private val mapping = NativeRowMapping(ids)
    private val accountId = store.accountId

    /**
     * The id of the account's `organization` row, which each of its collections and items names:
     * the account's own id, for a shareable account; a private account has none.
     */
    private val organizationId: String? = store.account.host.toString()
        .takeIf { store.account.type == AccountType.Shareable }

    /** The values of each payload opened while these rows are written. */
    private val opened = mutableMapOf<Id, Map<String, PayloadValue>>()

    /** Only while projecting a batch in the rebuild's transaction. */
    private var rebuilding: NativeRebuild? = null

    private val fields = NativeRowFields(store, mapping, ids, organizationId, ::opened)

    /** The rows of the kept copies. */
    private val kept = NativeKeptRows(database, store, fields, ids, written)

    /**
     * Judges the whole account from nothing (`pass.rebuild`) and writes what the outcome
     * says: the facts of every header, what erasing counts from, and every row again. It runs
     * after an account is made, after a statement is taken, and where the rows were made by
     * another rows model; the mark of this one is written with them.
     */
    fun rebuild(now: Instant): Outcome {
        val holdings = store.holdings()
        val outcome = rebuild(holdings)
        store.writeRebuiltFacts(holdings, outcome.headers)
        store.writeErasing(outcome.items.values, now)
        store.writeAsks(outcome.items, all = true)
        projectRows(NativeRebuildItems(holdings, outcome, store.giverState()))
        finishRebuild(now)
        return outcome
    }

    /** Pick a loading strategy once, inside the transaction that changed the account. */
    internal fun rebuildAdaptive(
        now: Instant,
        budget: NativeRebuildBudget = NativeRebuildBudget(nativeHeapHeadroom()),
        ensureActive: () -> Unit = {},
    ) {
        ensureActive()
        // A copy can contain the same header at several losses, outside the live cost estimate.
        val batch = written == null &&
            (!budget.fitsInMemory(database, accountId) || NativeKeptCopies(database, store).any())
        if (batch) {
            rebuildBatched(now, budget, ensureActive)
        } else {
            rebuild(now)
            ensureActive()
        }
    }

    /** Locally signed statements and enrolment of another device only add statements. */
    internal fun rebuildAfterStatements(
        now: Instant,
        added: List<Id>,
        ensureActive: () -> Unit = {},
    ) = rebuildAfterStatements(now, NativeStatementChange(added), ensureActive)

    internal fun rebuildAfterStatements(
        now: Instant,
        change: NativeStatementChange,
        ensureActive: () -> Unit,
    ) {
        ensureActive()
        // A removal can be signed here or arrive from a peer. Retire the local binding
        // in the same transaction before any new approval can see the changed membership.
        database.nativeAccountToken(accountId)?.takeIf { it.approvalId != null && store.isStopped() }?.let {
            database.accountQueries.insert(database.retireApproval(it), accountId)
        }
        val current = written == null && store.isEnrolled && store.rowsModel() == NATIVE_ACCOUNT_ROWS_MODEL
        val changes = NativeStatementPass(database, store, this, now, ensureActive)
        val applied = try {
            current && changes.apply(change)
        } finally {
            opened.clear()
        }
        if (applied) {
            writeMeta(now)
            ensureActive()
        } else {
            rebuildAdaptive(now, ensureActive = ensureActive)
        }
    }

    internal fun readableCollections(pass: NativeRebuild) =
        readCollections(store.statementHoldings(), pass.rules.state, pass.rules.keys)

    internal fun writeStatementItem(
        outcome: Outcome,
        reads: OutcomeReads,
    ) {
        writeOutcome(outcome, emptyMap(), reads)
        opened.clear()
    }

    internal fun writeRevokedCollection(
        pass: NativeRebuild,
        collection: Id,
        collections: Set<Id>,
    ) {
        val rules = pass.rules
        if (collection !in collections) {
            // firstLoss excluded private views. Reserve copy ids while live rows still own theirs.
            val context = NativeRowContext(collections, ::folderShows, { null }, pass::timeOf)
            kept.writeCopies(context, pass, setOf(collection)) { opened.clear() }
        } else {
            val name = ItemKey(collection, ItemIds.CollectionItem)
            val answer = pass.answer(name, persist = false)
            writeCollection(collection, answer, rules.state, rules.keys, pass::timeOf)
        }
    }

    /** The ids of this account's `collection` rows, without their data. */
    internal fun collectionRowIds(): List<String> =
        database.collectionQueries.getIdsByAccountId(accountId).executeAsList()

    /** Whether this account's stored `collection` row of [collection] is read-only; null where it has none. */
    internal fun storedReadOnly(collection: Id): Boolean? =
        database.collectionQueries.getByCollectionId(collection.toString()).executeAsOneOrNull()
            ?.takeIf { it.accountId == accountId }
            ?.data_
            ?.readOnly

    /** Writes the `collection` rows of [collections] again from their names, as a rebuild writes them. */
    internal fun writeCollections(
        pass: NativeRebuild,
        collections: List<Id>,
    ) {
        val rules = pass.rules
        for (collection in collections) {
            pass.ensureActive()
            val answer = pass.answer(ItemKey(collection, ItemIds.CollectionItem), persist = false)
            writeCollection(collection, answer, rules.state, rules.keys, pass::timeOf)
            opened.clear()
            pass.clearTimes()
        }
    }

    /** The caller supplies its job's ensureActive so cancellation rolls the entire transaction back. */
    internal fun rebuildBatched(
        now: Instant,
        budget: NativeRebuildBudget = NativeRebuildBudget(nativeHeapHeadroom()),
        ensureActive: () -> Unit,
    ) {
        database.transaction {
            ensureActive()
            check(written == null)
            val pass = NativeRebuild(database, store, now, ensureActive, budget, kept.singleReader(ensureActive))
            projectRows(NativeRebuildItems(store.statementHoldings(), pass.prepare(), pass))
            ensureActive()
            finishRebuild(now)
            ensureActive()
        }
    }

    internal fun writeStopped(
        pass: NativeRebuild,
        cut: Id?,
        refresh: (ItemKey) -> Unit,
    ) {
        val reader = if (cut != null) kept.singleReader(pass.ensureActive) else null
        val items = pass.prepareStopped(cut, reader, refresh)
        projectRows(NativeRebuildItems(store.statementHoldings(), items, pass))
    }

    private fun finishRebuild(now: Instant) {
        writeMeta(now)
        store.recordRowsModel(NATIVE_ACCOUNT_ROWS_MODEL)
    }

    /** Read-only planning for a single, already mapped kept copy. */
    internal fun prepareUpgrade(
        now: Instant,
        ensureActive: () -> Unit,
    ): NativeUpgradeRows? {
        val reader = kept.singleReader(ensureActive) ?: return null
        val pass = NativeRebuild(
            database,
            store,
            now,
            ensureActive,
            NativeRebuildBudget(nativeHeapHeadroom()),
            reader,
            checkingOnly = true,
        )
        // Check access before considering global row ownership. Another account could
        // release its collection id between planning and publication.
        val state = pass.rules.state
        if (state.collections.any { state.accessOf(store.person, it) != null }) return null
        val items = pass.prepare()
        if (items.any { it.collection != reader.collection }) return null
        pass.batches.unshown(items.toList()) { it.item != ItemIds.CollectionItem }
        val rows = kept.prepareUpgrade(pass, reader) ?: return null
        pass.batches.finishUnshown()
        return rows
    }

    /** The caller has consumed the exact upgrade ticket inside this transaction. */
    internal fun publishUpgrade(
        rows: NativeUpgradeRows,
        now: Instant,
        ensureActive: () -> Unit,
    ) {
        database.nativeAskQueries.deleteByAccountId(accountId)
        // The prepared path only applies to a single kept copy, with no live rows.
        database.nativeItemConflictQueries.deleteByAccountId(accountId)
        writeNames()
        val name = rows.collection
        val first = store.drawRevision()
        database.collectionQueries.insertWithRevision(name, first, accountId, name.collectionId)
        for ((slot, id) in rows.ciphers.withIndex()) {
            ensureActive()
            database.cipherQueries.updateRebuiltRevision(first + slot + 1, accountId, id)
        }
        database.nativeAccountStateQueries.advanceRevision(rows.ciphers.size.toLong(), accountId)
        sweepRows(rows.ciphers.toSet(), emptySet(), setOf(name.collectionId))
        finishRebuild(now)
        ensureActive()
    }

    /** Names precede folders. Kept copies reserve their ids before live ciphers are written. */
    private fun projectRows(source: NativeRebuildItems) {
        database.nativeItemConflictQueries.deleteByAccountId(accountId)
        rebuilding = source.batch
        try {
            val metadata = source.name(ItemKey(store.person, ItemIds.CollectionItem))
            writeProfile { personalIcon(metadata) }
            opened.clear()
            writeOrganization()
            val collections = readCollections(source.holdings, source.state, source.keys)
            val names = collections.mapTo(mutableSetOf()) { collection ->
                val answer = source.name(ItemKey(collection, ItemIds.CollectionItem))
                writeCollection(collection, answer, source.state, source.keys, source.timeOf).also { opened.clear() }
            }
            val layout = source.prepare(ids, collections, kept.collections())
            val folders = mutableSetOf<String>()
            source.folders(layout.folders) { item, answer ->
                writeFolder(item.item, answer, source.timeOf)?.let(folders::add)
                opened.clear()
            }
            writeRebuildCiphers(source, collections, folders, layout, names)
        } finally {
            rebuilding = null
            opened.clear()
        }
    }

    private fun writeRebuildCiphers(
        source: NativeRebuildItems,
        collections: Set<Id>,
        folders: Set<String>,
        layout: NativeRebuildItems.Layout,
        names: Set<String>,
    ) {
        val owners = mutableSetOf<Id>()
        val context = NativeRowContext(
            collections = collections,
            folderShows = folders::contains,
            viewOf = source::view,
            timeOf = source.timeOf,
            lowerShows = { it.item in owners },
        )
        val pass = source.batch
        val frozen = kept.writeCopies(context, pass, layout.copies) {
            opened.clear()
            pass?.clearTimes()
        }
        pass?.batches?.finishUnshown()
        // The first readable type owns this id, even when another account occupies the row.
        val live = source.ciphers(database, accountId, layout.ciphers) { item, answer, revision ->
            val row = writeCipher(item, answer, context, revision, rebuildingAll = true)
            if (collections.size > 1 && showsRow(item, answer)) owners += item.item
            opened.clear()
            row
        }
        sweepRows(live + frozen.ciphers, folders, names + frozen.collections)
    }

    private fun sweepRows(
        ciphers: Set<String>,
        folders: Set<String>,
        collections: Set<String>,
    ) {
        database.cipherQueries.getIdsByAccountId(accountId).executeAsList()
            .filterNot(ciphers::contains).forEach(::deleteCipher)
        database.folderQueries.getIdsByAccountId(accountId).executeAsList()
            .filterNot(folders::contains).forEach(::deleteFolder)
        database.collectionQueries.getIdsByAccountId(accountId).executeAsList()
            .filterNot(collections::contains).forEach { database.collectionQueries.deleteByCollectionId(it) }
    }

    /** Writes the `meta` row: the account was last judged at [now] ([writeNativeMeta]). */
    fun writeMeta(now: Instant) = writeNativeMeta(database, store, now)

    /**
     * Writes again every row that something in [outcome], a pass's, changed for: the row of each
     * item of the outcome; the row of the item a person's view is of, found again by
     * [NativeAccountStore.itemOfView]; a folder's row, and the rows of the items filed in a
     * folder whose name came or went; a collection's row where its name item is of the outcome.
     * Every row written gets a new revision, also where it comes out the same, and a row that no
     * longer shows is taken away.
     */
    fun writeOutcome(outcome: Outcome) = writeOutcome(outcome, emptyMap())

    private fun timeOf(
        loaded: Map<Id, GetRebuildItem>,
        id: Id,
    ): ULong? = loaded[id]?.time?.toULong() ?: store.header(id)?.header?.change?.time

    /**
     * What [writeOutcome] reads of the account before it writes: the state and keys of the
     * statements, the collections the device reads, and, read ahead for some ids, the
     * collections of those that place an item of each. No row it writes changes any of them, so
     * a run of outcomes in one transaction, with no statement taken between, can share them.
     */
    internal class OutcomeReads(
        val state: AccountState,
        val keys: KeyState,
        val collections: Set<Id>,
        private val placed: Map<Id, List<Id>>,
    ) {
        /** The collections that place an item of [id], in the order of [collections]; null where not read ahead. */
        fun placed(id: Id): List<Id>? = placed[id]
    }

    /**
     * Prefetch the collections that place each of [ids]. For a single id, skip the prefetch
     * and let its outcome read only the collections it is missing from.
     */
    internal fun outcomeReads(ids: Collection<Id> = emptyList()): OutcomeReads {
        val giver = store.giverState()
        val collections = readCollections(giver.holdings, giver.state, giver.keys)
        val placed = mutableMapOf<Id, MutableList<Id>>()
        val distinct = ids.distinct()
        if (collections.size >= 2 && distinct.size > 1) {
            for (batch in distinct.chunked(PLACEMENT_BATCH)) {
                batch.forEach { placed[it] = mutableListOf() }
                for (collection in collections) {
                    database.nativeEntryQueries.getPlacedItems(
                        accountId,
                        collection.toByteArray(),
                        batch.map { it.toByteArray() },
                    ).executeAsList().forEach { item ->
                        placed.getValue(Id.of(checkNotNull(item.item))).add(collection)
                    }
                }
            }
        }
        return OutcomeReads(giver.state, giver.keys, collections, placed)
    }

    internal fun writeOutcome(
        outcome: Outcome,
        loaded: Map<Id, GetRebuildItem>,
    ) = writeOutcome(outcome, loaded, outcomeReads())

    private fun writeOutcome(
        outcome: Outcome,
        loaded: Map<Id, GetRebuildItem>,
        reads: OutcomeReads,
    ) {
        val state = reads.state
        val keys = reads.keys
        val collections = reads.collections
        val timeOf = { id: Id -> timeOf(loaded, id) }
        val items = linkedMapOf<ItemKey, FieldAnswers?>()
        // The items whose view or folder changed: a kept copy's row of each is written again.
        val marked = linkedSetOf<ItemKey>()
        outcome.items.forEach { (key, answer) ->
            val collection = key.collection ?: return@forEach
            when {
                collection == store.person -> writePrivate(key.item, answer, timeOf)
                    .forEach {
                        marked += it
                        if (it !in items) items[it] = null
                    }

                key.item != ItemIds.CollectionItem -> items[key] = answer

                collection in collections -> writeCollection(collection, answer, state, keys, timeOf)
            }
        }
        addSameIdElsewhere(items, collections, reads)
        val answerOf = { key: ItemKey -> items[key] ?: outcome.items[key] ?: answerItem(store, key) }
        // Folder writes are complete. Ordinary and kept rows can share these answers for this pass.
        val folders = mutableMapOf<String, Boolean>()
        val context = NativeRowContext(
            collections = collections,
            folderShows = { id -> folders.getOrPut(id) { folderShows(id) } },
            viewOf = answerOf,
            timeOf = timeOf,
            lowerShows = { key -> lowerShows(key, collections, items.keys, answerOf) },
        )
        items.keys.forEach { key ->
            val shows = key.collection in collections && writeCipher(key, answerOf(key), context) != null
            if (!shows) deleteOwnCipher(key)
        }
        marked.forEach { kept.writeItem(it, context) }
    }

    /**
     * Adds to [items] the item of each one's id in every other collection of [collections]
     * that the device holds headers of: whichever shows, the lowest is the row, so each is
     * written again with it.
     */
    private fun addSameIdElsewhere(
        items: MutableMap<ItemKey, FieldAnswers?>,
        collections: Set<Id>,
        reads: OutcomeReads,
    ) {
        if (collections.size < 2) return
        val ids = items.keys.filter { it.collection in collections }.map { it.item }.distinct()
        // Stay below SQLite's bind limit and preserve the item order of the pass.
        for (batch in ids.chunked(PLACEMENT_BATCH)) {
            val present = mutableMapOf<Id, MutableList<Id>>()
            // What was read ahead holds the same: no row written since changes where items are placed.
            for (id in batch) {
                val placed = reads.placed(id) ?: continue
                present[id] = placed.filterTo(mutableListOf()) { ItemKey(it, id) !in items }
            }
            for (collection in collections) {
                // Every collection is asked for an id not read ahead: one that places it hides no other.
                val missing = batch.filter { reads.placed(it) == null && ItemKey(collection, it) !in items }
                if (missing.isEmpty()) continue
                database.nativeEntryQueries.getPlacedItems(
                    accountId,
                    collection.toByteArray(),
                    missing.map { it.toByteArray() },
                ).executeAsList().forEach { item ->
                    present.getOrPut(Id.of(checkNotNull(item.item))) { mutableListOf() }.add(collection)
                }
            }
            for (id in batch) {
                present[id]?.forEach { items[ItemKey(it, id)] = null }
            }
        }
    }

    /** [addSameIdElsewhere] has already ruled out every collection missing from [items]. */
    private fun lowerShows(
        key: ItemKey,
        collections: Set<Id>,
        items: Set<ItemKey>,
        answerOf: (ItemKey) -> FieldAnswers,
    ): Boolean = collections.asSequence()
        .filter { it < checkNotNull(key.collection) }
        .map { ItemKey(it, key.item) }
        .any { lower -> lower in items && showsRow(lower, answerOf(lower)) }

    /**
     * Project private account metadata, a view or a folder. Returns the items to write again.
     */
    private fun writePrivate(
        item: Id,
        answer: FieldAnswers,
        timeOf: (Id) -> ULong?,
    ): List<ItemKey> {
        if (item == ItemIds.CollectionItem) {
            writeProfile { personalIcon(answer) }
            return emptyList()
        }
        return store.itemOfView(item)?.let(::listOf) ?: writeFolderOf(item, answer, timeOf)
    }

    private fun personalIcon(answer: FieldAnswers?): String? = answer
        ?.shownValue(FieldPath(FormatNames.ACCOUNT_ICON), ::opened)?.value
        ?.let(mapping::text)?.takeIf(IconPng::isValid)

    /**
     * Writes the row of the folder [item] from its [answer], or takes it away where its name
     * does not show; the items filed in it, where its row came or went.
     */
    private fun writeFolderOf(
        item: Id,
        answer: FieldAnswers,
        timeOf: (Id) -> ULong?,
    ): List<ItemKey> {
        val folderId = ItemIds.text(item)
        val before = folderShows(folderId)
        val after = writeFolder(item, answer, timeOf) != null
        if (!after) deleteOwnFolder(item)
        return if (before != after) store.itemsInFolder(folderId) else emptyList()
    }

    /**
     * The collections the device reads: it has access, and they exist.
     * One whose row's id another account of the vault has is not: its row is never written,
     * and nothing refers to it.
     */
    private fun readCollections(
        holdings: Holdings,
        state: AccountState,
        keys: KeyState,
    ): Set<Id> {
        // A device that holds its own `deviceRemove` or `deviceCut` has stopped: it reads no
        // collection, and what it held of each is a kept copy.
        if (state.devices[store.device]?.active == false) return emptySet()
        return state.collections.filterTo(mutableSetOf()) { collection ->
            mayRead(collection, holdings, state, keys) && !isOthers(
                database.collectionQueries.getByCollectionId(collection.toString()).executeAsOneOrNull()?.accountId,
            )
        }
    }

    /** `true` where a row is of [owner], another account of the vault. */
    private fun isOthers(owner: String?): Boolean = owner != null && owner != accountId

    /**
     * Refresh names and the shared icon after a record or owner decision arrives.
     * The profile projection also drops a superseded image from local storage.
     */
    fun writeNames() {
        writeProfile { it?.accountIcons?.personal }
        writeOrganization()
    }

    /**
     * The `organization` row of a shareable account: one, named as the
     * account, by the name record of its host, empty while that is not held. What a server would
     * fill in is empty, and its dates are the epoch: nothing compares against them. A private
     * account has none, and nothing is written.
     */
    private fun writeOrganization() {
        val id = organizationId ?: return
        val row = BitwardenOrganization(
            accountId = accountId,
            organizationId = id,
            revisionDate = EPOCH,
            service = BitwardenService(
                remote = BitwardenService.Remote(id = id, revisionDate = EPOCH, deletedDate = null),
                version = BitwardenService.VERSION,
            ),
            name = store.personName(store.account.host).orEmpty(),
        )
        database.organizationQueries.insert(organizationId = id, accountId = accountId, data = row)
    }

    /**
     * Project the person's id, name and account icons. Preserve the device's own visibility,
     * colour and local name override.
     */
    private inline fun writeProfile(personal: (BitwardenProfile?) -> String?) {
        val existing = database.profileQueries.getByAccountId(accountId).executeAsOneOrNull()?.data_
        val localName = existing?.takeUnless { it.useNativePersonName }?.name?.takeIf { it.isNotEmpty() }
        val profile = BitwardenProfile(
            accountId = accountId,
            profileId = existing?.profileId ?: store.person.toString(),
            avatarColor = existing?.avatarColor,
            accountIcons = store.vaultIcons.project(personal(existing)),
            name = localName ?: store.personName(store.person).orEmpty(),
            useNativePersonName = localName == null,
            keyBase64 = "",
            privateKeyBase64 = "",
            email = "",
            hidden = existing?.hidden ?: false,
            masterPasswordHint = null,
            masterPasswordHintEnabled = null,
        )
        database.profileQueries.insert(profileId = profile.profileId, accountId = accountId, data = profile)
    }

    /**
     * The `collection` row of [collection]: its name from the part `/name` of its item of
     * all zeros; while that is empty or not received, the collection's short id in a shareable
     * account and empty in a private one, whose one collection is hidden; read-only where the person
     * may only view it or the device holds no key of it that is open,
     * and where this build is below the account's minimum version. A
     * private account's row stays for that: the app reads its items' permissions from it.
     *
     * @return the row's id.
     */
    private fun writeCollection(
        collection: Id,
        answer: FieldAnswers?,
        state: AccountState,
        keys: KeyState,
        timeOf: (Id) -> ULong?,
    ): String {
        val collectionId = collection.toString()
        val row = fields.collection(
            collection = collection,
            rowId = collectionId,
            answer = answer,
            timeOf = timeOf,
            readOnly = readOnly(collection, state, keys),
            open = ::opened,
        )
        val revision = store.drawRevision()
        database.collectionQueries.insertWithRevision(
            data = row,
            revision = revision,
            accountId = accountId,
            collectionId = collectionId,
        )
        written?.collections?.set(collectionId, NativeWrittenRow(row, revision))
        return collectionId
    }

    /** Whether the `collection` row of [collection] is read-only, as [writeCollection] writes it. */
    internal fun readOnly(
        collection: Id,
        state: AccountState,
        keys: KeyState,
    ): Boolean {
        val access = state.accessOf(store.person, collection)
        val openKey = keys.held.any { key ->
            key.collection == collection && key !in keys.closed && store.holdsKey(collection, key.key)
        }
        return access == null || access == AccessLevel.View || !openKey || state.belowMinimum
    }

    // ---------------------------------------------------------------- one item

    private fun folderShows(folderId: String): Boolean =
        database.folderQueries.getByFolderId(folderId).executeAsOneOrNull()?.accountId == accountId

    /**
     * Writes the `folder` row of the folder [item]; null, and nothing written, where its name
     * does not show or its row's id is another account's.
     */
    private fun writeFolder(
        item: Id,
        answer: FieldAnswers,
        timeOf: (Id) -> ULong?,
    ): String? {
        val owner = database.folderQueries.getByFolderId(ItemIds.text(item)).executeAsOneOrNull()?.accountId
        if (isOthers(owner)) return null
        val folder = mapping.folder(
            accountId = accountId,
            person = store.person,
            item = item,
            values = answer.shownValues(::opened),
            revisionDate = answer.rowRevisionDate(timeOf),
        ) ?: return null
        val revision = store.drawRevision()
        database.folderQueries.insertWithRevision(
            data = folder,
            revision = revision,
            accountId = accountId,
            folderId = folder.folderId,
        )
        written?.recordFolder(folder, revision)
        return folder.folderId
    }

    /**
     * Writes the `cipher` row of [item]; null, and nothing written, where it has none: its
     * `/type` is not received, the row's id is another account's or a kept copy's row (a row of
     * an item never replaces a copy's), or a lower collection the device reads has an item of
     * that id that shows.
     */
    private fun writeCipher(
        item: ItemKey,
        answer: FieldAnswers,
        context: NativeRowContext,
        batchedRevision: Long? = null,
        rebuildingAll: Boolean = false,
    ): String? {
        val collection = item.collection ?: return null
        val cipherId = ItemIds.text(item.item)
        val view = fields.recordView(item, context, rebuilding = batchedRevision != null)
        if (database.nativeCopyQueries.getRowsById(cipherId).executeAsList().isNotEmpty()) return null
        if (context.lowerShows(item)) return null
        if (rebuilding == null) openWinners(answer)
        val row = fields.cipher(item, answer, view, context, ::opened) ?: return null
        database.writeNativeCipher(store, row, batchedRevision, written) ?: return null

        // Only the visible owner of this id can replace its count. A change to the
        // private view alone rewrites this row with both answers in this transaction.
        val count = answer.conflictingFields() + (view?.conflictingFields() ?: 0)
        val conflicts = database.nativeItemConflictQueries
        if (count > 0 && !row.service.deleted && row.deletedDate == null) {
            conflicts.insert(cipherId, accountId, collection.toString(), count.toLong())
        } else if (!rebuildingAll) {
            conflicts.deleteByCipherId(accountId, cipherId)
        }
        return cipherId
    }

    /** Only the required type decides ownership. Optional values cannot hide a readable type. */
    private fun showsRow(
        item: ItemKey,
        answer: FieldAnswers,
    ): Boolean {
        val type = answer.shownValue(TYPE, ::opened) ?: return false
        return mapping.decodeCipher(accountId, checkNotNull(item.collection), item.item, listOf(type), EPOCH) != null
    }

    /** Takes away the row of [item], if it is this account's row of that item. */
    private fun deleteOwnCipher(item: ItemKey) {
        val cipherId = ItemIds.text(item.item)
        val row = database.cipherQueries.getByCipherId(cipherId).executeAsOneOrNull() ?: return
        val own = row.accountId == accountId && row.data_.collectionIds == setOf(item.collection.toString())
        if (own) deleteCipher(cipherId)
    }

    /** Takes away the row of the folder [item], if it is this account's. */
    private fun deleteOwnFolder(item: Id) {
        val folderId = ItemIds.text(item)
        val row = database.folderQueries.getByFolderId(folderId).executeAsOneOrNull() ?: return
        if (row.accountId == accountId) deleteFolder(folderId)
    }

    private fun deleteCipher(cipherId: String) {
        database.cipherQueries.deleteByCipherId(cipherId)
        written?.recordCipherGone(cipherId)
    }

    private fun deleteFolder(folderId: String) {
        database.folderQueries.deleteByFolderId(folderId)
        written?.recordFolderGone(folderId)
    }

    /** Only open visible live values, after resolving row ownership. */
    private fun openWinners(answer: FieldAnswers) {
        val ids = answer.fields.values.mapNotNull { (it.shown as? Shown.Value)?.entry }
            .distinct()
            .filterNot(opened::containsKey)
        if (ids.size < 2) return
        store.forEachHeldPayload(ids) { id, payload ->
            opened[id] = payload.values.associateBy { it.path }
        }
    }

    private fun opened(entry: Id): Map<String, PayloadValue> = opened.getOrPut(entry) {
        store.payloadValues(entry, rebuilding?.currentPayloads?.get(entry)).orEmpty().associateBy { it.path }
    }

    private companion object {
        const val PLACEMENT_BATCH = 256
        val TYPE = FieldPath("/type")
        val EPOCH = Instant.fromEpochMilliseconds(0)
    }
}

/** Only visible rows draw a revision. Repair gaps before the transaction can commit. */
internal fun Database.finishRevisions(
    accountId: String,
    first: Long,
    cipherIds: Array<String?>,
    ensureActive: () -> Unit,
): Set<String> {
    val ids = mutableSetOf<String>()
    for ((slot, id) in cipherIds.withIndex()) {
        if (id == null) continue
        ensureActive()
        if (slot != ids.size) {
            cipherQueries.updateRebuiltRevision(first + ids.size + 1, accountId, id)
        }
        ids += id
    }
    if (ids.isNotEmpty()) nativeAccountStateQueries.advanceRevision(ids.size.toLong(), accountId)
    return ids
}
