package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.common.exception.NativeItemChangedException
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.keyguard.transport.RelayHoldState
import com.artemchep.keyguard.provider.nativeaccount.link.NativeAccountLink
import com.artemchep.keyguard.provider.nativeaccount.save.NativeItemReads
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.datetime.TimeZone
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** A confirmed obstacle to delivery, observed by one local registration during this unlock. */
sealed interface NativeDeviceIssue {
    val local: Id

    data class VersionMismatch(override val local: Id) : NativeDeviceIssue

    data class RelaySize(override val local: Id) : NativeDeviceIssue

    data class DailyLimit(
        override val local: Id,
        val reset: Instant,
        val relayAvailable: Boolean = false,
        val timeZone: TimeZone = TimeZone.currentSystemDefault(),
    ) : NativeDeviceIssue
}

/**
 * Use only current, device-specific evidence. A relay-wide warning, a cached offer,
 * a person's usage or the absence of a connection cannot diagnose a particular device.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class NativeDeviceDiagnostics(
    private val reads: NativeItemReads,
    private val sessions: NativeSessions,
    private val clock: Clock,
) {
    // The last lease can end with no new link event at vault lock. Retire observers too.
    private val unlocked = MutableStateFlow(true)

    fun close() {
        unlocked.value = false
    }

    fun observe(
        accountId: String,
        link: NativeAccountLink?,
    ): Flow<Map<Id, NativeDeviceIssue>> = unlocked.flatMapLatest { active ->
        if (active) whileUnlocked(accountId, link) else flowOf(emptyMap())
    }.buffer(0).flowOn(Dispatchers.Default).distinctUntilChanged()

    private fun whileUnlocked(
        accountId: String,
        link: NativeAccountLink?,
    ): Flow<Map<Id, NativeDeviceIssue>> {
        val pauses = sessions.senderPauses(accountId).flatMapLatest { senders ->
            if (senders.isEmpty()) flowOf(emptyMap()) else dailyLimits(senders, clock)
        }
        // A released link forgets its negotiations. The session guard still pauses a sender
        // for the rest of today, even between a manual sync and the next foreground lease.
        val mismatches = link?.incompatible ?: flowOf(emptyMap())
        val mailbox = link?.relay?.map { relay ->
            val open = relay?.state as? RelayHoldState.Open
            open?.ticket != null && open.limits.mailboxQueue != null
        }?.distinctUntilChanged() ?: flowOf(false)
        val blocks = link?.mailboxBlocks ?: flowOf(emptyMap())
        return combine(mismatches, pauses, mailbox, blocks, ::Observations).flatMapLatest { issues ->
            // Healthy accounts need no extra database reads, even on the global status path.
            if (issues.mismatches.isEmpty() && issues.pauses.isEmpty() && issues.blocks.isEmpty()) {
                return@flatMapLatest flowOf(emptyMap())
            }
            reads.changes(accountId) { db ->
                if (issues.blocks.isEmpty()) emptyList() else listOf(db.nativeOutboxQueries.countByAccountId(accountId))
            }.map {
                try {
                    reads.locked(accountId) { db, store ->
                        val local = store.device ?: return@locked emptyMap()
                        if (!store.canReadItems()) return@locked emptyMap()
                        val state = store.giverState().state
                        val limited = pendingMailboxBlocks(db, store, issues.blocks)
                        issues.visibleTo(local, limited) { it != local && state.activePeerPerson(it) != null }
                    }
                } catch (_: NativeItemChangedException) {
                    emptyMap()
                }
            }
        }.buffer(0)
    }

    private data class Observations(
        val mismatches: Map<Id, Id>,
        val pauses: Map<Id, NativeDeviceIssue.DailyLimit>,
        val relayAvailable: Boolean,
        val blocks: Map<Id, NativeMailboxBlock>,
    ) {
        fun visibleTo(
            local: Id,
            limited: Set<Id>,
            active: (Id) -> Boolean,
        ): Map<Id, NativeDeviceIssue> = buildMap {
            if (relayAvailable) {
                limited.forEach { peer ->
                    if (active(peer)) put(peer, NativeDeviceIssue.RelaySize(local))
                }
            }
            // Resolve live sync first when it is also blocked. Do not promise relay delivery.
            pauses.forEach { (peer, issue) ->
                if (issue.local == local && active(peer)) {
                    put(peer, issue.copy(relayAvailable = relayAvailable && peer !in limited))
                }
            }
            // Prefer guidance about versions if both apply to the same registration.
            mismatches.forEach { (peer, observedBy) ->
                if (observedBy == local && active(peer)) {
                    put(peer, NativeDeviceIssue.VersionMismatch(local))
                }
            }
        }
    }
}

/** Wake at the UTC boundary. Recheck the wall clock after sleep or a manual time change too. */
internal fun dailyLimits(
    senders: Map<Id, NativeSessions.SenderPause>,
    clock: Clock,
): Flow<Map<Id, NativeDeviceIssue.DailyLimit>> = flow {
    while (true) {
        val now = clock.now()
        val day = intakeDay(now)
        val reset = nextIntakeDay(now)
        val active = buildMap {
            senders.forEach { (peer, pause) ->
                if (pause.local != null && pause.day == day) {
                    put(peer, NativeDeviceIssue.DailyLimit(pause.local, reset))
                }
            }
        }
        emit(active)
        delay(minOf(reset - now, 1.minutes))
    }
}.distinctUntilChanged()
