package com.artemchep.keyguard.provider.nativeaccount.rows

import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.give.StatementsTaken
import com.artemchep.keyguard.feature.nativeaccount.model.CarriesCutOffs
import com.artemchep.keyguard.feature.nativeaccount.model.CutPage
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.model.Purge
import com.artemchep.keyguard.feature.nativeaccount.model.Revoke
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.Outcome
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeKeptCopies
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeRebuild
import com.artemchep.keyguard.provider.nativeaccount.store.NativeRebuildBudget
import kotlin.time.Instant

/** Local commands add statements. An arrival can also invalidate facts of already held entries. */
internal class NativeStatementChange(
    val added: List<Id>,
    val invalidated: Boolean = false,
    val lostAccess: Boolean = false,
) {
    constructor(taken: StatementsTaken, checked: Boolean) : this(
        added = taken.taken.map { it.id },
        invalidated = checked || taken.dropped.isNotEmpty() || taken.keptBeside.isNotEmpty(),
        lostAccess = taken.losses.isNotEmpty(),
    )
}

/**
 * Only for current rows, before taking any entries from the same arrival. The items whose rows
 * it writes share what the rows read of the account, [chunk] items at a time.
 */
internal class NativeStatementPass(
    private val database: Database,
    private val store: NativeAccountStore,
    private val rows: NativeAccountRows,
    now: Instant,
    ensureActive: () -> Unit,
    private val chunk: Int = CHUNK,
) {
    private val accountId = store.accountId
    private val pass by lazy(LazyThreadSafetyMode.NONE) {
        NativeRebuild(database, store, now, ensureActive, NativeRebuildBudget(null))
    }

    private sealed interface Plan {
        data object Rebuild : Plan
        data object NoRowChanges : Plan
        class PurgeItems(val purges: List<Purge>) : Plan
        class RemoveWriter(
            val device: Id,
            val cut: Boolean,
            val checkTimers: Boolean,
        ) : Plan
        class Stop(val cut: Id?) : Plan
        class RevokeGrant(
            val change: NativeRevocation,
            val grant: Id,
            val collection: Id,
            val readable: Set<Id>,
        ) : Plan
        class StateRows(val collections: List<Id>) : Plan
    }

    /** All checks precede the first write. Only a declined plan calls for the adaptive rebuild. */
    fun apply(change: NativeStatementChange): Boolean {
        when (val plan = Planner().plan(change)) {
            Plan.Rebuild -> return false

            Plan.NoRowChanges -> Unit

            is Plan.PurgeItems -> applyPurges(plan.purges)

            is Plan.RemoveWriter -> applyRemoval(plan)

            is Plan.Stop -> rows.writeStopped(pass, plan.cut) { refresh(it) }

            is Plan.RevokeGrant -> applyRevoke(plan)

            is Plan.StateRows -> {
                rows.writeNames()
                rows.writeCollections(pass, plan.collections)
            }
        }
        return true
    }

    /** Read the current snapshot and all eligibility checks before choosing an operation. */
    private inner class Planner {
        fun plan(change: NativeStatementChange): Plan {
            if (change.invalidated || change.added.isEmpty()) return Plan.Rebuild
            val held = store.statements().statements
            val statements = change.added.mapNotNull(held::get)
            val single = statements.singleOrNull()
            // Completing a removal can change historical verdicts on many chains at once.
            val paged = statements.any { it is CutPage || (it is CarriesCutOffs && it.pages != null) }
            return when {
                paged || statements.size != change.added.size -> Plan.Rebuild
                store.isStopped() -> planStop(single)
                single is Revoke -> planRevoke(single)
                change.lostAccess || NativeKeptCopies(database, store).any() -> Plan.Rebuild
                else -> planIndependent(statements)
            }
        }

        /**
         * New devices without dependent headers and removals of devices without entries need no row work.
         * Statements that add state have their own checks ([NativeStateAddition]).
         */
        private fun planIndependent(statements: List<Statement>): Plan {
            if (!statements.all(::supported)) {
                return if (statements.any(NativeStateAddition::addsState)) planStateRows(statements) else Plan.Rebuild
            }
            val writers = statements.mapNotNull { it.removedDevice() }.distinct().filter { device ->
                database.nativeEntryQueries.hasDeviceEntries(accountId, device.toByteArray()).executeAsOne()
            }
            return when (writers.size) {
                0 -> {
                    val purges = statements.filterIsInstance<Purge>()
                    if (purges.isEmpty()) Plan.NoRowChanges else Plan.PurgeItems(purges)
                }

                1 -> planRemoval(writers.single(), statements)

                else -> Plan.Rebuild
            }
        }

        private fun supported(statement: Statement): Boolean {
            val eligible = when (statement) {
                is DeviceAdd -> statement.id != store.device
                is DeviceRemove, is DeviceCut -> statement.removedDevice() != store.device
                is Purge -> statement.collection in store.giverState().state.collections
                else -> return false
            }
            return eligible && independent(statement)
        }

        private fun independent(statement: Statement): Boolean =
            !database.nativeEntryQueries.rebuildDependsOn(accountId, statement.id.toByteArray()).executeAsOne()

        private fun Statement.removedDevice(): Id? = when (this) {
            is DeviceRemove -> device
            is DeviceCut -> device
            else -> null
        }

        /** The store has already frozen the copy and erased purged payloads in this transaction. */
        private fun planStop(statement: Statement?): Plan {
            val device = checkNotNull(store.device)
            if (statement?.removedDevice() != device) return Plan.Rebuild
            val state = pass.rules.state
            val copies = database.nativeCopyQueries.getCopies(accountId).executeAsList()
            val eligible = state.devices[device]?.active == false && statement.id in state.counting &&
                copies.isNotEmpty() && copies.all { it.loss.contentEquals(statement.id.toByteArray()) } &&
                independent(statement)
            return if (eligible) Plan.Stop((statement as? DeviceCut)?.device) else Plan.Rebuild
        }

        private fun planRemoval(
            device: Id,
            added: List<Statement>,
        ): Plan {
            val state = pass.rules.state
            if (device !in state.devices || added.any { it.removedDevice() != device || it.id !in state.counting }) {
                return Plan.Rebuild
            }
            return Plan.RemoveWriter(
                device = device,
                cut = added.any { it is DeviceCut },
                checkTimers = pass.rules.replacementHoldChanged(device, added.mapTo(mutableSetOf()) { it.id }),
            )
        }

        /** Rewrites only the rows that read statement state: names and stale `collection` rows. */
        private fun planStateRows(statements: List<Statement>): Plan {
            val collections = NativeStateAddition(database, store, rows, pass, statements).collections()
            return collections?.let(Plan::StateRows) ?: Plan.Rebuild
        }

        private fun planRevoke(revoke: Revoke): Plan {
            val collections = rows.readableCollections(pass)
            val change = NativeRevocation(database, store, pass.rules, revoke)
            val collection = change.affected(collections) ?: return Plan.Rebuild
            return Plan.RevokeGrant(change, revoke.grant, collection, collections)
        }
    }

    private fun applyPurges(purges: List<Purge>) {
        val applied = linkedSetOf<ItemKey>()
        for (purge in purges) {
            for (id in purge.items) applied += ItemKey(purge.collection, id)
        }
        refreshAll(applied) { true }
    }

    private fun applyRemoval(plan: Plan.RemoveWriter) {
        val changed = if (plan.cut) pass.prepareDeviceCut(plan.device) else emptySet()
        refreshAll(changed) { true }
        if (plan.checkTimers) {
            val items = database.nativeEntryQueries.getReplacementItems(
                accountId,
                plan.device.toByteArray(),
                store.person.toByteArray(),
            )
            // In the order of the item index, as a read through it gave them; the read gives each once.
            val keys = items.executeAsList()
                .map { row -> ItemKey(Id.of(checkNotNull(row.collection)), Id.of(checkNotNull(row.item))) }
                .sortedWith(compareBy({ it.collection }, { it.item }))
            for (key in keys) {
                if (key !in changed) refresh(key)
            }
        }
    }

    private fun applyRevoke(plan: Plan.RevokeGrant) {
        val lost = plan.collection !in plan.readable
        if (lost) plan.change.clearTimers(plan.collection)
        // Revisit all writers even if the verdict stayed the same (lost-device erasure).
        refreshAll(pass.prepare(plan.grant)) { item -> !lost && item.item != ItemIds.CollectionItem }
        rows.writeRevokedCollection(pass, plan.collection, plan.readable)
        if (lost) plan.change.removeLiveRows(plan.collection, pass.ensureActive)
    }

    /**
     * [refresh] of each of [items], in their order, a chunk at a time: the rows of a chunk's
     * items whose rows are written ([project]) share one read of what the rows read. The pass
     * takes no statement and writes no header between, and the rows it writes change none of it.
     */
    private fun refreshAll(
        items: Collection<ItemKey>,
        project: (ItemKey) -> Boolean,
    ) {
        for (part in items.chunked(chunk)) {
            val projected = part.filter(project)
            val reads = if (projected.isEmpty()) null else rows.outcomeReads(projected.map { it.item })
            for (key in part) refresh(key, reads?.takeIf { project(key) })
        }
    }

    /** Asks and timers of [key] again; and its rows, with [reads], where they are given. */
    private fun refresh(
        key: ItemKey,
        reads: NativeAccountRows.OutcomeReads? = null,
    ) {
        database.nativeAskQueries.deleteByItem(accountId, key.collection?.toByteArray(), key.item.toByteArray())
        val answer = pass.answer(key) ?: return
        if (reads != null) rows.writeStatementItem(Outcome(emptyMap(), mapOf(key to answer)), reads)
    }

    companion object {
        /** The items whose rows share one read of the account. */
        const val CHUNK = 256
    }
}
