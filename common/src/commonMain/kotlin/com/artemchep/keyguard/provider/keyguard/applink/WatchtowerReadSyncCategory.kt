package com.artemchep.keyguard.provider.keyguard.applink

import com.artemchep.keyguard.common.model.DAppLinkSyncCategory
import com.artemchep.keyguard.common.model.P2pGroupId
import com.artemchep.keyguard.common.service.watchtower.WatchtowerSyncToken
import com.artemchep.keyguard.common.service.watchtower.recordWatchtowerReads
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.p2psync.model.EntryKind
import com.artemchep.keyguard.feature.p2psync.model.EntryVersion
import com.artemchep.keyguard.feature.p2psync.model.SyncEntry
import com.artemchep.keyguard.feature.p2psync.roster.RosterActivity
import com.artemchep.keyguard.feature.p2psync.string
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/**
 * The Watchtower alerts read on linked apps. An alert is known by its token, see
 * [WatchtowerSyncToken], and each device writes the tokens it shares into its own entries:
 * `{"d": device id, "t": tokens}`, see [WatchtowerReadShards.pack]. A device reads the union
 * of the entries of all devices, so an alert read on any device is read on all. Only one
 * device writes an entry, so no two versions of an entry ever need merging.
 *
 * A device shares the alerts its user read, see `watchtowerThreatOwnRead`, less the ones a
 * device with a lower id shares already. A token goes once its alert changed or went away
 * while its item stayed, after [ABSENT_GRACE]; one whose item is gone, such as with its
 * account, stays for [UNSEEN_TTL]. Of the devices that know the kind, the one with the lowest
 * id takes over the tokens of a device that left, or wrote nothing for [ABANDONED_AFTER], and
 * deletes its entries. A device writes its entries again at least every [REFRESH_AFTER], so
 * it is never taken for gone.
 *
 * The tokens of a device split into shards of at most about [WatchtowerReadShards.SHARD_TOKENS]
 * each, one entry per shard, so that no body outgrows what a version may hold.
 */
// The hooks of a category, and the steps of its upkeep.
@Suppress("TooManyFunctions")
internal class WatchtowerReadSyncCategory(
    private val sha256: (ByteArray) -> ByteArray,
    private val now: () -> Instant,
) : AppSyncCategory {
    companion object {
        private const val BACKFILL_BATCH = 128L
        private const val FIELD_DEVICE = "d"
        private const val FIELD_TOKENS = "t"

        /** How long an alert is gone while its item stays before its token goes. */
        val ABSENT_GRACE: Duration = 14.days

        /** How long a token whose item is gone stays. */
        val UNSEEN_TTL: Duration = 365.days

        /** How often a device writes its entries again, even if nothing changed. */
        val REFRESH_AFTER: Duration = 90.days

        /** How long a device writes nothing before another one takes its tokens over. */
        val ABANDONED_AFTER: Duration = 365.days

        /**
         * How long after an entry was written a device may write it again on its own,
         * rather than for its user: a restored copy of a device would otherwise rewrite
         * its entries in turn with the original, on every pass.
         */
        val REWRITE_INTERVAL: Duration = 1.hours

        /** How often a token whose alert is still here is marked as seen. */
        private val SEEN_INTERVAL: Duration = 1.days

        /** The most tokens a device shares: about 700 KB of entries at most. */
        const val MAX_TOKENS: Long = 65_536L
    }

    // Maintenance is best effort. Reopening the vault permits an early check.
    private var lastUpkeep: Instant? = null

    override val kind: EntryKind get() = EntryKind.WATCHTOWER_READ

    override val category: DAppLinkSyncCategory get() = DAppLinkSyncCategory.WATCHTOWER_READ

    override fun readIds(database: Database): Set<String> {
        val self = selfIdOf(database)
            ?: return emptySet()
        val bits = shardBitsOf(database)
        return entryIdsOf(self, bits).filterIndexedTo(mutableSetOf()) { index, _ ->
            sharedTokens(database, self, bits, index).execute { it.next() }.value
        }
    }

    override fun read(
        database: Database,
        id: String,
    ): JsonObject? {
        val self = selfIdOf(database)
            ?: return null
        val index = entryIdsOf(self).indexOf(id)
        return readShard(database, self, shardBitsOf(database), index)
    }

    /** Returns the body of the shard [index] of [bits] bits of this device [self], or `null` if it shares nothing. */
    private fun readShard(
        database: Database,
        self: String,
        bits: Int,
        index: Int,
    ): JsonObject? {
        if (index !in 0 until (1 shl bits)) return null
        val tokens = sharedTokens(database, self, bits, index).executeAsList()
        return tokens.takeIf { it.isNotEmpty() }?.let {
            buildJsonObject {
                put(FIELD_DEVICE, self)
                put(FIELD_TOKENS, WatchtowerReadShards.pack(tokens))
            }
        }
    }

    private fun sharedTokens(
        database: Database,
        self: String,
        bits: Int,
        index: Int,
    ) = database.watchtowerThreatOwnReadQueries.getShared(
        lower = WatchtowerReadShards.lowerOf(bits, index),
        upper = WatchtowerReadShards.upperOf(bits, index),
        deviceId = self,
    )

    // A shard is bounded by SHARD_TOKENS: an envelope bounds how many a pass writes.
    override fun write(
        database: Database,
        id: String,
        body: JsonObject,
        now: Instant,
        budget: AppSyncWriteBudget,
    ): AppSyncWrite {
        val device = deviceOf(body)
            ?.takeIf { id in entryIdsOf(it) }
            ?: return AppSyncWrite.REFUSED
        return when {
            device == selfIdOf(database) -> AppSyncWrite.WRITTEN

            budget.remainingReads == 0 -> {
                database.watchtowerThreatReadQueries.deferEntry(entryId = id, groupId = P2pGroupId.APP_LINK_ID)
                budget.deferReads()
                AppSyncWrite.WAITING
            }

            else -> tokensOf(body)?.let { writeReceived(database, id, device, it, budget) }
                ?: AppSyncWrite.REFUSED
        }
    }

    /** Keeps the [tokens] the [device] shares in its entry [id], and reads their alerts. */
    private fun writeReceived(
        database: Database,
        id: String,
        device: String,
        tokens: List<String>,
        budget: AppSyncWriteBudget,
    ): AppSyncWrite {
        val dao = database.watchtowerThreatReadQueries
        val current = dao.getTokensByEntryId(entryId = id).executeAsList().toSet()
        val next = tokens.toSet()
        val removed = current - next
        val missing = next - current
        val limit = budget.takeReads(removed.size + missing.size)
        val dropped = removed.take(limit)
        dropped.forEach { token -> dao.deleteToken(entryId = id, token = token) }
        reclaim(database, dropped)
        val added = missing.take(limit - dropped.size)
        added.forEach { token ->
            dao.insert(
                entryId = id,
                deviceId = device,
                token = token,
                groupId = P2pGroupId.APP_LINK_ID,
            )
        }
        // Only the new tokens: an alert its user marked as unread here stays so.
        added.chunked(MAX_BIND_ARGS).forEach { chunk ->
            database.watchtowerThreatQueries.markAsReadByTokens(tokens = chunk)
        }
        if (limit < removed.size + missing.size) {
            dao.deferEntry(entryId = id, groupId = P2pGroupId.APP_LINK_ID)
            return AppSyncWrite.WAITING
        }
        dao.finishEntry(entryId = id)
        return AppSyncWrite.WRITTEN
    }

    private fun reclaim(
        database: Database,
        dropped: List<String>,
    ) {
        dropped.chunked(MAX_BIND_ARGS).forEach { tokens ->
            database.watchtowerThreatOwnReadQueries.importByTokens(
                now = now().toEpochMilliseconds(),
                groupId = P2pGroupId.APP_LINK_ID,
                tokens = tokens,
            )
        }
    }

    override fun delete(
        database: Database,
        id: String,
        budget: AppSyncWriteBudget,
    ) {
        writeReceived(database, id, "", emptyList(), budget)
    }

    // The ids name their device: a record is never another one.
    override fun changeId(
        database: Database,
        id: String,
        newId: String,
    ) = Unit

    /** The newest live version its device wrote: no other device may change an entry. */
    override fun bodyOf(entry: SyncEntry): JsonObject? = ownerVersionOf(entry)?.body

    /** Existing reports acquire tokens on linking or upgrading without a new scan. */
    fun backfill(
        database: Database,
        tokens: WatchtowerSyncToken,
        budget: AppSyncWriteBudget,
    ) {
        val queries = database.watchtowerThreatQueries
        val rows = queries.getMissingTokens(limit = BACKFILL_BATCH).executeAsList()
        for (row in rows) {
            val token = tokens.of(row.cipherData.service.remote?.id, row.type, row.alertValue)
            queries.setToken(syncToken = token, cipherId = row.cipherId, type = row.type)
        }
        database.recordWatchtowerReads(rows.map { it.cipherId }, now().toEpochMilliseconds())
        if (rows.size.toLong() == BACKFILL_BATCH) budget.deferReads()
    }

    /**
     * Brings what this device shares up to date, takes over the tokens of the devices that
     * are gone, and returns the entries of this device to write again or to delete.
     */
    fun maintain(
        database: Database,
        entries: Collection<SyncEntry>,
        self: String,
        activity: RosterActivity,
        budget: AppSyncWriteBudget,
    ): Map<String, JsonObject?> {
        val dao = database.watchtowerThreatOwnReadQueries
        val deleted = takeOver(database, entries, self, activity, budget)
        if (budget.readsDeferred) return emptyMap()
        val count = dao.count().executeAsOne()
        val previous = lastUpkeep
        val time = now()
        val due = previous == null || time - previous >= SEEN_INTERVAL
        if (count > MAX_TOKENS || (count > 0 && due)) {
            upkeep(database)
            lastUpkeep = time
        }
        val pending = dao.getPending().executeAsList()
        val bits = shardBitsOf(database)
        // Moving tokens across a shard boundary or taking ownership requires all
        // replacement entries before any old entry can be removed. Otherwise a
        // user read only changes the shards of its tokens.
        val resized = WatchtowerReadShards.shardBitsOf(count - pending.size) != bits
        val reconcile = deleted.isNotEmpty() || resized || count > MAX_TOKENS
        val changed = changesOf(
            database = database,
            entries = entries,
            self = self,
            shards = pending
                .takeIf { it.isNotEmpty() && !reconcile }
                ?.mapTo(mutableSetOf()) { token -> WatchtowerReadShards.indexOf(bits, token) },
            immediate = reconcile || pending.isNotEmpty(),
        )
        return changed + deleted.associateWith { null }
    }

    /**
     * Shares the read alerts no device shares yet, and drops the tokens whose alert went
     * away, see `watchtowerThreatOwnRead`.
     */
    private fun upkeep(database: Database) {
        val now = now().toEpochMilliseconds()
        val dao = database.watchtowerThreatOwnReadQueries
        dao.refreshCurrent(now = now, staleBefore = now - SEEN_INTERVAL.inWholeMilliseconds)
        dao.markAbsent(now = now)
        dao.deleteAbsentBefore(before = now - ABSENT_GRACE.inWholeMilliseconds)
        dao.deleteUnseenBefore(before = now - UNSEEN_TTL.inWholeMilliseconds)
        if (dao.count().executeAsOne() > MAX_TOKENS) dao.trim(limit = MAX_TOKENS)
    }

    /**
     * Takes over the tokens of the devices that left the group, or wrote nothing for
     * [ABANDONED_AFTER], and returns the ids of their entries to delete. Of the other
     * active devices that know the kind, the one with the lowest id does it. A device taken
     * for gone by mistake writes its entries again over the delete.
     */
    private fun takeOver(
        database: Database,
        entries: Collection<SyncEntry>,
        self: String,
        activity: RosterActivity,
        budget: AppSyncWriteBudget,
    ): Set<String> {
        val now = now()
        val gone = entries
            .mapNotNull { entry -> ownerVersionOf(entry)?.let { owner -> entry.id to owner } }
            .filter { (_, owner) ->
                owner.writer != self && (
                    !activity.isActive(owner.writer) || now - writtenAt(owner) > ABANDONED_AFTER
                    )
            }
        val goneIds = gone.mapTo(mutableSetOf()) { (_, owner) -> owner.writer }
        val taker = (activity.activeIdsSupporting(kind) - goneIds).minOrNull()
        // On joining, and after an interrupted receive, an entry may not have
        // reached the local alerts yet. Finish applying it before transferring
        // ownership. Already applied tokens preserve a local mark-as-unread.
        val ready = taker == self && gone.all { (id, owner) ->
            val tokens = tokensOf(owner.body) ?: return@all true
            writeReceived(database, id, owner.writer, tokens, budget) == AppSyncWrite.WRITTEN
        }
        if (!ready) return emptySet()
        gone.forEach { (id, _) ->
            database.watchtowerThreatOwnReadQueries.adoptEntry(entryId = id, now = now.toEpochMilliseconds())
            database.watchtowerThreatReadQueries.deleteByEntryId(entryId = id)
        }
        return gone.mapTo(mutableSetOf()) { (id, _) -> id }
    }

    /**
     * Returns the entries of this device [self] that do not hold what it shares, by id: the
     * body to write, or `null` to delete a live entry of a shard that shares nothing now.
     * Checks only the given [shards], or all of them if `null`.
     */
    private fun changesOf(
        database: Database,
        entries: Collection<SyncEntry>,
        self: String,
        shards: Set<Int>?,
        immediate: Boolean,
    ): Map<String, JsonObject?> {
        val bits = shardBitsOf(database)
        val byId = entries.associateBy { it.id }
        return buildMap {
            entryIdsOf(self).forEachIndexed { index, id ->
                if (shards != null && index !in shards) return@forEachIndexed
                val local = readShard(database, self, bits, index)
                val entry = byId[id]
                val changed = when {
                    local == null -> entry != null && !entry.deleted
                    entry == null -> true
                    else -> isStale(entry, local, immediate)
                }
                if (changed) put(id, local)
            }
        }
    }

    /**
     * `true` if the [entry] of this device needs the [local] body written again: it is
     * deleted, another device wrote over it, or it was not written for [REFRESH_AFTER]; or
     * it holds other tokens, and was written at least [REWRITE_INTERVAL] ago.
     */
    private fun isStale(
        entry: SyncEntry,
        local: JsonObject,
        immediate: Boolean,
    ): Boolean {
        val owner = ownerVersionOf(entry)
            ?: return true
        val age = now() - writtenAt(owner)
        // Packing is canonical: the same tokens are the same text.
        val differs = owner.body[FIELD_TOKENS] != local[FIELD_TOKENS]
        return age > REFRESH_AFTER || (differs && (immediate || age >= REWRITE_INTERVAL))
    }

    /** Returns the newest live version of the [entry] that the device it names wrote. */
    private fun ownerVersionOf(entry: SyncEntry): EntryVersion? = entry
        .normalized()
        .versions
        .filter { deviceOf(it.body) == it.writer && entry.id in entryIdsOf(it.writer) }
        .maxByOrNull { it.stamp }

    private fun writtenAt(version: EntryVersion): Instant = Instant.fromEpochMilliseconds(version.stamp.wall)

    private fun shardBitsOf(database: Database): Int {
        val count = database.watchtowerThreatOwnReadQueries.count().executeAsOne()
        return WatchtowerReadShards.shardBitsOf(count)
    }

    private fun entryIdsOf(
        device: String,
        bits: Int = WatchtowerReadShards.MAX_SHARD_BITS,
    ): List<String> = List(1 shl bits) { index -> WatchtowerReadShards.entryIdOf(device, index, sha256) }

    private fun selfIdOf(database: Database): String? = database.appLinkMembershipOrNull()?.device?.deviceId

    private fun deviceOf(body: JsonObject): String? = body.string(FIELD_DEVICE)
        ?.takeIf { it.isNotEmpty() }

    /** Returns the tokens of the [body], or `null` if it holds none that [WatchtowerReadShards.pack] wrote. */
    private fun tokensOf(body: JsonObject): List<String>? = body.string(FIELD_TOKENS)
        ?.let(WatchtowerReadShards::unpackOrNull)
}

/** Stays below SQLite's traditional limit of 999 bound arguments. */
private const val MAX_BIND_ARGS = 500
