package com.artemchep.keyguard.provider.nativeaccount.pairing

import app.cash.sqldelight.TransactionCallbacks
import com.artemchep.keyguard.common.exception.PasswordMismatchException
import com.artemchep.keyguard.common.exception.Readable
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.model.NoAnalytics
import com.artemchep.keyguard.common.model.P2pGroupId
import com.artemchep.keyguard.common.model.isActive
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetPurchased
import com.artemchep.keyguard.common.util.useAndClear
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.crypto.staging.DefaultStagingSpoolFactory
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonPublicKey
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.give.owedByEnds
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pair.AddDeviceMember
import com.artemchep.keyguard.feature.nativeaccount.pair.LinkedSender
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingFailure
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingPurpose
import com.artemchep.keyguard.feature.p2psync.crypto.P2pCrypto
import com.artemchep.keyguard.feature.p2psync.model.RosterDevice
import com.artemchep.keyguard.provider.bitwarden.usecase.internal.AddAccountUtils
import com.artemchep.keyguard.provider.bitwarden.usecase.keyguardDeviceFingerprint
import com.artemchep.keyguard.provider.keyguard.KeyguardAuthorityKey
import com.artemchep.keyguard.provider.keyguard.KeyguardAuthorityKeys
import com.artemchep.keyguard.provider.keyguard.canPairThroughRelay
import com.artemchep.keyguard.provider.keyguard.isSelfHostedRelay
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardRelayDefaults
import com.artemchep.keyguard.provider.nativeaccount.NativeAccountCleanup
import com.artemchep.keyguard.provider.nativeaccount.crypto.nativeDeviceSigningKey
import com.artemchep.keyguard.provider.nativeaccount.crypto.nativeSigningKey
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeApproval
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeKeyWrapping
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeSigningAction
import com.artemchep.keyguard.provider.nativeaccount.link.isLinkable
import com.artemchep.keyguard.provider.nativeaccount.link.linkableToken
import com.artemchep.keyguard.provider.nativeaccount.link.relayEndpoint
import com.artemchep.keyguard.provider.nativeaccount.pairing.NativePairingException.Reason
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutbox
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutboxIds
import com.artemchep.keyguard.provider.nativeaccount.store.leaveActiveReceivers
import com.artemchep.keyguard.provider.nativeaccount.sync.NATIVE_OWED_ENTRIES
import com.artemchep.keyguard.provider.nativeaccount.sync.NATIVE_OWED_STATEMENTS
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeDeviceEnrolment
import com.artemchep.keyguard.provider.nativeaccount.sync.NativePeers
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeRemovals
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessions
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.error_linked_vault_premium_account
import com.artemchep.keyguard.res.error_linked_vault_premium_relay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlin.io.encoding.Base64
import kotlin.time.Clock

/** The vault identity reviewed before approval. Never retain the token or the wrapped keys in UI state. */
internal class InvitationSource(
    val id: String,
    private val device: String?,
    val type: NativeAccountToken.Type,
    val name: String,
    val relay: String?,
    val refusal: Reason?,
) {
    fun matches(token: NativeAccountToken) = id == token.id && device == token.device && relay == token.relayUrl
}

/** Derive a snapshot from a single record, without retaining the record itself. */
internal class VaultDestination(
    device: RosterDevice,
    record: InvitationRecord,
    now: Long,
    private val lifetime: Long?,
    val enabled: Boolean,
    val fingerprint: String,
    val lastSeen: Long?,
    val incoming: Grant?,
    val held: Boolean,
    val source: InvitationSource? = null,
    val alreadyAdded: Boolean = false,
    val linkRelay: String? = null,
    compatible: Boolean = true,
    val needsRelayToken: Boolean = false,
    val reconnectId: String? = null,
) {
    val route = record.outgoing.route
    val label = device.label
    val platform = device.platform
    val unsupported = !compatible ||
        ((platform == "wear" || platform == "ios") && record.incoming.key == null && incoming == null)
    val ready = enabled && lifetime != null
    val prepared = record.prepared(now)
    val needsSetup = enabled && !unsupported && !prepared
    val missed = record.missed(now)

    val key = record.availableKey(now)
    val sent = record.outgoing.grant
    val confirmed = record.published == record.outgoing.revision
    val ownGrant = source != null && record.accountId == source.id
    val result = record.result.takeIf { ownGrant }
    val starts = incoming?.header?.created?.takeIf { it > now }
    val pending = incoming?.takeIf { starts == null }
    val expires = expiresAt(now)

    fun expiresAt(now: Long): Long? = if (ready && key != null) {
        LinkedVaultProtocol.deadline(now, requireNotNull(lifetime), key)
    } else {
        null
    }
}

internal class InvitationOverview(
    val peers: List<VaultDestination>,
    val firstSyncs: List<FirstVaultSync>,
) {
    val hasPending = peers.any { it.incoming != null && it.enabled }
    val firstSync = firstSyncs.firstOrNull()
}

@Suppress("LongParameterList", "TooManyFunctions")
internal class LinkedVaultInvitations(
    db: VaultDatabaseManager,
    private val crypto: P2pCrypto,
    private val authorityKeys: KeyguardAuthorityKeys,
    private val enrolment: NativeDeviceEnrolment,
    private val wrapping: NativeKeyWrapping,
    private val sessions: NativeSessions,
    private val cleanup: NativeAccountCleanup,
    private val getPurchased: GetPurchased,
    private val getAccounts: GetAccounts,
    private val unlocked: Job,
    private val clock: Clock = Clock.System,
) {
    private val store = LinkedVaultStore(db, crypto, clock, unlocked)
    private val primitives = enrolment.primitives
    private val protocol = LinkedVaultProtocol(crypto, primitives)
    private val channels = MutableStateFlow<Map<Direction, LinkedVaultMailbox>>(emptyMap())

    // All unlocked surfaces share the same observers. Drop the snapshot when the last one leaves.
    private val inbox = observe(null).shareIn(
        CoroutineScope(unlocked + Dispatchers.Default),
        SharingStarted.WhileSubscribed(replayExpirationMillis = 0),
        replay = 1,
    )

    val hasPending = inbox.map { it.hasPending }.distinctUntilChanged()

    /** Whether a vault can be offered to another device by an invitation: it needs a link to that device. */
    val hasLinkedDevices = inbox.map { it.peers.isNotEmpty() }.distinctUntilChanged()

    fun overview(accountId: String? = null) = if (accountId == null) inbox else observe(accountId)

    suspend fun connected(
        channel: LinkedVaultMailbox,
        block: suspend () -> Unit,
    ) {
        channels.update { it + (channel.route to channel) }
        try {
            block()
        } finally {
            channels.update { if (it[channel.route] === channel) it - channel.route else it }
        }
    }

    fun refresh(peers: Set<String>? = null) {
        channels.value.forEach { (route, channel) ->
            if (peers == null || route.to in peers) channel.request()
        }
    }

    suspend fun prepare(authority: KeyguardAuthorityKey) {
        store.prepare(authority, protocol)
        refresh()
    }

    /** Avoid a second password derivation for unlinked devices and already prepared links. */
    suspend fun prepareOnUnlock(password: String) {
        val missing =
            store.read { _, peers -> peers.any { it.supported && it.enabled && it.record.needsKeys(store.now) } }
        if (missing) enable(password)
    }

    suspend fun enable(password: String) {
        authorityKeys.openOwn(store.db, P2pGroupId.AppLink, password).use { prepare(it) }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observe(accountId: String?) = combine(store.changes(accountId), channels) { _, available -> available }
        .transformLatest { available ->
            // Re-evaluate both edges of the window, including a sender clock ahead of ours.
            while (true) {
                val snapshot = readOverview(accountId, available)
                emit(snapshot)
                val deadline = snapshot.peers
                    .flatMap { listOfNotNull(it.starts, it.pending?.header?.expires, it.key?.expires) }
                    .minOrNull() ?: break
                delay((deadline - store.now + 1).coerceAtLeast(1L))
            }
        }.flowOn(Dispatchers.Default)

    private suspend fun readOverview(
        accountId: String?,
        available: Map<Direction, LinkedVaultMailbox>,
    ) = store.read { database, peers ->
        val now = store.now
        val token = accountId?.let { linkableToken(database, it) }
        val heldAccounts by lazy { database.nativeTokens() }
        // Check the sender once per snapshot and share the statements across its destinations.
        val account = token?.let { NativeAccountStore(database, it, primitives) }
        val source = token?.let {
            InvitationSource(
                id = it.id,
                device = it.device,
                type = it.type,
                name = database.name(it.id),
                relay = it.relayUrl,
                refusal = account?.invitationRefusal(),
            )
        }
        val destinations = peers.map { peer ->
            val incoming = if (peer.supported) protocol.offered(peer.record, now) else null
            val existing = incoming?.let { grant -> heldAccounts.find { it.account == grant.header.account } }
            val reconnect = existing?.takeIf { database.canReconnect(it, requireNotNull(incoming).header) }
            VaultDestination(
                device = peer.device,
                record = peer.record,
                now = now,
                lifetime = available[peer.route]?.lifetime,
                enabled = peer.enabled,
                linkRelay = peer.roster.membership.network.relayUrl,
                compatible = peer.supported,
                needsRelayToken = incoming != null && reconnect == null && peer.needsRelayToken(incoming.header),
                fingerprint = keyguardDeviceFingerprint(crypto, peer.device.noisePub),
                lastSeen = database.p2pPeerStateQueries.getByDeviceId(P2pGroupId.APP_LINK_ID, peer.device.id)
                    .executeAsOneOrNull()?.lastSeenAt,
                incoming = incoming,
                held = existing != null && reconnect == null,
                reconnectId = reconnect?.id,
                source = source,
                alreadyAdded = account?.hasAdded(peer.record) == true,
            )
        }
        val firstSyncs = if (accountId == null) store.firstSyncs(database, peers, available.keys) else emptyList()
        InvitationOverview(destinations, firstSyncs)
    }

    private fun NativeAccountStore.hasAdded(record: InvitationRecord): Boolean {
        val device = record.addedDevices[accountId] ?: return false
        return giverState().state.isActiveDeviceOf(Id.parseHex(device), person)
    }

    fun retryAcceptance(route: Direction): Boolean {
        val channel = channels.value[route] ?: return false
        channel.request()
        return true
    }

    private fun Database.name(id: String) =
        profileQueries.getByAccountId(id).executeAsOneOrNull()?.data_?.name.orEmpty()

    private fun Database.nativeTokens() = accountQueries.get().executeAsList()
        .mapNotNull { it.data_ as? NativeAccountToken }

    // The original link may be gone. Only a verified invitation for this same identity
    // can introduce a locally installed device which has never synced.
    private fun Database.canReconnect(
        token: NativeAccountToken,
        header: GrantHeader,
    ) = token.isLinkable && token.installedBeforePeer && token.invitation != null &&
        token.account == header.account && token.person == header.person &&
        nativePeerQueries.getByAccountId(token.id).executeAsList().none { it.lastMet != null }

    suspend fun checkEligibility(
        relay: String?,
        adding: Boolean,
        linkRelay: String? = relay,
    ) {
        val premium = getPurchased().first()
        if (!canPairThroughRelay(premium, relay) || !canPairThroughRelay(premium, linkRelay)) {
            throw LinkedVaultPremiumException()
        }
        if (adding && !premium.isActive && AddAccountUtils.getPremiumAddAccountPredicateIo(getAccounts).bind()) {
            throw LinkedVaultPremiumException(accountLimit = true)
        }
    }

    private fun NativeAccountStore.invitationRefusal(): Reason? {
        if (isStopped()) return Reason.STOPPED
        return when (AddDeviceMember.refusal(statements())) {
            PairingFailure.BelowMinimum -> Reason.UPDATE_REQUIRED
            null -> null
            else -> Reason.HISTORY_INCOMPLETE
        }
    }

    private fun Database.activeSender(
        target: VaultDestination,
        peer: LinkedPeer,
        expected: NativeAccountToken? = null,
    ): NativeAccountToken {
        val source = requireNotNull(target.source)
        val token = linkableToken(this, source.id) ?: throw NativePairingException(Reason.GONE)
        val account = NativeAccountStore(this, token, primitives)
        val reason = when {
            token.relayEndpoint() == null -> Reason.GONE
            expected != null && token != expected -> Reason.ACCOUNT_CHANGED
            !source.matches(token) || name(source.id) != source.name -> Reason.ACCOUNT_CHANGED
            peer.device.label != target.label -> Reason.ACCOUNT_CHANGED
            peer.record.availableKey(store.now) != target.key -> Reason.ACCOUNT_CHANGED
            account.hasAdded(peer.record) -> Reason.ACCOUNT_CHANGED
            else -> account.invitationRefusal()
        }
        if (reason != null) throw NativePairingException(reason)
        return token
    }

    /** Publish only the encrypted history before committing the actual grant to the durable outbox. */
    suspend fun send(
        target: VaultDestination,
        action: NativeSigningAction.Pair,
        approval: NativeApproval,
    ) = withContext(Dispatchers.Default) {
        val key = requireNotNull(target.key)
        val source = requireNotNull(target.source)
        val accountId = source.id
        val token = store.update(target.route) { db, peer -> db.activeSender(target, peer) }
        checkEligibility(token.relayUrl, adding = false, linkRelay = target.linkRelay)
        val channel = channels.value[target.route] ?: throw LinkedVaultRelayException()
        val approved = approval.open(token, wrapping, action) ?: throw PasswordMismatchException()
        val (grant, blob) = approved.use { opened ->
            NativePairingStages(DefaultStagingSpoolFactory()) { unlocked.ensureActive() }.use { stages ->
                val history = store.update(target.route) { db, peer ->
                    db.activeSender(target, peer, token)
                    db.checkPairingCapacity(accountId, PairingPurpose.AddDevice)
                    stages.statements(NativeAccountStore(db, token, primitives))
                }
                protocol.issue(
                    token,
                    source.name,
                    opened.secret,
                    key,
                    history,
                    store.now,
                    channel.lifetime,
                )
            }
        }
        if (channels.value[target.route] !== channel) throw LinkedVaultRelayException()
        channel.upload(grant, blob)
        runCatchingNonFatal {
            store.update(target.route) { db, peer ->
                val record = peer.record
                db.activeSender(target, peer, token)
                if (channels.value[target.route] !== channel) throw LinkedVaultRelayException()
                if (store.now >= grant.header.expires) throw LinkedVaultRelayException(gone = true)
                val packet = record.outgoing.copy(grant = grant, consumed = key.generation, expiredAt = null)
                val next = record.change(packet)
                channel.checkSize(next.outgoing)
                store.save(db, next.copy(accountId = accountId, result = null))
            }
        }.onFailure {
            // Cancellation can race a successful commit. Only discard a failed write.
            channel.discard(grant.header.blob)
        }.getOrThrow()
        channel.request()
    }

    suspend fun withdraw(target: VaultDestination) {
        store.update(target.route) { db, peer ->
            val grant = requireNotNull(target.sent)
            val record = peer.record
            require(record.outgoing.grant == grant)
            store.save(db, record.finish(grant, InvitationRecord.Result.Withdrawn))
        }
        channels.value[target.route]?.request()
    }

    suspend fun decline(target: VaultDestination) {
        store.update(target.route) { db, peer ->
            val grant = requireNotNull(target.pending)
            val record = peer.record
            require(protocol.pending(record, store.now) == grant)
            val reply = GrantReply(protocol.grantId(grant))
            val next = record.advance()
            store.save(db, next.copy(outgoing = next.outgoing.copy(reply = reply)))
        }
        channels.value[target.route]?.request()
    }

    /** The account, consumption of this key and the signed reply commit together. */
    suspend fun accept(
        target: VaultDestination,
        password: String,
        relayToken: String? = null,
    ) = withContext(Dispatchers.Default) {
        val grant = requireNotNull(target.pending)
        val header = grant.header
        checkEligibility(header.relay, adding = target.reconnectId == null, linkRelay = target.linkRelay)
        cleanup.finish().bind()
        val channel = channels.value[target.route] ?: throw LinkedVaultRelayException()
        val blob = channel.download(grant)
        require(Base64.encode(crypto.sha256(blob)) == header.hash)
        authorityKeys.openOwn(store.db, P2pGroupId.AppLink, password).use { authority ->
            val peer = store.update(target.route) { db, current ->
                checkAccept(db, current, authority, grant, target.reconnectId)
                current
            }
            NativePairingStages(DefaultStagingSpoolFactory()) { unlocked.ensureActive() }.use { stages ->
                enrolment.newDeviceKeys(peer.self.label, peer.self.platform).use { keys ->
                    val digest = protocol.digest(grant)
                    val (joined, token) = protocol.open(peer.record, authority, grant) { fileKey, secrets ->
                        val history = protocol.history.open(blob, fileKey, stages.create())
                        val joined = protocol.enrollment.join(
                            header.sender(),
                            history,
                            digest,
                            PublicBytes(Base64.decode(grant.proof)),
                            keys.joining,
                            secrets,
                            ::nativeSigningKey,
                            ::refuseHistory,
                        )
                        if (target.reconnectId != null) return@open joined to null
                        val local = enrolment.token(joined, keys, null, password)
                        joined to peer.configure(local, header, relayToken)
                    }
                    val reply = token?.let {
                        val add = joined.deviceAdd
                        signReply(keys.signingSeed, digest, add.statement.id, add.bytes)
                    }
                    store.update(target.route) { db, current ->
                        val existing = checkAccept(db, current, authority, grant, target.reconnectId)
                        val introduction = existing?.let { reintroduce(db, it, digest) } ?: requireNotNull(reply)
                        val local = existing ?: requireNotNull(token)
                        // The sender may already have approved a second vault for the spare.
                        val next = protocol.prepare(current.record.advance(), authority, store.now)
                            .accepted(local, grant, introduction)
                        channel.checkSize(next.outgoing)
                        val inviter = Id.parseHex(header.device)
                        if (existing == null) {
                            enrolment.install(db, local, joined, clock.now(), firstPeer = inviter)
                        } else {
                            NativePeers(db, local.id).prioritize(inviter, clock.now())
                        }
                        store.save(db, next)
                        afterCommit { sessions.changed(local.id) }
                    }
                }
            }
        }
        channel.request()
    }

    private fun refuseHistory(failure: PairingFailure): Nothing {
        val reason = if (failure == PairingFailure.BelowMinimum) Reason.UPDATE_REQUIRED else Reason.REFUSED
        throw NativePairingException(reason)
    }

    /** A fresh, verified invitation can reconnect the original device without replacing local edits. */
    private fun reintroduce(
        db: Database,
        token: NativeAccountToken,
        digest: ByteArray,
    ): GrantReply {
        val account = NativeAccountStore(db, token, primitives)
        account.invitationRefusal()?.let { throw NativePairingException(it) }
        val device = requireNotNull(account.device)
        val statement = requireNotNull(account.statementBytes(device))
        val keys = token.deviceKeys as NativeAccountToken.DeviceKeys.InVault
        return Base64.decode(keys.signingSeed).useAndClear { signReply(it, digest, device, statement) }
    }

    private fun signReply(
        seed: ByteArray,
        digest: ByteArray,
        device: Id,
        statement: ByteArray,
    ): GrantReply {
        val proof = protocol.enrollment.signReply(nativeDeviceSigningKey(primitives, seed), digest, device)
        return GrantReply(Base64.encode(digest), Base64.encode(statement), Base64.encode(proof))
    }

    private fun LinkedPeer.configure(
        token: NativeAccountToken,
        header: GrantHeader,
        relayToken: String?,
    ) = token.copy(
        relayUrl = header.relay,
        iceUrl = header.ice,
        relayAccessToken = endpoint(header).token ?: relayToken?.takeIf { needsRelayToken(header) },
        relayStorage = header.storage,
        installedBeforePeer = true,
        invitation = NativeAccountToken.Invitation(deviceName = device.label, vaultName = header.name),
    )

    private fun InvitationRecord.accepted(
        token: NativeAccountToken,
        grant: Grant,
        reply: GrantReply,
    ) = copy(
        outgoing = outgoing.copy(reply = reply),
        addedDevices = addedDevices + (token.id to grant.header.device),
        pendingAcceptance = token.id,
        rejectedAccounts = rejectedAccounts - token.id,
    )

    private fun LinkedPeer.endpoint(header: GrantHeader) =
        KeyguardRelayDefaults.endpointOfCode(header.relay, header.ice, roster.membership.network)

    private fun LinkedPeer.needsRelayToken(header: GrantHeader) =
        isSelfHostedRelay(header.relay) && endpoint(header).webSocketUrl !=
            KeyguardRelayDefaults.endpoint(roster.membership.network).webSocketUrl

    private fun checkAccept(
        db: Database,
        peer: LinkedPeer,
        authority: KeyguardAuthorityKey,
        grant: Grant,
        reconnectId: String?,
    ): NativeAccountToken? {
        authority.checkCurrent(peer.roster.membership)
        check(protocol.pending(peer.record, store.now) == grant)
        val account = grant.header.account
        db.nativeTokens().firstOrNull { it.account == account }?.let {
            if (it.id == reconnectId && db.canReconnect(it, grant.header)) return it
            throw NativePairingException(Reason.HELD)
        }
        check(reconnectId == null)
        if (!cleanup.isFinished(db, account)) {
            throw NativePairingException(
                Reason.CLEANUP_PENDING,
            )
        }
        return null
    }

    suspend fun blobs(route: Direction) = store.blobs(route)

    suspend fun unavailable(packet: InvitationPacket) = store.update(packet.route) { db, peer ->
        if (peer.record.outgoing == packet) {
            store.save(db, peer.record.finish(requireNotNull(packet.grant), InvitationRecord.Result.Unavailable))
        }
    }

    suspend fun current(packet: InvitationPacket) = store.update(packet.route) { db, peer ->
        packet == peer.record.outgoing && peer.record.checkGrant(db) == peer.record
    }

    suspend fun published(packet: InvitationPacket) = store.update(packet.route) { db, peer ->
        val record = peer.record
        if (record.outgoing == packet) {
            store.save(db, record.copy(published = packet.revision, removeBlob = null))
        }
    }

    suspend fun exchange(
        route: Direction,
        received: InvitationPacket?,
    ): InvitationRecord = sessions.takingRemovals { removals ->
        store.update(route) { db, peer ->
            val old = peer.record
            var record = old
            if (received != null && received.revision > old.incoming.revision) {
                // A bad envelope must not stall independent outgoing work.
                if (runCatchingNonFatal { protocol.validate(received, old.incoming, peer.device) }.isSuccess) {
                    record = old.receive(received)
                }
            }
            record = record.retireSpent(store.now)
            val reply = record.incoming.reply
            if (reply != null && record.outgoing.ack != reply.digest) {
                record = answer(db, record, reply, removals)
            }
            // The receiver replaces its keys and queues any acceptance in the same transaction.
            // Once it no longer advertises a key, no new reply for it can arrive.
            val keys = listOfNotNull(record.incoming.key, record.incoming.spare)
            record = record.copy(
                closed = record.closed.filter { offer ->
                    offer.digest == reply?.digest || keys.any { it.key.generation == offer.generation }
                },
            )
            record = record.checkGrant(db)
            if (record != old) store.save(db, record)
            record
        }
    }

    private fun InvitationRecord.checkGrant(db: Database): InvitationRecord {
        val grant = outgoing.grant ?: return this
        val account = linkableToken(db, requireNotNull(accountId))?.takeIf {
            it.device == grant.header.device && it.account == grant.header.account && it.relayEndpoint() != null
        }?.let { NativeAccountStore(db, it, primitives) }
        return when {
            account == null || account.isStopped() || account.isBelowMinimum() ->
                finish(grant, InvitationRecord.Result.Withdrawn)

            account.hasAdded(this) -> finish(grant, InvitationRecord.Result.Accepted)

            grant.header.expires <= store.now -> finish(grant, InvitationRecord.Result.Expired)

            else -> this
        }
    }

    private fun InvitationRecord.receive(packet: InvitationPacket): InvitationRecord {
        val next = copy(incoming = packet)
        val reply = outgoing.reply
        // A newer offer supersedes a decline, never an unconfirmed introduction.
        val superseded = reply != null && reply.statement == null &&
            packet.grant?.let(protocol::grantId) != reply.digest
        if (reply == null || (packet.ack != reply.digest && !superseded)) return next
        val failed = pendingAcceptance?.takeIf { packet.rejected && packet.ack == reply.digest }
        return next.change(outgoing.copy(reply = null)).copy(
            pendingAcceptance = null,
            rejectedAccounts = if (failed != null) rejectedAccounts + failed else rejectedAccounts,
        )
    }

    private fun InvitationRecord.offer(): OfferedVault? = outgoing.grant?.let {
        OfferedVault(
            protocol.grantId(it),
            requireNotNull(accountId),
            it.header.account,
            it.header.person,
            it.header.device,
            outgoing.consumed,
        )
    }

    private fun InvitationRecord.answered(
        reply: GrantReply,
        offer: OfferedVault?,
        device: String?,
    ): InvitationRecord {
        val outcome = when {
            reply.statement == null -> InvitationRecord.Result.Declined
            device == null -> InvitationRecord.Result.Rejected
            else -> InvitationRecord.Result.Accepted
        }
        // A reply to a previous invitation must not close a newer one, possibly for a different vault.
        val grant = outgoing.grant
        val next = when {
            grant != null && protocol.grantId(grant) == reply.digest ->
                copy(outgoing = outgoing.copy(grant = null), result = outcome, removeBlob = grant.header.blob)

            grant == null && offer != null && offer.generation == outgoing.consumed ->
                copy(outgoing = outgoing.copy(expiredAt = null), result = outcome)

            else -> this
        }
        val added = if (device == null) addedDevices else addedDevices + (requireNotNull(offer).accountId to device)
        return next.change(
            next.outgoing.copy(ack = reply.digest, rejected = outcome == InvitationRecord.Result.Rejected),
        )
            .copy(addedDevices = added, closed = closed - listOfNotNull(offer))
    }

    @Suppress("ReturnCount") // Each check either answers this reply or leaves it pending.
    private fun TransactionCallbacks.answer(
        db: Database,
        record: InvitationRecord,
        reply: GrantReply,
        removals: NativeRemovals,
    ): InvitationRecord {
        val offer = record.offer()?.takeIf { it.digest == reply.digest }
            ?: record.closed.find { it.digest == reply.digest }
        if (offer == null || reply.statement == null) return record.answered(reply, offer, null)
        val token = linkableToken(db, offer.accountId)?.takeIf {
            it.account == offer.account && it.person == offer.person && it.device == offer.device &&
                it.relayEndpoint() != null
        } ?: return record.answered(reply, offer, null)
        val account = NativeAccountStore(db, token, primitives)
        when (account.invitationRefusal()) {
            // A removal is still syncing. Keep the reply and its offer for the next round.
            Reason.HISTORY_INCOMPLETE -> return record

            null -> Unit

            else -> return record.answered(reply, offer, null)
        }
        val device = takeReply(db, token, account, reply, removals)
        if (device != null) afterCommit { sessions.changed(offer.accountId) }
        return record.answered(reply, offer, device)
    }

    @Suppress("ReturnCount") // Reject at the first failed introduction check.
    private fun takeReply(
        db: Database,
        token: NativeAccountToken,
        account: NativeAccountStore,
        reply: GrantReply,
        removals: NativeRemovals,
    ): String? {
        val id = token.id
        val key = account.personKeys(account.person) ?: return null
        // Only conversion of the peer's introduction is fallible here. Storage failures
        // must abort the transaction so the exact same reply can be retried.
        val end = runCatchingNonFatal {
            protocol.enrollment.introduction(
                LinkedSender(
                    account.account,
                    account.person,
                    requireNotNull(account.device),
                ),
                PersonPublicKey(key.signKey, key.pqSignKey),
                Base64.decode(reply.digest),
                Base64.decode(requireNotNull(reply.statement)),
                PublicBytes(Base64.decode(requireNotNull(reply.proof))),
            )
        }.getOrNull() ?: return null
        val now = clock.now()
        val device = end.deviceAdd.statement.id
        when (enrolment.takeAdded(db, id, end, now)) {
            StatementAnswer.Take -> {
                val updated = NativeAccountStore(db, token, primitives)
                removals.statementsTaken(db, updated, now)
                NativePeers(db, id).prioritize(device, now)
                if (token.relayStorage) queueFirstSync(db, updated, device, now.toEpochMilliseconds())
            }

            StatementAnswer.Have -> {
                if (!account.giverState().state.isActiveDeviceOf(device, end.person)) return null
                NativePeers(db, id).prioritize(device, now)
            }

            else -> return null
        }
        return device.toString()
    }

    /**
     * Earlier edits have no outbox rows for a device that did not exist yet. Start one bounded
     * repair now. As elsewhere, the ordinary leave path rechecks permissions before transmission.
     */
    private fun queueFirstSync(
        database: Database,
        account: NativeAccountStore,
        device: Id,
        now: Long,
    ) {
        if (device !in leaveActiveReceivers(database, account, now).orEmpty()) return
        val owed = owedByEnds(
            questions = account,
            receiver = device,
            shown = Ends.of(emptyMap(), emptyMap()),
            limit = NATIVE_OWED_ENTRIES,
            statementLimit = NATIVE_OWED_STATEMENTS,
        )
        NativeOutbox(database, account.accountId).add(device, NativeOutboxIds(owed.statements, owed.entries), now)
    }

    private fun InvitationRecord.finish(
        grant: Grant,
        result: InvitationRecord.Result,
    ): InvitationRecord {
        val expiredAt = grant.header.expires.takeIf { result == InvitationRecord.Result.Expired }
        val packet = outgoing.copy(grant = null, expiredAt = expiredAt)
        // Sending already authorized the other device. Expiry and withdrawal stop delivery,
        // but neither acknowledges a reply we have not seen.
        val pending = (closed + requireNotNull(offer())).takeLast(2)
        return change(packet).copy(result = result, removeBlob = grant.header.blob, closed = pending)
    }
}

internal class LinkedVaultPremiumException(accountLimit: Boolean = false) :
    IllegalStateException("Vault invitation requires Premium"),
    Readable,
    NoAnalytics {
    override val title = TextHolder.Res(
        if (accountLimit) {
            Res.string.error_linked_vault_premium_account
        } else {
            Res.string.error_linked_vault_premium_relay
        },
    )
}
