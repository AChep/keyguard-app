package com.artemchep.keyguard.provider.nativeaccount.people

import app.cash.sqldelight.coroutines.asFlow
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.sync.NativePeerConnection
import com.artemchep.keyguard.provider.nativeaccount.sync.NativePeers
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlin.time.Instant

/**
 * How this device reaches another device of a native account: whether a session with it runs
 * now, [connected]; and when it last met it, [lastMet]: when the last session with it ended, or,
 * for one before the app started, when it opened, or when an item it left was taken
 * (`nativePeer`), whichever is latest; null where it never did.
 */
data class NativePeerPresence(
    val connected: Boolean,
    val lastMet: Instant?,
)

/**
 * The other devices of a native account as this device reaches them, for a screen: the sessions
 * that run now, and when each device was last met.
 */
class NativeDevicePresence(
    private val db: VaultDatabaseManager,
    private val sessions: NativeSessions,
) {
    private companion object {
        const val TAG = "NativeDevicePresence"
    }

    /**
     * The devices of the account [accountId], by its local id, that a session runs with or that
     * were met, by the id of their `deviceAdd`, each time that changes. Empty where the account
     * is not there.
     */
    fun presence(accountId: String): Flow<Map<Id, NativePeerPresence>> = combine(
        sessions.peerSessions(accountId),
        lastMet(accountId),
    ) { peers, met ->
        (peers.running + met.keys + peers.endedAt.keys).associateWith { device ->
            NativePeerPresence(
                connected = device in peers.running,
                // A session that ended was met later than it opened.
                lastMet = listOfNotNull(met[device], peers.endedAt[device]).maxOrNull(),
            )
        }
    }

    internal fun connection(
        accountId: String,
        device: Id,
    ): Flow<NativePeerConnection?> = sessions.connection(accountId, device)

    /** Follow one peer, together with the end of its most recent session in this unlock. */
    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun contact(
        accountId: String,
        local: Id,
        device: Id,
    ): Flow<NativePeers.Contact> {
        val stored = flow { emit(db.get().bind()) }.flatMapLatest { database ->
            database.nativePeerQueries.getContact(accountId, device.toByteArray()).asFlow().map {
                db.mutate(TAG) { db ->
                    db.transactionWithResult { NativePeers(db, accountId).contact(local, device) }
                }.bind()
            }
        }
        return combine(stored, sessions.lastEnded(accountId, device)) { contact, ended ->
            contact.copy(lastMet = listOfNotNull(contact.lastMet, ended).maxOrNull())
        }.flowOn(Dispatchers.Default).distinctUntilChanged()
    }

    /** When each device of the account [accountId] was last met, each time that changes. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun lastMet(accountId: String): Flow<Map<Id, Instant>> = flow { emit(db.get().bind()) }
        .flatMapLatest { database ->
            database.nativePeerQueries.getByAccountId(accountId).asFlow()
                // Under the vault's lock, as every other read of the account: a transaction of its
                // own beside a writer's is two on one connection, where a platform has but one.
                .map { db.mutate(TAG) { it.transactionWithResult { readLastMet(it, accountId) } }.bind() }
        }
        .flowOn(Dispatchers.Default)
        // A session also records what a device showed, and what it was told.
        .distinctUntilChanged()

    private fun readLastMet(
        database: Database,
        accountId: String,
    ): Map<Id, Instant> = database.nativePeerQueries.getByAccountId(accountId).executeAsList()
        .mapNotNull { row ->
            val lastMet = row.lastMet ?: return@mapNotNull null
            Id.of(row.deviceId) to Instant.fromEpochMilliseconds(lastMet)
        }
        .toMap()
}
