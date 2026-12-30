package com.artemchep.keyguard.provider.nativeaccount.pairing

import com.artemchep.keyguard.common.exception.Readable
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.model.NoAnalytics
import com.artemchep.keyguard.common.util.useAndClear
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.nativeaccount.pair.LinkedHistory
import com.artemchep.keyguard.feature.p2psync.crypto.P2pEncoding
import com.artemchep.keyguard.feature.p2psync.mailbox.MailboxKind
import com.artemchep.keyguard.feature.p2psync.model.RosterDevice
import com.artemchep.keyguard.provider.keyguard.session.KeyguardMailbox
import com.artemchep.keyguard.provider.keyguard.session.KeyguardMailboxJoin
import com.artemchep.keyguard.provider.keyguard.session.KeyguardMailboxRetry
import com.artemchep.keyguard.provider.keyguard.session.isGone
import com.artemchep.keyguard.provider.keyguard.signPrivateKey
import com.artemchep.keyguard.provider.keyguard.transport.PairMailbox
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailbox
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxRef
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxResult
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.error_linked_vault_gone
import com.artemchep.keyguard.res.error_linked_vault_relay
import com.artemchep.keyguard.res.error_linked_vault_too_large
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

/** Runs as a child of the joined relay room, including while the peer is offline. */
@Suppress("TooManyFunctions")
internal class LinkedVaultMailbox(
    private val peer: RosterDevice,
    keys: PairMailbox,
    private val relay: RelayMailbox,
    private val mailbox: KeyguardMailbox,
    private val connection: KeyguardMailboxJoin,
) {
    private val inbox = keys.inbox.invitations()
    private val outbox = keys.outbox.invitations()
    private val retry = KeyguardMailboxRetry(mailbox)
    private val incoming = ref(inbox.stateId)
    private val outgoing = ref(outbox.stateId)
    private val packetLimit = minOf(connection.limits.stateBytes, PACKET_LIMIT)
    private val wake = MutableStateFlow(0L)
    private var fetched: String? = null
    private var posted: InvitationPacket? = null
    private var refresh = 0L
    private var recheck = 0L
    private var postedTag: String? = null

    val lifetime get() = connection.ttlSeconds * MILLIS
    val route = Direction(mailbox.membership.groupId, mailbox.selfId, peer.id)

    private fun ref(
        id: String,
        kind: MailboxKind = MailboxKind.STATE,
    ) = RelayMailboxRef(connection.ticket, kind, id)

    fun request() = wake.update { it + 1 }

    private fun active() = mailbox.isOpen() &&
        mailbox.localEnvelope.value?.let { mailbox.isActivePair(it.roster, peer.id) } == true

    suspend fun serve(
        service: LinkedVaultInvitations,
        firstRound: () -> Unit,
    ) {
        if (!peer.supportsInvitations(mailbox.membership)) return firstRound()
        mailbox.gate.filterNotNull()
            .combine(mailbox.localEnvelope.filterNotNull()) { _, _ -> active() }
            .distinctUntilChanged()
            .collectLatest { ready ->
                if (!ready) return@collectLatest firstRound()
                // Turning storage off can retire both slots even on the same connection.
                fetched = null
                posted = null
                recheck = 0L
                service.connected(this) {
                    var seen = wake.value
                    retry.loop(
                        step = {
                            val requested = wake.value
                            // An explicit refresh must detect eviction without waiting for the periodic check.
                            if (requested != seen) recheck = 0L
                            seen = requested
                            !active() || exchange(service)
                        },
                        onFirstStep = firstRound,
                        awaitWork = {
                            withTimeoutOrNull(mailbox.timings.fetchIntervalMs) { wake.first { it != seen } }
                        },
                    )
                }
            }
    }

    suspend fun discard(blob: String) {
        runCatchingUnlessCancelled { relay.delete(ref(blob, MailboxKind.BLOB)) }
    }

    suspend fun upload(
        grant: Grant,
        blob: ByteArray,
    ) {
        if (blob.size > connection.limits.blobBytes) throw LinkedVaultSizeException()
        mailbox.awaitUnpaused()
        check(active())
        val result = relay.put(
            ref(grant.header.blob, MailboxKind.BLOB),
            outbox.tag(blob),
            minOf(connection.ttlSeconds, LinkedVaultProtocol.LIFE / MILLIS),
            blob,
            ifAbsent = true,
        )
        if (result !is RelayMailboxResult.Done) failed(result)
        mailbox.recordUse(connection)
    }

    suspend fun download(grant: Grant): ByteArray {
        mailbox.awaitUnpaused()
        check(active())
        val result = relay.get(
            ref(grant.header.blob, MailboxKind.BLOB),
            null,
            minOf(LinkedHistory.MAX_BYTES, connection.limits.blobBytes),
        )
        if (result !is RelayMailboxResult.Found) failed(result)
        return requireNotNull(result.body)
    }

    private fun failed(result: RelayMailboxResult): Nothing {
        if (result == RelayMailboxResult.TooLarge) throw LinkedVaultSizeException()
        retry.failed(result)
        throw LinkedVaultRelayException(gone = result == RelayMailboxResult.NotFound)
    }

    private suspend fun exchange(service: LinkedVaultInvitations): Boolean {
        val result = relay.get(incoming, fetched, packetLimit)
        val packet = when (result) {
            RelayMailboxResult.NotFound, RelayMailboxResult.NotModified, RelayMailboxResult.TooLarge -> null
            is RelayMailboxResult.Found -> open(result)
            else -> return retry.failed(result)
        }
        val record = service.exchange(route, packet)
        if (result is RelayMailboxResult.Found) fetched = result.tag
        return record.outgoing.revision == 0L || post(service, record)
    }

    // Ignore an unreadable state until its tag changes. Still publish our own packet.
    private fun open(result: RelayMailboxResult.Found) = runCatchingNonFatal {
        val bytes = requireNotNull(inbox.open(requireNotNull(result.body), packetLimit.toLong()))
        require(bytes.size > SIGNATURE && inbox.tag(bytes) == result.tag)
        val signature = bytes.copyOf(SIGNATURE)
        val body = bytes.copyOfRange(SIGNATURE, bytes.size)
        val key = requireNotNull(P2pEncoding.base64UrlOrNull(peer.signPub))
        require(mailbox.crypto.ed25519Verify(key, DOMAIN + body, signature))
        Json.decodeFromString<InvitationPacket>(body.decodeToString(throwOnInvalidSequence = true))
    }.getOrNull()

    @Suppress("ReturnCount") // Each relay refusal ends this round.
    private suspend fun post(
        service: LinkedVaultInvitations,
        record: InvitationRecord,
    ): Boolean {
        val packet = record.outgoing
        var due = posted != packet || mailbox.clock() >= refresh
        if (mailbox.clock() >= recheck || posted?.grant != packet.grant) {
            packet.grant?.let { grant ->
                when (val result = relay.head(ref(grant.header.blob, MailboxKind.BLOB))) {
                    RelayMailboxResult.NotFound -> {
                        service.unavailable(packet)
                        request()
                        return true
                    }

                    is RelayMailboxResult.Found -> Unit

                    else -> return retry.failed(result)
                }
            }
            if (!due) {
                due = when (val head = relay.head(outgoing)) {
                    is RelayMailboxResult.Found -> head.tag != postedTag
                    RelayMailboxResult.NotFound -> true
                    else -> return retry.failed(head)
                }
            }
            // A failed replacement must stay due on the very next retry.
            if (due) posted = null
            recheck = mailbox.clock() + mailbox.timings.relayRecheckMs
        }
        return if (due) publish(service, record) else cleanup(service, record)
    }

    /** Both the sealed relay limit and the receiver's decompression limit apply. */
    fun checkSize(packet: InvitationPacket) {
        seal(packet)
    }

    private fun seal(packet: InvitationPacket): Pair<String, ByteArray> {
        val body = Json.encodeToString(packet).encodeToByteArray()
        val bytes = mailbox.membership.device.signPrivateKey().useAndClear {
            mailbox.crypto.ed25519Sign(it, DOMAIN + body) + body
        }
        if (bytes.size > packetLimit) throw LinkedVaultSizeException()
        val sealed = outbox.seal(bytes)
        if (sealed.size > packetLimit) throw LinkedVaultSizeException()
        return outbox.tag(bytes) to sealed
    }

    @Suppress("ReturnCount") // A newer revision skips this write and its cleanup.
    private suspend fun publish(
        service: LinkedVaultInvitations,
        record: InvitationRecord,
    ): Boolean {
        val packet = record.outgoing
        val (tag, sealed) = seal(packet)
        if (!active()) return true
        if (!service.current(packet)) {
            request()
            return true
        }
        val result = relay.put(outgoing, tag, connection.ttlSeconds, sealed)
        if (result !is RelayMailboxResult.Done) return retry.failed(result)
        mailbox.recordUse(connection)
        postedTag = tag
        posted = packet
        refresh = mailbox.clock() + lifetime / 2
        return cleanup(service, record)
    }

    private suspend fun cleanup(
        service: LinkedVaultInvitations,
        record: InvitationRecord,
    ): Boolean {
        val packet = record.outgoing
        val remove = record.removeBlob
        if (remove != null) {
            val deleted = relay.delete(ref(remove, MailboxKind.BLOB))
            if (!deleted.isGone) return retry.failed(deleted)
        }
        if (remove != null || record.published != packet.revision) service.published(packet)
        return true
    }

    private companion object {
        val DOMAIN = "keyguard/vault-inbox/v1\u0000".encodeToByteArray()
        const val MILLIS = 1000L
        const val SIGNATURE = 64
        const val PACKET_LIMIT = 256 * 1024
    }
}

internal class LinkedVaultSizeException :
    IllegalArgumentException("Invitation exceeds relay limits"),
    Readable,
    NoAnalytics {
    override val title = TextHolder.Res(Res.string.error_linked_vault_too_large)
}

internal class LinkedVaultRelayException(gone: Boolean = false) :
    IllegalStateException("Linked vault relay unavailable"),
    Readable,
    NoAnalytics {
    override val title = TextHolder.Res(
        if (gone) Res.string.error_linked_vault_gone else Res.string.error_linked_vault_relay,
    )
}
