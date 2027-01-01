package com.artemchep.keyguard.provider.nativeaccount.pairing

import app.cash.sqldelight.TransactionCallbacks
import app.cash.sqldelight.coroutines.asFlow
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.P2pGroupId
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.core.store.bitwarden.P2pMembership
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.p2psync.crypto.P2pCrypto
import com.artemchep.keyguard.feature.p2psync.model.DeviceFeature
import com.artemchep.keyguard.feature.p2psync.model.RosterDevice
import com.artemchep.keyguard.provider.keyguard.KeyguardAuthorityKey
import com.artemchep.keyguard.provider.keyguard.sync.LocalRoster
import com.artemchep.keyguard.provider.keyguard.sync.localRosterOrNull
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import kotlin.time.Clock

internal data class FirstVaultSync(
    val accountId: String,
    val sender: String,
    val name: String,
    val type: NativeAccountToken.Type,
    val storage: Boolean,
    val state: FirstSyncState,
)

internal sealed interface FirstSyncState {
    data class SendingAcceptance(
        val route: Direction,
        val connected: Boolean,
    ) : FirstSyncState
    data object AwaitingConfirmation : FirstSyncState
    data object AwaitingFirstSync : FirstSyncState
    data object Rejected : FirstSyncState
}

internal fun RosterDevice.supportsInvitations(membership: P2pMembership) =
    membership.device.authority != null && authorityPub.isNotEmpty() && !keys.mlKem1024.isNullOrEmpty()

internal class LinkedPeer(
    val roster: LocalRoster,
    val device: RosterDevice,
    val record: InvitationRecord,
) {
    val enabled get() = roster.membership.network.relayStorage && DeviceFeature.RELAY_STORAGE in roster.caps.features
    val supported get() = device.supportsInvitations(roster.membership)
    val route get() = record.outgoing.route
    val self get() = checkNotNull(roster.self)
}

internal class LinkedVaultStore(
    val db: VaultDatabaseManager,
    private val crypto: P2pCrypto,
    private val clock: Clock,
    private val unlocked: Job,
) {
    val now get() = clock.now().toEpochMilliseconds()

    suspend fun <T> read(block: (Database, List<LinkedPeer>) -> T) = db.mutate(TAG) { database ->
        unlocked.ensureActive()
        block(database, peers(database))
    }.bind()

    fun firstSyncs(
        database: Database,
        peers: List<LinkedPeer>,
        connected: Set<Direction>,
    ) = database.linkedVaultQueries.withoutPeerContact().executeAsList()
        .filterIsInstance<NativeAccountToken>()
        .mapNotNull { token ->
            val invitation = token.invitation ?: return@mapNotNull null
            if (token.device == null) return@mapNotNull null
            val peer = peers.find { it.record.pendingAcceptance == token.id }
            val state = when {
                peer != null && peer.record.published != peer.record.outgoing.revision ->
                    FirstSyncState.SendingAcceptance(peer.route, peer.route in connected)

                peer != null -> FirstSyncState.AwaitingConfirmation

                peers.any { token.id in it.record.rejectedAccounts } -> FirstSyncState.Rejected

                else -> FirstSyncState.AwaitingFirstSync
            }
            FirstVaultSync(
                accountId = token.id,
                sender = peer?.device?.label ?: invitation.deviceName,
                name = invitation.vaultName,
                type = token.type,
                storage = token.relayStorage,
                state = state,
            )
        }
        .sortedByDescending { it.state is FirstSyncState.SendingAcceptance || it.state == FirstSyncState.Rejected }

    fun changes(accountId: String?) = flow {
        val database = db.get().bind()
        val sources = buildList {
            add(database.p2pGroupQueries.getByGroupId(GROUP.id).asFlow())
            add(database.linkedVaultQueries.peers(GROUP.id).asFlow())
            add(database.linkedVaultQueries.withoutPeerContact().asFlow())
            if (accountId != null) {
                add(database.nativeStatementQueries.countByAccountId(accountId).asFlow())
                add(database.profileQueries.getByAccountId(accountId).asFlow())
            }
        }
        combine(sources) { Unit }.collect { emit(it) }
    }

    suspend fun <T> update(
        route: Direction,
        block: TransactionCallbacks.(Database, LinkedPeer) -> T,
    ): T = db.mutate(TAG) { database ->
        database.transactionWithResult {
            unlocked.ensureActive()
            val peer = peers(database, route.to).single { it.route == route }
            check(peer.enabled && peer.supported)
            block(database, peer).also { unlocked.ensureActive() }
        }
    }.bind()

    /** Retirement also runs after a peer has left the active roster. */
    suspend fun blobs(route: Direction): List<String> = db.mutate(TAG) { database ->
        val payload = database.linkedVaultQueries.readPeer(GROUP.id, route.to).executeAsOneOrNull()
            ?: return@mutate emptyList()
        val record = Json.decodeFromString<InvitationRecord>(payload)
        if (record.outgoing.route == route) {
            listOfNotNull(record.outgoing.grant?.header?.blob, record.removeBlob)
        } else {
            emptyList()
        }
    }.bind()

    fun save(
        database: Database,
        record: InvitationRecord,
    ) {
        database.linkedVaultQueries.put(GROUP.id, record.outgoing.route.to, Json.encodeToString(record))
    }

    suspend fun prepare(
        authority: KeyguardAuthorityKey,
        protocol: LinkedVaultProtocol,
    ) = read { database, peers ->
        database.transaction {
            peers.forEach { peer ->
                authority.checkCurrent(peer.roster.membership)
                val record = peer.record
                if (peer.supported && record.needsKeys(now)) {
                    save(database, protocol.prepare(record, authority, now))
                }
            }
        }
    }

    private fun peers(
        database: Database,
        peerId: String? = null,
    ): List<LinkedPeer> {
        val roster = database.localRosterOrNull(GROUP, crypto)
        val self = roster?.self ?: return emptyList()
        return roster.validated.devices.distinctBy { it.id }
            .filter { peerId == null || it.id == peerId }
            .filter { it.id != self.id && roster.activity.isActive(it.id) }
            .map { device ->
                val route = Direction(roster.membership.groupId, self.id, device.id)
                val record = database.linkedVaultQueries.readPeer(GROUP.id, device.id).executeAsOneOrNull()
                    ?.let { Json.decodeFromString<InvitationRecord>(it) }
                    ?.takeIf { it.outgoing.route == route }
                    ?: InvitationRecord(InvitationPacket(route))
                LinkedPeer(roster, device, record)
            }
    }

    private companion object {
        val GROUP = P2pGroupId.AppLink
        const val TAG = "LinkedVault"
    }
}
